package exh.recs.sources

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.similar.MangaDexSimilarPagingSource
import exh.metadata.metadata.RaisedSearchMetadata
import exh.pref.DelegateSourcePreferences
import exh.pref.RecommendationPreferences
import exh.source.getMainSource
import exh.source.isMdBasedSource
import exh.source.resolveRecommendationSource
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.source.BaseSourcePagingSource
import tachiyomi.data.source.NoResultsException
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.sy.SYMR

/**
 * SY-specific file
 *
 * General class for recommendation sources.
 */
abstract class RecommendationPagingSource(
    protected val manga: Manga,
    source: (suspend () -> Source)? = null,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    // Display name
    abstract val name: String

    // Localized category name
    open val category: StringResource = SYMR.strings.similar_titles

    /**
     * Recommendation sources that display results from a source extension,
     * can override this property to associate results with a specific source.
     * This is used to redirect the user directly to the corresponding MangaScreen.
     * If null, the user will be prompted to choose a source via SmartSearch when clicking on a recommendation.
     */
    open val associatedSourceId: Long? = null

    private val seenUrls = hashSetOf<String>()

    override suspend fun getPageLoadResult(
        source: Source?,
        params: LoadParams<Long>,
        mangasPage: MangasPage,
    ): LoadResult.Page<Long, Pair<Manga, RaisedSearchMetadata?>> {
        val page = params.key ?: 1
        return LoadResult.Page(
            data = materializeRecommendationPage(mangasPage, associatedSourceId, networkToLocalManga)
                .filter { seenUrls.add(it.first.url) },
            prevKey = null,
            nextKey = if (mangasPage.hasNextPage) page + 1 else null,
        )
    }
}

suspend fun materializeRecommendationPage(
    page: MangasPage,
    associatedSourceId: Long?,
    networkToLocalManga: NetworkToLocalManga,
): List<Pair<Manga, RaisedSearchMetadata?>> {
    val metadata = (page as? MetadataMangasPage)?.mangasMetadata.orEmpty()
    val remote = page.mangas.map { it.toDomainManga(associatedSourceId ?: -1) }
    val local = if (associatedSourceId != null) networkToLocalManga(remote, updateInfo = false) else remote
    return local.mapIndexed { index, manga -> manga to metadata.getOrNull(index) }
}

/**
 * General class for recommendation sources backed by trackers.
 */
abstract class TrackerRecommendationPagingSource(
    protected val endpoint: String,
    manga: Manga,
    networkToLocalManga: NetworkToLocalManga,
    private val getTracks: GetTracks,
    protected val trackerManager: TrackerManager,
    protected val client: OkHttpClient,
    protected val json: Json,
) : RecommendationPagingSource(manga, null, networkToLocalManga) {

    /**
     * Tracker id associated with the recommendation source.
     *
     * If not null and the tracker is attached to the source manga,
     * the remote id will be used to directly identify the manga on the tracker.
     * Otherwise, a search will be performed using the manga title.
     */
    abstract val associatedTrackerId: Long?

    abstract suspend fun getRecsBySearch(search: String): List<SManga>
    abstract suspend fun getRecsById(id: String): List<SManga>

    override suspend fun requestNextPage(source: Source?, currentPage: Int): MangasPage {
        val tracks = getTracks.await(manga.id)

        val recs = try {
            val id = tracks.find { it.trackerId == associatedTrackerId }?.remoteId
            val results = if (id != null) {
                getRecsById(id.toString())
            } else {
                getRecsBySearch(manga.ogTitle)
            }
            logcat { name + " > Results: " + results.size }

            results.ifEmpty { throw NoResultsException() }
        } catch (e: Exception) {
            // 'No results' should not be logged as it happens frequently and is expected
            if (e !is NoResultsException) {
                logcat(LogPriority.ERROR, e) { name }
            }
            throw e
        }

        return MangasPage(recs, false)
    }
}
