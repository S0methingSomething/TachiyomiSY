package exh.source

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.core.common.util.system.logcat
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 * Which searches to run alongside extension-provided suggestions.
 */
data class KeywordSearchOptions(
    val searchFullTitle: Boolean = true,
    val searchOriginalTitle: Boolean = true,
    val searchTitleWords: Boolean = true,
)

private val defaultRelatedSearchSemaphore = Semaphore(2)
private val relatedRequestTimeout = 30.seconds

fun Source.resolveRecommendationSource(): Source = when (this) {
    is EnhancedHttpSource -> source().resolveRecommendationSource()
    is DelegatedHttpSource -> delegate.resolveRecommendationSource()
    else -> this
}

suspend fun Source.getFlatRelatedMangaList(
    manga: SManga,
    options: KeywordSearchOptions = KeywordSearchOptions(),
    pushResults: suspend (Pair<String, List<SManga>>) -> Unit,
) = fetchRelatedMangaBatches(manga, options, pushResults = pushResults)

/**
 * Parse and search are independent children of the caller. The permit covers the actual request,
 * not its dispatcher, and a request's deadline does not cancel its siblings.
 */
suspend fun Source.fetchRelatedMangaBatches(
    manga: SManga,
    options: KeywordSearchOptions = KeywordSearchOptions(),
    searchSemaphore: Semaphore = defaultRelatedSearchSemaphore,
    includeExtension: Boolean = true,
    includeSearch: Boolean = true,
    onFailure: (Throwable) -> Unit = { logcat(LogPriority.WARN, it) { "Recommendation request failed" } },
    pushResults: suspend (Pair<String, List<SManga>>) -> Unit,
) {
    val resolvedSource = resolveRecommendationSource()
    if (resolvedSource.disableRelatedMangas) return

    suspend fun request(keyword: String, load: suspend () -> List<SManga>) {
        val result = try {
            withTimeoutOrNull(relatedRequestTimeout) { load() }
                ?: throw RecommendationRequestTimeoutException()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            onFailure(error)
            return
        }
        currentCoroutineContext().ensureActive()
        if (result.isNotEmpty()) pushResults(keyword to result)
    }

    coroutineScope {
        if (includeExtension && resolvedSource.supportsRelatedMangas) {
            launch { request("") { resolvedSource.fetchRelatedMangaList(manga) } }
        }
        if (includeSearch && !resolvedSource.disableRelatedMangasBySearch) {
            launch {
                val terms = buildList {
                    if (options.searchFullTitle) add(manga.title)
                    if (options.searchOriginalTitle) add(manga.originalTitle)
                    if (options.searchTitleWords) {
                        with(resolvedSource) {
                            addAll(manga.title.stripKeywordForRelatedMangas())
                            addAll(manga.originalTitle.stripKeywordForRelatedMangas())
                        }
                    }
                }.filter { it.isNotBlank() }.distinctBy { it.sanitize().lowercase() }
                if (terms.isEmpty()) return@launch
                val filters = try {
                    resolvedSource.getFilterList()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    onFailure(error)
                    FilterList()
                }
                terms.forEach { keyword ->
                    launch {
                        searchSemaphore.withPermit {
                            request(keyword) {
                                resolvedSource.getSearchManga(1, keyword.sanitize(), filters).mangas
                            }
                        }
                    }
                }
            }
        }
    }
    currentCoroutineContext().ensureActive()
}

class RecommendationRequestTimeoutException : Exception("Recommendation request exceeded 30 seconds")
