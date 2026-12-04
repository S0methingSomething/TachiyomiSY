package exh.policy

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

/**
 * SY-specific file
 * Does not compose a title's details until metadata has passed.
 */
@Composable
fun ContentFilterGate(mangaId: Long, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val graph = remember { context.appGraph }
    val enabled by graph.contentFilter.preferences.enabled.collectAsState()
    val excludedTags by graph.contentFilter.preferences.excludedTags.collectAsState()
    key(mangaId, enabled, excludedTags) {
        val allowed by produceState<Boolean?>(null) {
            value = !enabled || graph.contentFilter.allowsId(mangaId)
        }
        if (!enabled || allowed == true) {
            content()
        } else {
            val navigator = LocalNavigator.current
            Column {
                Text(stringResource(if (allowed == null) SYMR.strings.content_filter_checking else SYMR.strings.content_filter_hidden))
                TextButton(onClick = navigator::pop) { Text(stringResource(SYMR.strings.content_filter_back)) }
            }
        }
    }
}
