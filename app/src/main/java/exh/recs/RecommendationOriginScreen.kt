package exh.recs

import androidx.navigation3.runtime.NavKey
import mihon.core.navigation.MangaRoute

/**
 * SY-specific file
 * Returns the earliest manga in the trailing details/recommendations chain, not the route before it.
 * A lone manga has no recommendation origin.
 */
fun findRecommendationOriginRoute(routes: List<NavKey>): NavKey? {
    val trailStart = routes.indexOfLast {
        it !is MangaRoute && it !is RecommendsRoute && it !is BrowseRecommendsRoute
    } + 1
    return routes.getOrNull(trailStart)?.takeIf {
        trailStart < routes.lastIndex && it is MangaRoute
    }
}
