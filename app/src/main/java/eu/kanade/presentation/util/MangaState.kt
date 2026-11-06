package eu.kanade.presentation.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga

/**
 * Observes the given manga in the database and returns a [State] that updates as it changes.
 *
 * Shared implementation for the `getManga` composables exposed by the details, feed and
 * source-feed screen models (previously three identical copies).
 */
@Composable
fun getMangaState(
    initialManga: Manga,
    getManga: GetManga,
): State<Manga> {
    return produceState(initialValue = initialManga) {
        getManga.subscribe(initialManga.url, initialManga.source)
            .filterNotNull()
            .collectLatest { manga ->
                value = manga
            }
    }
}
