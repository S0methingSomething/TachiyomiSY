package exh.policy

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import kotlinx.serialization.Serializable
import mihon.core.navigation.LocalNavigator
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

/**
 * SY-specific file
 */
@Serializable
data object ChapterPolicyRoute : NavKey

@Composable
fun ChapterPolicyScreen() {
    val viewModel = metroViewModel<ChapterPolicyViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigator = LocalNavigator.current
    val filterEnabled by viewModel.contentFilterPreferences.enabled.collectAsState()
    val excludedTags by viewModel.contentFilterPreferences.excludedTags.collectAsState()
    Scaffold(
        topBar = { AppBar(title = stringResource(SYMR.strings.chapter_policy), navigateUp = navigator::pop) },
    ) { padding ->
        ChapterPolicyContent(
            state = state,
            onEdit = viewModel::edit,
            onSave = { viewModel.save() },
            onPreview = { viewModel.preview(it) },
            onExplain = { id -> state.previewManga?.let { viewModel.preview(it, id) } },
            filterEnabled = filterEnabled,
            excludedTags = excludedTags,
            onFilterEnabled = viewModel.contentFilterPreferences.enabled::set,
            onExcludedTags = viewModel.contentFilterPreferences.excludedTags::set,
            modifier = Modifier.padding(padding),
        )
    }
}

@Composable
private fun ChapterPolicyContent(
    state: ChapterPolicyViewModel.State,
    onEdit: (String) -> Unit,
    onSave: () -> Unit,
    onPreview: (Manga) -> Unit,
    onExplain: (Long) -> Unit,
    filterEnabled: Boolean,
    excludedTags: String,
    onFilterEnabled: (Boolean) -> Unit,
    onExcludedTags: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(SYMR.strings.content_filter), Modifier.weight(1f))
                Switch(checked = filterEnabled, onCheckedChange = onFilterEnabled)
            }
        }
        item { Text(stringResource(SYMR.strings.content_filter_help), Modifier.padding(horizontal = 16.dp)) }
        item {
            OutlinedTextField(
                value = excludedTags,
                onValueChange = onExcludedTags,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                label = { Text(stringResource(SYMR.strings.content_filter_tags)) },
            )
        }
        item {
            Text(stringResource(SYMR.strings.chapter_policy_help), Modifier.padding(horizontal = 16.dp))
        }
        item {
            OutlinedTextField(
                value = state.script,
                onValueChange = onEdit,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                minLines = 12,
                textStyle = androidx.compose.material3.MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
        item {
            Button(onClick = onSave, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(SYMR.strings.chapter_policy_save))
            }
        }
        state.message?.let { message -> item { Text(message, Modifier.padding(horizontal = 16.dp)) } }
        if (state.metadataSourceAvailable == false) {
            item {
                Text(
                    stringResource(SYMR.strings.chapter_policy_source_unavailable),
                    Modifier.padding(16.dp),
                )
            }
        }
        state.selection?.let { selection ->
            item {
                Text(
                    "${selection.selected.size} / ${selection.decisions.size} — ${state.previewManga?.title.orEmpty()}",
                    Modifier.padding(horizontal = 16.dp),
                )
            }
            selection.explanation?.let { explanation ->
                item { Text(explanation, Modifier.padding(16.dp)) }
            }
            items(selection.decisions, key = { "chapter:${it.chapter.id}" }) { decision ->
                Column(
                    Modifier.fillMaxWidth().clickable { onExplain(decision.chapter.id) }.padding(horizontal = 16.dp),
                ) {
                    Text(decision.chapter.name)
                    Text("${decision.reason} · ${decision.score ?: "—"}")
                    Text(decision.labels.joinToString(" · "))
                }
            }
        }
        item { Text(stringResource(SYMR.strings.chapter_policy_preview), Modifier.padding(horizontal = 16.dp)) }
        items(state.titles, key = { "manga:${it.id}" }) { manga ->
            Text(
                manga.title,
                Modifier.fillMaxWidth().clickable { onPreview(manga) }.padding(16.dp),
            )
        }
    }
}
