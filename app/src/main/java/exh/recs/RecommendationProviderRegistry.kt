package exh.recs

import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import exh.pref.DelegateSourcePreferences
import exh.pref.RecommendationPreferences
import exh.pref.RecommendationProviderConfig
import exh.recs.sources.RecommendationPagingSource
import exh.recs.sources.TrackerRecommendationPagingSource
import exh.recs.sources.isComickSource
import exh.source.KeywordSearchOptions
import exh.source.fetchRelatedMangaBatches
import exh.source.getMainSource
import exh.source.isMdBasedSource
import exh.source.resolveRecommendationSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.GetTracks

/**
 * SY-specific file
 */
data class RecommendationProvider(
    val id: String,
    val name: String,
    val category: StringResource,
    val associatedSourceId: Long?,
    val associatedTrackerId: Long? = null,
    val autoExpand: Boolean = false,
    val orderIndex: Int = 0,
    val legacyName: String = id,
    val mergedResults: exh.recs.batch.RankedSearchResults? = null,
) {
    val identity get() = id to associatedSourceId
}

data class RecommendationSeed(
    val id: Long,
    val sourceId: Long,
    val url: String,
    val title: String,
    val originalTitle: String,
    val effectiveSource: String,
    val delegationEnabled: Boolean,
    val options: KeywordSearchOptions,
    val tracks: List<Pair<Long, Long>>,
)

data class RecommendationRequest(
    val seed: RecommendationSeed,
    val provider: RecommendationProvider,
    val load: suspend (page: Int, searchSemaphore: Semaphore) -> RecommendationPage,
) {
    val identity get() = seed to provider.identity
}

@Inject
class RecommendationProviderRegistry(
    private val preferences: RecommendationPreferences,
    private val delegatePreferences: DelegateSourcePreferences,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val network: NetworkHelper,
    private val json: Json,
) {
    fun observeRequests(mangas: Flow<Manga>, source: suspend (Manga) -> Source): Flow<List<RecommendationRequest>> =
        mangas.filter { it.ogTitle.isNotBlank() }
            .distinctUntilChangedBy { listOf(it.id, it.source, it.url, it.title, it.ogTitle) }
            .flatMapLatest { manga ->
                val settings = listOf(
                    preferences.providers.changes().map { Unit },
                    preferences.keywordSearchFullTitle.changes().map { Unit },
                    preferences.keywordSearchOriginalTitle.changes().map { Unit },
                    preferences.keywordSearchTitleWords.changes().map { Unit },
                    delegatePreferences.delegateSources.changes().map { Unit },
                    getTracks.subscribe(manga.id).map { Unit },
                )
                combine(settings.map { it.onStart { emit(Unit) } }) { Unit }
                    .mapLatest { requests(manga, source(manga)) }
            }
            .distinctUntilChangedBy { requests -> requests.map { it.identity to it.provider } }

    fun merged(data: exh.recs.batch.RankedSearchResults): RecommendationRequest {
        val backend = exh.recs.sources.StaticResultPagingSource(data, networkToLocalManga)
        val provider = RecommendationProvider(
            data.recProviderId ?: "batch:${data.recSourceName}:${data.recSourceCategoryResId}", backend.name, backend.category,
            backend.associatedSourceId, mergedResults = data,
        )
        // Freeze once; neither a caller nor an adapter can mutate another consumer's metadata.
        val frozen = data.results.entries.map { (remote, rank) ->
            RecommendationPage.freeze(
                eu.kanade.tachiyomi.source.model.MetadataMangasPage(
                    listOf(remote), false, listOf(exh.metadata.metadata.RankedSearchMetadata().apply { this.rank = rank }),
                ),
                data.recAssociatedSourceId,
            ).items.single()
        }
        val key = json.encodeToString(frozen.map { it.manga to it.metadataJson })
        val seed = RecommendationSeed(
            -1, data.recAssociatedSourceId ?: -1, key, data.recSourceName, "", "", false,
            KeywordSearchOptions(), emptyList(),
        )
        return RecommendationRequest(seed, provider) { page, _ ->
            RecommendationPage(frozen.drop((page - 1) * 25).take(25), frozen.size > page * 25)
        }
    }

    suspend fun requests(manga: Manga, source: Source): List<RecommendationRequest> {
        val resolved = source.resolveRecommendationSource()
        val options = KeywordSearchOptions(
            preferences.keywordSearchFullTitle.get(),
            preferences.keywordSearchOriginalTitle.get(),
            preferences.keywordSearchTitleWords.get(),
        )
        val seed = RecommendationSeed(
            manga.id, manga.source, manga.url, manga.title, manga.ogTitle,
            "${resolved.id}:${resolved::class.qualifiedName}", delegatePreferences.delegateSources.get(),
            options, getTracks.await(manga.id).map { it.trackerId to it.remoteId }.sortedBy { it.first },
        )
        val configurations = buildList {
            addAll(preferences.providers.get().filter { it.enabled })
            if (source.isMdBasedSource() && seed.delegationEnabled) add(RecommendationProviderConfig("mangadex"))
            if (source.isComickSource()) add(RecommendationProviderConfig("comick"))
        }
        return configurations.mapIndexedNotNull { order, config ->
            val id = config.id
            if (id == RecommendationPreferences.PROVIDER_WEBSITE &&
                (resolved.disableRelatedMangas || (!resolved.supportsRelatedMangas && resolved.disableRelatedMangasBySearch))
            ) {
                return@mapIndexedNotNull null
            }
            val provider = if (id == RecommendationPreferences.PROVIDER_WEBSITE) {
                RecommendationProvider(
                    id, source.name, tachiyomi.i18n.sy.SYMR.strings.related_mangas_website_suggestions,
                    manga.source, autoExpand = config.autoExpand, orderIndex = order,
                    legacyName = "exh.recs.sources.WebsiteSuggestionPagingSource",
                )
            } else {
                val backend = backend(id, manga, source) ?: return@mapIndexedNotNull null
                RecommendationProvider(
                    id, backend.name, backend.category, backend.associatedSourceId,
                    (backend as? TrackerRecommendationPagingSource)?.associatedTrackerId,
                    config.autoExpand, order, backend::class.qualifiedName!!,
                )
            }
            RecommendationRequest(seed, provider) { page, semaphore ->
                withContext(Dispatchers.IO) {
                    if (id == RecommendationPreferences.PROVIDER_WEBSITE) {
                        val batches = mutableListOf<RecommendationBatch>()
                        val failures = mutableListOf<Throwable>()
                        resolved.fetchRelatedMangaBatches(manga.toSManga(), options, semaphore, onFailure = {
                            synchronized(failures) { failures += it }
                        }) { (keyword, results) ->
                            val frozen = RecommendationPage.freeze(MangasPage(results, false), provider.associatedSourceId)
                            synchronized(batches) { batches += RecommendationBatch(keyword, frozen.items) }
                        }
                        // Partial failures are retryable, not completed cache entries.
                        failures.firstOrNull()?.let { throw it }
                        RecommendationPage(batches.flatMap { it.items }.distinctBy { it.manga.url }, false, batches.toList())
                    } else {
                        val fresh = backend(id, manga, source)!!
                        val raw = try {
                            fresh.requestNextPage(null, page)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: tachiyomi.data.source.NoResultsException) {
                            MangasPage(emptyList(), false)
                        }
                        RecommendationPage.freeze(raw, provider.associatedSourceId)
                    }
                }
            }
        }
    }

    private fun backend(id: String, manga: Manga, source: Source): RecommendationPagingSource? = when (id) {
        RecommendationPreferences.PROVIDER_ANILIST ->
            exh.recs.sources.AniListPagingSource(manga, networkToLocalManga, getTracks, trackerManager, network.client, json)
        RecommendationPreferences.PROVIDER_MYANIMELIST ->
            exh.recs.sources.MyAnimeListPagingSource(manga, networkToLocalManga, getTracks, trackerManager, network.client, json)
        RecommendationPreferences.PROVIDER_MANGAUPDATES_SIMILAR ->
            exh.recs.sources.MangaUpdatesSimilarPagingSource(manga, networkToLocalManga, getTracks, trackerManager, network.client, json)
        RecommendationPreferences.PROVIDER_MANGAUPDATES_COMMUNITY ->
            exh.recs.sources.MangaUpdatesCommunityPagingSource(manga, networkToLocalManga, getTracks, trackerManager, network.client, json)
        "mangadex" -> exh.md.similar.MangaDexSimilarPagingSource(
            manga, source.getMainSource() as eu.kanade.tachiyomi.source.online.all.MangaDex, networkToLocalManga,
        )
        "comick" -> exh.recs.sources.ComickPagingSource(manga, source, networkToLocalManga, network.client, json)
        else -> null
    }

    fun find(requests: List<RecommendationRequest>, routeName: String): RecommendationRequest? =
        requests.firstOrNull { it.provider.id == routeName || it.provider.legacyName == routeName }

    companion object {
        fun stableId(className: String): String = when (className.substringAfterLast('.')) {
            "WebsiteSuggestionPagingSource" -> RecommendationPreferences.PROVIDER_WEBSITE
            "AniListPagingSource" -> RecommendationPreferences.PROVIDER_ANILIST
            "MyAnimeListPagingSource" -> RecommendationPreferences.PROVIDER_MYANIMELIST
            "MangaUpdatesSimilarPagingSource" -> RecommendationPreferences.PROVIDER_MANGAUPDATES_SIMILAR
            "MangaUpdatesCommunityPagingSource" -> RecommendationPreferences.PROVIDER_MANGAUPDATES_COMMUNITY
            "MangaDexSimilarPagingSource" -> "mangadex"
            "ComickPagingSource" -> "comick"
            else -> error("Unknown recommendation provider: $className")
        }
    }
}
