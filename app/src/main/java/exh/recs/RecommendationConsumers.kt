package exh.recs

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import tachiyomi.domain.manga.model.Manga
import java.util.concurrent.atomic.AtomicInteger

/**
 * SY-specific file
 * Apply the existing keyword ranking before self-exclusion, deduplication and the inline limit.
 */
fun RecommendationPage.websitePreview(seed: RecommendationSeed): List<Manga> {
    val title = seed.title.lowercase()
    val original = seed.originalTitle.lowercase()
    val ranked = batches.filter { it.keyword.isEmpty() } +
        batches.filter { it.keyword.lowercase() == title } +
        batches.filter { it.keyword.lowercase() == original && original != title } +
        batches.filter { it.keyword.isNotEmpty() && it.keyword.lowercase() !in listOf(title, original) }
            .sortedByDescending { it.keyword.length }
            .sortedBy { it.items.size }
    val seen = hashSetOf(seed.sourceId to seed.url)
    return ranked.flatMap { it.items }.map(RecommendationEntry::manga)
        .filter { seen.add(it.source to it.url) }.take(15)
}

fun Map<RecommendationProvider, RecommendationItemResult>.withRecommendation(
    provider: RecommendationProvider,
    result: RecommendationItemResult,
): Map<RecommendationProvider, RecommendationItemResult> =
    (this + (provider to result)).let { items ->
        items.toSortedMap(
            compareBy(
                { (items[it] as? RecommendationItemResult.Success)?.isEmpty ?: true },
                { it.orderIndex }, { it.name }, { it.category.resourceId },
                { it.id }, { it.associatedSourceId },
            ),
        )
    }

fun observeRecommendationManga(
    initial: Manga,
    subscribe: (String, Long) -> Flow<Manga?>,
): Flow<Manga> = if (initial.source == -1L) {
    flowOf(initial)
} else {
    subscribe(initial.url, initial.source).map { it ?: initial }.onStart { emit(initial) }
}

fun RecommendationRepository.websiteSuggestions(
    requests: Flow<List<RecommendationRequest>>,
    refreshes: Flow<Int>,
): Flow<Pair<RecommendationRequest?, List<Manga>>> {
    // Retain consumption across stateIn restarts when navigating away and back.
    val lastRefresh = AtomicInteger(0)
    return channelFlow {
        combine(requests, refreshes) { enabled, version ->
            enabled.firstOrNull { it.provider.id == exh.pref.RecommendationPreferences.PROVIDER_WEBSITE } to version
        }.collectLatest { (request, version) ->
            val refresh = version != lastRefresh.getAndSet(version)
            if (request == null) {
                send(null to emptyList())
            } else {
                observe(request, refresh = refresh).collect { result ->
                    send(request to if (result is RecommendationLoadState.Success) result.page.websitePreview(request.seed) else emptyList())
                }
            }
        }
    }
}
