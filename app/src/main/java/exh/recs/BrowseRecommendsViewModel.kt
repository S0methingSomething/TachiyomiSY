package exh.recs

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import exh.metadata.metadata.RaisedSearchMetadata
import exh.recs.sources.RepositoryRecommendationPagingSource
import exh.source.ExhPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks

/**
 * SY-specific file
 */
@AssistedInject
class BrowseRecommendsViewModel(
    @Assisted private val args: BrowseRecommendsArgs,
    private val getManga: GetManga,
    private val registry: RecommendationProviderRegistry,
    private val repository: RecommendationRepository,
    sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    libraryPreferences: LibraryPreferences,
    coverCache: CoverCache,
    getRemoteManga: GetRemoteManga,
    getDuplicateLibraryManga: GetDuplicateLibraryManga,
    getCategories: GetCategories,
    setMangaCategories: SetMangaCategories,
    setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    updateManga: UpdateManga,
    addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    exhPreferences: ExhPreferences,
    uiPreferences: UiPreferences,
    deleteSavedSearchById: DeleteSavedSearchById,
    insertSavedSearch: InsertSavedSearch,
    getExhSavedSearch: GetExhSavedSearch,
    @AppCoroutineScope appScope: CoroutineScope,
    contentFilter: exh.policy.ContentFilter,
) : BrowseSourceViewModel(
    contentFilter = contentFilter,
    sourceId = when (args) {
        is BrowseRecommendsArgs.SingleSourceManga -> args.sourceId
        is BrowseRecommendsArgs.MergedSourceMangas -> args.results.recAssociatedSourceId ?: -1
    },
    listingQuery = null,
    sourceManager = sourceManager,
    sourcePreferences = sourcePreferences,
    libraryPreferences = libraryPreferences,
    coverCache = coverCache,
    getRemoteManga = getRemoteManga,
    getDuplicateLibraryManga = getDuplicateLibraryManga,
    getCategories = getCategories,
    setMangaCategories = setMangaCategories,
    setMangaDefaultChapterFlags = setMangaDefaultChapterFlags,
    getManga = getManga,
    updateManga = updateManga,
    addTracks = addTracks,
    getIncognitoState = getIncognitoState,
    exhPreferences = exhPreferences,
    uiPreferences = uiPreferences,
    appScope = appScope,
    deleteSavedSearchById = deleteSavedSearchById,
    insertSavedSearch = insertSavedSearch,
    getExhSavedSearch = getExhSavedSearch,
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(args: BrowseRecommendsArgs): BrowseRecommendsViewModel
    }

    val recommendationState: StateFlow<RecommendationProvider?>
        field = MutableStateFlow(null)

    @Volatile
    private var pagingSourceFactory: (() -> SourcePagingSource)? = null

    private var currentPagingSource: SourcePagingSource? = null

    override fun createSourcePagingSource(query: String, filters: FilterList): SourcePagingSource {
        return pagingSourceFactory!!().also { currentPagingSource = it }
    }

    override fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        // Overridden to prevent our custom metadata from being replaced from a cache
        return flatMapLatest { manga -> flowOf(manga to metadata) }
    }

    init {
        update { it.copy(filterable = false) }

        viewModelScope.launch(Dispatchers.IO) {
            val requests = when (args) {
                is BrowseRecommendsArgs.MergedSourceMangas -> {
                    flowOf(listOf(registry.merged(args.results)))
                }
                is BrowseRecommendsArgs.SingleSourceManga -> {
                    registry.observeRequests(getManga.subscribe(args.mangaId)) { sourceManager.getOrStub(args.sourceId) }
                }
            }
            requests.collectLatest { enabled ->
                val request = when (args) {
                    is BrowseRecommendsArgs.SingleSourceManga -> registry.find(enabled, args.recommendationSourceName)
                    is BrowseRecommendsArgs.MergedSourceMangas -> enabled.single()
                } ?: registry.merged(
                    exh.recs.batch.Results("", tachiyomi.i18n.sy.SYMR.strings.similar_titles.resourceId, null, emptyMap()),
                )
                var created = false
                pagingSourceFactory = {
                    RepositoryRecommendationPagingSource(repository, request, refresh = created).also { created = true }
                }
                recommendationState.value = request.provider
                currentPagingSource?.invalidate()
            }
        }
    }
}
