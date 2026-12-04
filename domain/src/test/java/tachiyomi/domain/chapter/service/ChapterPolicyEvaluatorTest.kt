package tachiyomi.domain.chapter.service

import keiyoushi.lib.chapterpolicy.STANDARD_CHAPTER_RULE_VARIABLES
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 */
class ChapterPolicyEvaluatorTest {
    private val preferences = ChapterPolicyPreferences(InMemoryPreferenceStore())
    private val evaluator = ChapterPolicyEvaluator(preferences)
    private val manga = Manga.create().copy(id = 10, url = "series", ogTitle = "Series")

    private fun chapter(id: Long, group: String, pages: Int? = null, number: String = "1"): Chapter =
        Chapter.create().copy(
            id = id,
            mangaId = manga.id,
            url = "upload:$id",
            name = "Chapter $number",
            scanlator = group,
            chapterNumber = number.toDouble(),
            memo = buildJsonObject {
                put(
                    "sy.chapterPolicy",
                    buildJsonObject {
                        put("provider", "mangadot")
                        put("id", id.toString())
                        put("number", number)
                        pages?.let { put("pages", it) }
                    },
                )
            },
        )

    @Test
    fun `candidate gates precede series statistics and selected projection preserves canonical data`() = runTest {
        val source = listOf(chapter(1, "Good", 20), chapter(2, "Bad", 1), chapter(3, "Other", 10))
        val result = evaluator.evaluate(
            manga,
            source,
            """
            candidate: group != 'Bad'
            score: pages ?? 0
            dedup: true
            dedupKey: number
            label 'Larger': pages > 15
            """.trimIndent(),
            1,
        )
        assertEquals(listOf(1L), result.selected.map { it.id })
        assertEquals(3, source.size)
        assertEquals("Rejected by candidate rules", result.decisions[1].reason)
        assertTrue(result.explanation.orEmpty().contains("Larger"))
    }

    @Test
    fun `unknown metadata stays null and null custom keys do not merge uploads`() = runTest {
        val source = listOf(chapter(1, "One"), chapter(2, "Two"))
        val result = evaluator.evaluate(
            manga,
            source,
            """
            hide: partial == true
            score: pages ?? 7
            dedup: true
            dedupKey: null
            """.trimIndent(),
        )
        assertEquals(source, result.selected)
        assertTrue(result.decisions.all { it.score == 7.0 })
    }

    @Test
    fun `blank rules and unsupported legacy chapters remain visible`() = runTest {
        val supported = chapter(1, "One")
        val legacy = chapter(2, "Two").copy(memo = buildJsonObject {})
        assertEquals(listOf(supported, legacy), evaluator.evaluate(manga, listOf(supported, legacy), "").selected)
        assertEquals(listOf(legacy), evaluator.evaluate(manga, listOf(supported, legacy), "hide: true").selected)
    }

    @Test
    fun `all declared variables can be read including unset preference lists`() = runTest {
        val script = "score: 0\n" + STANDARD_CHAPTER_RULE_VARIABLES.keys.joinToString("\n") {
            "label '$it': $it == null"
        }
        evaluator.validate(script)
        evaluator.evaluate(manga, listOf(chapter(1, "One", 20), chapter(2, "Two")), script, 1)
        val preferencesScript = """
            hide: includes(preferredGroups, group)
            score: (groupRank ?? 0) + (sourceRank ?? 0) + (width ?? 0) + (size ?? 0)
            label 'Unset lists': preferredGroups == [] and preferredSources == [] and preferredScanlators == []
        """.trimIndent()
        evaluator.validate(preferencesScript)
        val result = evaluator.evaluate(manga, listOf(chapter(1, "One")), preferencesScript, 1)
        assertEquals(listOf("Unset lists"), result.decisions.single().labels)
        assertEquals(0.0, result.decisions.single().score)
    }

    @Test
    fun `broken previously saved policy does not crash chapter selection`() = runTest {
        val source = listOf(chapter(1, "One"))
        preferences.mangaDotRules.set("hide: undeclaredVariable")
        assertEquals(source, evaluator.select(manga, source))
    }
}
