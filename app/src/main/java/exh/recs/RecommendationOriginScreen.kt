package exh.recs

import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.tachiyomi.ui.manga.MangaScreen

/**
 * Walks the navigator stack backwards through the details/recommendations trail and returns the
 * first screen *before* it -- the screen a "home" button should pop back to.
 *
 * Shared by [RecommendsScreen]'s app bar and [MangaToolbar] (for details screens opened from a
 * recommendations trail). Previously duplicated in both.
 */
fun Navigator.findRecommendationOriginScreen(): Screen? {
    var trailStartIndex = -1
    for (i in items.lastIndex downTo 0) {
        val screen = items[i]
        if (screen is MangaScreen || screen is RecommendsScreen || screen is BrowseRecommendsScreen) {
            trailStartIndex = i
        } else {
            break
        }
    }
    return if (trailStartIndex in 0 until items.lastIndex) {
        items[trailStartIndex]
    } else {
        null
    }
}
