package exh.recs

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import exh.metadata.metadata.RaisedSearchMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import mihon.core.metro.AppCoroutineScope
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 * Snapshots contain no mutable extension manga or metadata instances.
 */
data class RecommendationEntry(val manga: Manga, val metadataJson: String? = null) {
    fun metadata(): RaisedSearchMetadata? = metadataJson?.let {
        RaisedSearchMetadata.metadataJson.decodeFromString<RaisedSearchMetadata>(it)
    }
}

data class RecommendationBatch(val keyword: String, val items: List<RecommendationEntry>)

data class RecommendationPage(
    val items: List<RecommendationEntry>,
    val hasNextPage: Boolean,
    val batches: List<RecommendationBatch> = emptyList(),
) {
    companion object {
        fun freeze(page: MangasPage, sourceId: Long?): RecommendationPage {
            val metadata = (page as? MetadataMangasPage)?.mangasMetadata.orEmpty()
            return RecommendationPage(
                page.mangas.mapIndexed { index, remote ->
                    RecommendationEntry(
                        remote.toDomainManga(sourceId ?: -1),
                        metadata.getOrNull(index)?.let { RaisedSearchMetadata.metadataJson.encodeToString(it) },
                    )
                },
                page.hasNextPage,
            )
        }
    }
}

sealed interface RecommendationLoadState {
    data object Loading : RecommendationLoadState
    data class Success(val page: RecommendationPage) : RecommendationLoadState
    data class Error(val cause: Throwable) : RecommendationLoadState
}

/**
 * A load belongs to the repository, not a screen. Navigation gets five seconds to reacquire it;
 * refresh replaces its generation immediately. Only completed successes enter the 25-seed LRU.
 */
@Inject
@SingleIn(AppScope::class)
class RecommendationRepository(
    @AppCoroutineScope appScope: CoroutineScope,
    private val networkToLocalManga: NetworkToLocalManga,
    private val contentFilter: exh.policy.ContentFilter,
) {
    private val scope = CoroutineScope(appScope.coroutineContext + SupervisorJob(appScope.coroutineContext[Job]))
    private val lock = Any()
    private val searches = Semaphore(2)
    private val providers = Semaphore(5)
    private val cache = LinkedHashMap<RecommendationSeed, MutableMap<PageKey, RecommendationPage>>(25, 0.75f, true)
    private val active = mutableMapOf<PageKey, Entry>()
    private var generation = 0L

    private data class PageKey(val seed: RecommendationSeed, val provider: Pair<String, Long?>, val page: Int)
    private class Entry {
        val state = MutableStateFlow<RecommendationLoadState?>(null)
        var generation = 0L
        var consumers = 0
        var job: Job? = null
        var release: Job? = null
    }

    fun observe(request: RecommendationRequest, page: Int = 1, refresh: Boolean = false): Flow<RecommendationLoadState> = flow {
        val key = PageKey(request.seed, request.provider.identity, page)
        val entry = synchronized(lock) {
            val current = active.getOrPut(key) { Entry() }
            current.release?.cancel()
            current.consumers++
            if (refresh) {
                cache[request.seed]?.keys?.removeAll { it.provider == key.provider }
                active.filterKeys { it.seed == key.seed && it.provider == key.provider && it != key }
                    .forEach { (siblingKey, sibling) ->
                        start(siblingKey, sibling, request)
                    }
            }
            val cached = if (refresh) null else cache[request.seed]?.get(key)
            if (refresh || current.state.value == null || current.state.value is RecommendationLoadState.Error) {
                if (cached != null) {
                    current.state.value = RecommendationLoadState.Success(cached)
                } else {
                    start(key, current, request)
                }
            }
            current
        }
        try {
            emitAll(
                entry.state.filterNotNull()
                    .combine(contentFilter.preferences.enabled.changes().onStart { emit(contentFilter.preferences.enabled.get()) }) { state, _ -> state }
                    .combine(contentFilter.preferences.excludedTags.changes().onStart { emit(contentFilter.preferences.excludedTags.get()) }) { state, _ ->
                        if (state is RecommendationLoadState.Success) {
                            val page = state.page
                            RecommendationLoadState.Success(
                                page.copy(
                                    items = page.items.filter { contentFilter.allows(it.manga) },
                                    batches = page.batches.map { batch ->
                                        batch.copy(items = batch.items.filter { contentFilter.allows(it.manga) })
                                    },
                                ),
                            )
                        } else {
                            state
                        }
                    },
            )
        } finally {
            synchronized(lock) {
                entry.consumers--
                if (entry.consumers == 0) {
                    entry.release = scope.launch {
                        delay(5_000)
                        synchronized(lock) {
                            if (entry.consumers == 0 && active[key] === entry) {
                                active.remove(key)
                                entry.generation = ++generation
                                entry.job?.cancel()
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun await(request: RecommendationRequest, page: Int = 1, refresh: Boolean = false): RecommendationPage =
        when (val result = observe(request, page, refresh).first { it !is RecommendationLoadState.Loading }) {
            is RecommendationLoadState.Success -> result.page
            is RecommendationLoadState.Error -> throw result.cause
            RecommendationLoadState.Loading -> error("Unreachable loading state")
        }

    private fun start(key: PageKey, entry: Entry, request: RecommendationRequest) {
        entry.job?.cancel()
        val token = ++generation
        entry.generation = token
        entry.state.value = RecommendationLoadState.Loading
        entry.job = scope.launch {
            val result = try {
                val raw = providers.withPermit { request.load(key.page, searches) }
                RecommendationLoadState.Success(materialize(raw, request.provider.associatedSourceId))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                RecommendationLoadState.Error(error)
            }
            synchronized(lock) {
                if (active[key] !== entry || entry.generation != token) return@synchronized
                if (result is RecommendationLoadState.Success) {
                    cache.getOrPut(key.seed) { mutableMapOf() }[key] = result.page
                    while (cache.size > 25) cache.remove(cache.keys.first())
                }
                entry.state.value = result
            }
        }
    }

    private suspend fun materialize(page: RecommendationPage, sourceId: Long?): RecommendationPage {
        if (sourceId == null) return page
        val all = (page.items + page.batches.flatMap { it.items }).distinctBy { it.manga.source to it.manga.url }
        val local = networkToLocalManga(all.map { it.manga }, updateInfo = false)
            .associateBy { it.source to it.url }
        fun List<RecommendationEntry>.resolve() = map {
            it.copy(manga = local.getValue(it.manga.source to it.manga.url))
        }
        return page.copy(items = page.items.resolve(), batches = page.batches.map { it.copy(items = it.items.resolve()) })
    }
}
