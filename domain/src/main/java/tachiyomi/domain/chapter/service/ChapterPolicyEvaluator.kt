package tachiyomi.domain.chapter.service

import dev.zacsweers.metro.Inject
import keiyoushi.lib.chapterpolicy.ChapterAdapter
import keiyoushi.lib.chapterpolicy.ChapterPolicy
import keiyoushi.lib.chapterpolicy.ClusterStickyConfig
import keiyoushi.lib.chapterpolicy.STANDARD_CHAPTER_RULE_VARIABLES
import keiyoushi.lib.chapterpolicy.deduplicateClusters
import keiyoushi.lib.chapterpolicy.scoredUploadComparator
import keiyoushi.lib.selexpr.CompiledRulesCache
import keiyoushi.lib.selexpr.VariableType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 * Selects a projection of canonical chapters; never changes remote sync or stored history.
 */
@Inject
class ChapterPolicyEvaluator(private val preferences: ChapterPolicyPreferences) {
    private val compiled = CompiledRulesCache(STANDARD_CHAPTER_RULE_VARIABLES)

    suspend fun validate(script: String) = withContext(Dispatchers.Default) {
        if (script.isNotBlank()) {
            compiled.getOrCompile(script)
            val sample = Chapter.create().copy(
                id = 1,
                name = "Chapter 1",
                chapterNumber = 1.0,
                memo = buildJsonObject {
                    put("sy.chapterPolicy", buildJsonObject { put("provider", "mangadot") })
                },
            )
            evaluate(Manga.create(), listOf(sample), script)
            val known = sample.copy(
                scanlator = "Example",
                memo = buildJsonObject {
                    put(
                        "sy.chapterPolicy",
                        buildJsonObject {
                            put("provider", "mangadot")
                            put("number", "1")
                            put("pages", 24)
                            put("partial", false)
                            put("isVolume", false)
                            put("source", "user")
                        },
                    )
                },
            )
            evaluate(Manga.create(), listOf(known, known.copy(id = 2, scanlator = "Other")), script)
        }
        Unit
    }

    suspend fun select(manga: Manga, chapters: List<Chapter>): List<Chapter> = try {
        evaluate(manga, chapters, preferences.mangaDotRules.get()).selected
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat { "Chapter policy failed: ${e.message}" }
        chapters
    }

    suspend fun evaluate(manga: Manga, chapters: List<Chapter>, script: String, explainChapterId: Long? = null): Selection =
        withContext(Dispatchers.Default) {
            if (script.isBlank()) return@withContext Selection(chapters, emptyList())
            val supported = chapters.filter { metadata(it)?.get("provider") == JsonPrimitive("mangadot") }
            if (supported.isEmpty()) return@withContext Selection(chapters, emptyList())
            val rules = compiled.getOrCompile(script)
            fun text(chapter: Chapter, key: String): String? =
                (metadata(chapter)?.get(key) as? JsonPrimitive)?.contentOrNull
            fun numeric(chapter: Chapter, key: String): Double? =
                (metadata(chapter)?.get(key) as? JsonPrimitive)?.doubleOrNull
            fun number(chapter: Chapter): Double? =
                numeric(chapter, "number") ?: chapter.chapterNumber.takeIf { it >= 0 && it.isFinite() }
            fun partial(chapter: Chapter): Boolean? =
                (metadata(chapter)?.get("partial") as? JsonPrimitive)?.booleanOrNull
            val adapter = ChapterAdapter<Chapter>(
                id = { text(it, "id") ?: it.url },
                number = ::number,
                volume = { text(it, "volume") },
                group = { it.scanlator },
                pages = { (metadata(it)?.get("pages") as? JsonPrimitive)?.intOrNull },
                isPartial = { partial(it) == true },
                uploadedAtMillis = { (metadata(it)?.get("uploadedAt") as? JsonPrimitive)?.longOrNull },
                bindFields = { chapter, bind ->
                    // Unavailable metadata is null; unset preference lists are empty, never missing bindings.
                    STANDARD_CHAPTER_RULE_VARIABLES.forEach { (name, type) ->
                        bind(name, if (type == VariableType.LIST) emptyList<String>() else null)
                    }
                    bind("group", chapter.scanlator)
                    bind("scanlator", chapter.scanlator)
                    bind("chapter", chapter.name)
                    bind("slug", text(chapter, "id"))
                    bind("source", text(chapter, "source"))
                    bind("title", manga.title)
                    bind("seriesSlug", manga.url)
                    bind("genres", manga.genre)
                    bind("number", number(chapter))
                    bind("volume", numeric(chapter, "volume"))
                    bind("pages", (metadata(chapter)?.get("pages") as? JsonPrimitive)?.intOrNull)
                    bind("partial", partial(chapter))
                    bind("isVolume", (metadata(chapter)?.get("isVolume") as? JsonPrimitive)?.booleanOrNull)
                },
            )
            val policy = ChapterPolicy(STANDARD_CHAPTER_RULE_VARIABLES, adapter)
            val now = System.currentTimeMillis()
            val result = policy.evaluate(supported, rules, now)
            val selected = deduplicateClusters(
                items = result.visible,
                keyOf = { chapter ->
                    val keys = result.dedupKeys
                    if (keys != null && chapter in keys) {
                        keys[chapter] ?: listOf(text(chapter, "volume"), number(chapter) ?: chapter.url)
                    } else {
                        null
                    }
                },
                winnerComparator = scoredUploadComparator(
                    score = { result.scores[it] ?: 0.0 },
                    sourceRank = { null },
                    partial = { partial(it) == true },
                    isAlt = { false },
                ),
                unitOf = { result.dedupUnits?.get(it) },
                sticky = ClusterStickyConfig(
                    scoreOf = { result.scores[it] ?: 0.0 },
                    groupOf = { it.scanlator },
                    marginOf = { result.dedupStickyMargins?.get(it) },
                    dwellOf = { result.dedupStickyDwell?.get(it) },
                    orderKeyOf = ::number,
                    volumeOrderKeyOf = { numeric(it, "volume") },
                ),
                unitScoreOf = result.unitScoreEvaluator,
            ).toSet()
            val candidates = result.items.toSet()
            Selection(
                selected = chapters.filter { it !in supported || it in selected },
                decisions = supported.map {
                    Decision(
                        chapter = it,
                        selected = it in selected,
                        reason = when {
                            it !in candidates -> "Rejected by candidate rules"
                            it in result.hidden -> "Hidden by policy"
                            it !in selected -> "Another deduplication unit won"
                            else -> "Selected"
                        },
                        score = result.scores[it],
                        labels = result.labels[it].orEmpty(),
                    )
                },
                explanation = supported.find { it.id == explainChapterId }?.let {
                    val explanation = policy.explain(supported, it, rules, now)
                    buildString {
                        appendLine("Score: ${explanation.score}")
                        appendLine("Candidate: ${explanation.candidate}; hidden: ${explanation.hidden}; kept: ${explanation.kept}")
                        appendLine("Dedup key: ${explanation.dedupKey}; unit: ${explanation.dedupUnit}")
                        explanation.rules.forEach { trace ->
                            appendLine(
                                "${trace.id ?: trace.kind}: ${trace.description ?: trace.label.orEmpty()} · " +
                                    "fired=${trace.fired}, suppressed=${trace.suppressed}, contribution=${trace.contribution ?: "—"}",
                            )
                        }
                    }
                },
            )
        }

    private fun metadata(chapter: Chapter): JsonObject? = chapter.memo["sy.chapterPolicy"] as? JsonObject

    data class Selection(val selected: List<Chapter>, val decisions: List<Decision>, val explanation: String? = null)
    data class Decision(
        val chapter: Chapter,
        val selected: Boolean,
        val reason: String,
        val score: Double?,
        val labels: List<String>,
    )
}
