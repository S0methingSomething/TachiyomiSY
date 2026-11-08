package exh.source

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.core.common.util.system.logcat
import kotlin.time.Duration.Companion.seconds

/**
 * Which searches to run when the source provides no suggestions of its own.
 */
data class KeywordSearchOptions(
    val searchFullTitle: Boolean = true,
    val searchOriginalTitle: Boolean = true,
    val searchTitleWords: Boolean = true,
)

/** Per-request timeout so a slow/hanging site can never stall the whole suggestions flow. */
private val RELATED_MANGAS_TIMEOUT = 30.seconds

/**
 * SY helper for the related-mangas/Suggestions feature (Komikku's extensions-lib 1.6 flow).
 *
 * Resolves the parse-capable source -- SY's [EnhancedHttpSource]/[DelegatedHttpSource] wrappers
 * re-declare popularMangaParse as `throw UnsupportedOperationException` and don't forward the
 * related-mangas flags. For [EnhancedHttpSource], [EnhancedHttpSource.source] is used so the
 * ACTIVE source is respected (the delegate-sources preference may swap the original site for
 * the integrated enhanced one).
 *
 * Matches Komikku's [Source.getRelatedMangaList] semantics:
 * 1. Extension parse and keyword search run IN PARALLEL (Komikku never uses one as a gate for
 *    the other -- an extension that reports parse support but yields nothing must not suppress
 *    the search fallback).
 * 2. Each branch is fully isolated: a failure is logged and the other branch keeps going.
 * 3. Results stream out as (keyword, mangas) pairs as they arrive; the extension parse batch is
 *    pushed with an empty keyword.
 */
suspend fun Source.getFlatRelatedMangaList(
    manga: SManga,
    options: KeywordSearchOptions = KeywordSearchOptions(),
    pushResults: suspend (Pair<String, List<SManga>>) -> Unit,
) {
    // Unwrap ALL wrapper layers -- delegates can themselves be wrapped (e.g. a delegated
    // hentai source inside another delegated source), and a single level is not enough.
    var parseSource: Source = this
    while (true) {
        parseSource = when (parseSource) {
            is EnhancedHttpSource -> parseSource.source()
            is DelegatedHttpSource -> parseSource.delegate
            else -> break
        }
    }
    logcat(LogPriority.DEBUG) {
        "Suggestions[${parseSource.name}] (${parseSource::class.simpleName}): " +
            "extensionParse=${parseSource.supportsRelatedMangas} " +
            "disableRelated=${parseSource.disableRelatedMangas} " +
            "disableSearch=${parseSource.disableRelatedMangasBySearch}"
    }
    if (parseSource.disableRelatedMangas) return

    supervisorScope {
        // Branch 1: extension-provided suggestions.
        if (parseSource.supportsRelatedMangas) {
            launch {
                runCatching {
                    withTimeout(RELATED_MANGAS_TIMEOUT) { parseSource.fetchRelatedMangaList(manga) }
                }
                    .onSuccess { parsed ->
                        if (parsed.isNotEmpty()) parseSource.pushSafely("", parsed, pushResults)
                    }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        logcat(LogPriority.WARN, e) { "fetchRelatedMangaList failed for ${parseSource.name}" }
                    }
            }
        }

        // Branch 2: keyword search against the source itself.
        if (!parseSource.disableRelatedMangasBySearch) {
            launch {
                val words = LinkedHashSet<String>()
                if (options.searchFullTitle && manga.title.isNotBlank()) {
                    words += manga.title
                }
                if (
                    options.searchOriginalTitle &&
                    manga.originalTitle.isNotBlank() &&
                    manga.originalTitle.lowercase() != manga.title.lowercase()
                ) {
                    words += manga.originalTitle
                }
                if (options.searchTitleWords) {
                    val existing = words.map { it.lowercase() }.toSet()
                    val stripped = with(parseSource) {
                        manga.title.stripKeywordForRelatedMangas() + manga.originalTitle.stripKeywordForRelatedMangas()
                    }
                    stripped.filter { it.lowercase() !in existing }.forEach { words += it }
                }
                if (words.isEmpty()) return@launch

                val filterList = runCatching { parseSource.getFilterList() }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        logcat(LogPriority.WARN, e) { "getFilterList failed for ${parseSource.name}" }
                    }
                    .getOrElse { FilterList() }

                val searchDispatcher = Dispatchers.IO.limitedParallelism(2)
                coroutineScope {
                    words.map { keyword ->
                        launch(searchDispatcher) {
                            runCatching {
                                withTimeout(RELATED_MANGAS_TIMEOUT) {
                                    parseSource.getSearchManga(1, keyword.sanitize(), filterList).mangas
                                }
                            }
                                .onSuccess { results ->
                                    if (results.isNotEmpty()) {
                                        parseSource.pushSafely(keyword, results, pushResults)
                                    }
                                }
                                .onFailure { e ->
                                    if (e is CancellationException) throw e
                                    logcat(LogPriority.ERROR, e) { "Related-manga keyword search failed: $keyword" }
                                }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A failure while handling a batch (e.g. the local DB insert) must not take down the sibling
 * keyword searches -- log it and keep streaming the remaining batches.
 */
private suspend fun Source.pushSafely(
    keyword: String,
    mangas: List<SManga>,
    pushResults: suspend (Pair<String, List<SManga>>) -> Unit,
) {
    try {
        pushResults(Pair(keyword, mangas))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e) { "Failed to handle related-mangas batch '$keyword' from $name" }
    }
}
