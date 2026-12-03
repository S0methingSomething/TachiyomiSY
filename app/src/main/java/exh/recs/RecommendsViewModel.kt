package exh.recs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
@AssistedInject
class RecommendsViewModel(
    @Assisted private val args: RecommendsArgs,
    sourceManager: SourceManager,
    private val getManga: GetManga,
    registry: RecommendationProviderRegistry,
    repository: RecommendationRepository,
) : ViewModel() {
    val state: StateFlow<State>
        field = MutableStateFlow(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(args: RecommendsArgs): RecommendsViewModel
    }

    init {
        viewModelScope.launch {
            val requests = when (args) {
                is RecommendsArgs.SingleSourceManga -> registry.observeRequests(
                    getManga.subscribe(args.mangaId),
                ) { manga ->
                    state.update { it.copy(title = manga.title) }
                    sourceManager.getOrStub(args.sourceId)
                }
                is RecommendsArgs.MergedSourceMangas -> flowOf(args.mergedResults.map(registry::merged))
            }
            requests.collectLatest { enabled ->
                state.update { it.copy(items = enabled.associate { request -> request.provider to RecommendationItemResult.Loading }) }
                coroutineScope {
                    enabled.forEach { request ->
                        launch {
                            repository.observe(request).collect { result ->
                                val item = when (result) {
                                    RecommendationLoadState.Loading -> RecommendationItemResult.Loading
                                    is RecommendationLoadState.Error -> RecommendationItemResult.Error(result.cause)
                                    is RecommendationLoadState.Success -> RecommendationItemResult.Success(result.page.items.map { it.manga })
                                }
                                state.update { it.copy(items = it.items.withRecommendation(request.provider, item)) }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun getManga(initialManga: Manga): androidx.compose.runtime.State<Manga> =
        produceState(initialValue = initialManga, initialManga.source, initialManga.url) {
            observeRecommendationManga(initialManga, getManga::subscribe).collectLatest { value = it }
        }

    @Immutable
    data class State(
        val title: String? = null,
        val items: Map<RecommendationProvider, RecommendationItemResult> = emptyMap(),
    ) {
        val progress: Int = items.count { it.value !is RecommendationItemResult.Loading }
        val total: Int = items.size
        val filteredItems = items.filter { (_, result) -> result.isVisible(false) }
    }
}

sealed interface RecommendationItemResult {
    data object Loading : RecommendationItemResult
    data class Error(val throwable: Throwable) : RecommendationItemResult
    data class Success(val result: List<Manga>) : RecommendationItemResult {
        val isEmpty get() = result.isEmpty()
    }
    fun isVisible(onlyShowHasResults: Boolean): Boolean =
        !onlyShowHasResults || (this is Success && !this.isEmpty)
}
