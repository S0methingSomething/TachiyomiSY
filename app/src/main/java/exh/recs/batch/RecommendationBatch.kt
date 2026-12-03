package exh.recs.batch

import eu.kanade.domain.manga.model.toSManga
import exh.recs.RecommendationProvider
import exh.recs.RecommendationRepository
import exh.recs.RecommendationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 * Keep aggregation within the provider/source association used to open the resulting cards.
 */
suspend fun collectRecommendationBatch(
    seeds: List<Manga>,
    flags: Int,
    repository: RecommendationRepository,
    requests: suspend (Manga) -> List<RecommendationRequest>,
    filter: suspend (RecommendationProvider, List<Manga>) -> List<Manga>,
    acquire: () -> AutoCloseable,
    throttle: suspend () -> Unit,
    processing: (Manga, Int) -> Unit,
    failure: (RecommendationProvider, Exception) -> Unit,
): List<RankedSearchResults> {
    val resource = acquire()
    try {
        val groups = linkedMapOf<Pair<String, Long?>, Pair<RecommendationProvider, MutableList<Manga>>>()
        seeds.forEachIndexed { index, seed ->
            currentCoroutineContext().ensureActive()
            processing(seed, index + 1)
            val fetched = coroutineScope {
                requests(seed).filter { request ->
                    request.provider.isIncludedInBatch(flags)
                }.map { request ->
                    async {
                        try {
                            val page = repository.await(request)
                            request.provider to filter(request.provider, page.items.map { it.manga })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            failure(request.provider, e)
                            request.provider to emptyList()
                        }
                    }
                }.awaitAll()
            }
            fetched.forEach { (provider, mangas) ->
                if (mangas.isNotEmpty()) {
                    groups.getOrPut(provider.identity) { provider to mutableListOf() }.second.addAll(mangas)
                }
            }
            throttle()
        }
        currentCoroutineContext().ensureActive()
        return groups.values.map { (provider, mangas) ->
            val ranked = mangas.groupBy { it.source to it.url }.values.sortedByDescending { it.size }
                .associate { matches -> matches.first().toSManga() to matches.size }
            Results(provider.name, provider.category.resourceId, provider.associatedSourceId, ranked, provider.id)
        }
    } finally {
        resource.close()
    }
}

fun RecommendationProvider.isIncludedInBatch(flags: Int): Boolean =
    (associatedTrackerId == null || SearchFlags.hasIncludeTrackers(flags)) &&
        (associatedSourceId == null || SearchFlags.hasIncludeSources(flags))
