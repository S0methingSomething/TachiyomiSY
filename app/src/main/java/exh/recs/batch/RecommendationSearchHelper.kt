package exh.recs.batch

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.model.SManga
import exh.log.xLog
import exh.recs.RecommendationProvider
import exh.recs.RecommendationProviderRegistry
import exh.recs.RecommendationRepository
import exh.smartsearch.SmartLibrarySearchEngine
import exh.util.ThrottleManager
import exh.util.createPartialWakeLock
import exh.util.createWifiLock
import exh.util.ignore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import java.io.Serializable
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
@Inject
class RecommendationSearchHelper(
    val context: Context,
    private val getLibraryManga: GetLibraryManga,
    private val getTracks: GetTracks,
    private val sourceManager: SourceManager,
    private val preferences: SourcePreferences,
    private val registry: RecommendationProviderRegistry,
    private val repository: RecommendationRepository,
) {
    private val smartSearchEngine by lazy { SmartLibrarySearchEngine() }
    private val logger by lazy { xLog() }
    val status: MutableStateFlow<SearchStatus> = MutableStateFlow(SearchStatus.Idle)

    @Synchronized
    fun runSearch(scope: CoroutineScope, mangaList: List<Manga>): Job? {
        if (status.value !is SearchStatus.Idle) return null
        status.value = SearchStatus.Initializing
        return scope.launch(Dispatchers.IO) { beginSearch(mangaList) }
    }

    private suspend fun beginSearch(mangaList: List<Manga>) {
        try {
            val flags = preferences.recommendationSearchFlags.get()
            val library = getLibraryManga.await()
            val tracks = getTracks.await()
            val throttle = ThrottleManager(
                max = 3.seconds,
                inc = 50.milliseconds,
                initial = if (SearchFlags.hasIncludeTrackers(flags)) 2.seconds else 0.seconds,
            )
            val results = collectRecommendationBatch(
                seeds = mangaList,
                flags = flags,
                repository = repository,
                requests = { registry.requests(it, sourceManager.getOrStub(it.source)) },
                filter = { provider, mangas -> mangas.filterLibraryItemsIfEnabled(provider, flags, library, tracks) },
                acquire = {
                    val wake = ignore { context.createPartialWakeLock("tsy:RecommendationSearchWakelock") }
                    val wifi = ignore { context.createWifiLock("tsy:RecommendationSearchWifiLock") }
                    AutoCloseable {
                        ignore { wake?.release() }
                        ignore { wifi?.release() }
                    }
                },
                throttle = throttle::throttle,
                processing = { manga, index ->
                    status.value = SearchStatus.Processing(manga.toSManga(), index, mangaList.size)
                },
                failure = { provider, exception -> logger.e("Error while fetching recommendations for ${provider.id}", exception) },
            )
            currentCoroutineContext().ensureActive()
            status.value = if (results.isEmpty()) {
                SearchStatus.Finished.WithoutResults
            } else {
                SearchStatus.Finished.WithResults(results)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            status.value = SearchStatus.Error(e.message.orEmpty())
            logger.e("Error during recommendation search", e)
        }
    }

    internal suspend fun List<Manga>.filterLibraryItemsIfEnabled(
        provider: RecommendationProvider,
        flags: Int,
        library: List<LibraryManga>,
        tracks: List<Track>,
    ): List<Manga> {
        if (!SearchFlags.hasHideLibraryResults(flags)) return this
        return filterNot { manga ->
            provider.associatedSourceId?.let {
                return@filterNot library.any { it.manga.source == manga.source && it.manga.url == manga.url }
            }
            provider.associatedTrackerId?.let { tracker ->
                return@filterNot tracks.any {
                    it.trackerId == tracker && it.remoteUrl.toUri().path == manga.url.toUri().path
                }
            }
            smartSearchEngine.smartSearch(library, manga.title) != null
        }
    }
}

typealias RankedSearchResults = Results<Map<SManga, Int>>

data class Results<T>(
    val recSourceName: String,
    @StringRes val recSourceCategoryResId: Int,
    val recAssociatedSourceId: Long?,
    val results: T,
    val recProviderId: String? = null,
) : Serializable

sealed interface SearchStatus {
    data object Idle : SearchStatus
    data object Initializing : SearchStatus
    data class Processing(val manga: SManga, val current: Int, val total: Int) : SearchStatus
    data class Error(val message: String) : SearchStatus
    data object Cancelling : SearchStatus

    sealed interface Finished : SearchStatus {
        data class WithResults(val results: List<RankedSearchResults>) : Finished
        data object WithoutResults : Finished
    }
}
