package exh.recs.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.BasePreferenceWidget
import eu.kanade.presentation.more.settings.widget.PreferenceGroupHeader
import eu.kanade.presentation.more.settings.widget.PrefsHorizontalPadding
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TrailingWidgetBuffer
import eu.kanade.presentation.util.Screen
import exh.pref.RecommendationPreferences
import exh.pref.RecommendationProviderConfig
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.DragHandle
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha

/**
 * SY-specific file
 */
class RecommendationSettingsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val recommendationPreferences = remember { context.appGraph.recommendationPreferences }
        val uiPreferences = remember { context.appGraph.uiPreferences }

        val showHomeOnRecommendationsPref = uiPreferences.showHomeOnRecommendations
        val showHomeOnRecommendations by showHomeOnRecommendationsPref.collectAsState()
        val searchFullTitle by recommendationPreferences.keywordSearchFullTitle.collectAsState()
        val searchOriginalTitle by recommendationPreferences.keywordSearchOriginalTitle.collectAsState()
        val searchTitleWords by recommendationPreferences.keywordSearchTitleWords.collectAsState()

        val providerConfigsPref = recommendationPreferences.providers
        val providerConfigs by providerConfigsPref.collectAsState()

        val itemsState = remember { mutableStateListOf<RecommendationProviderConfig>() }

        LaunchedEffect(providerConfigs) {
            if (itemsState != providerConfigs) {
                itemsState.clear()
                itemsState.addAll(providerConfigs)
            }
        }

        val lazyListState = rememberLazyListState()
        val haptic = LocalHapticFeedback.current
        val reorderableState = rememberReorderableLazyListState(
            lazyListState,
            onMove = { from, to ->
                // LazyColumn has a section header at index 0; provider items start at index 1.
                val fromIndex = from.index - 1
                val toIndex = to.index - 1
                if (fromIndex in itemsState.indices && toIndex in itemsState.indices) {
                    itemsState.add(toIndex, itemsState.removeAt(fromIndex))
                }
                haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            },
        )

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(SYMR.strings.pref_recommendation_settings),
                    scrollBehavior = scrollBehavior,
                    navigateUp = navigator::pop,
                )
            },
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = lazyListState,
                contentPadding = paddingValues,
            ) {
                item(key = "section_providers") {
                    PreferenceGroupHeader(title = stringResource(SYMR.strings.rec_section_providers))
                    Text(
                        text = stringResource(SYMR.strings.rec_providers_order_hint),
                        modifier = Modifier
                            .padding(horizontal = PrefsHorizontalPadding)
                            .secondaryItemAlpha(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(
                    items = itemsState,
                    key = { it.id },
                ) { provider ->
                    ReorderableItem(reorderableState, provider.id) {
                        RecommendationProviderItem(
                            provider = provider,
                            onDragFinished = { providerConfigsPref.set(itemsState.toList()) },
                            onToggleEnabled = { enabled ->
                                val index = itemsState.indexOfFirst { it.id == provider.id }
                                if (index != -1) {
                                    itemsState[index] = itemsState[index].copy(enabled = enabled)
                                    providerConfigsPref.set(itemsState.toList())
                                }
                            },
                            onToggleAutoExpand = { enabled ->
                                val index = itemsState.indexOfFirst { it.id == provider.id }
                                if (index != -1) {
                                    itemsState[index] = itemsState[index].copy(autoExpand = enabled)
                                    providerConfigsPref.set(itemsState.toList())
                                }
                            },
                        )
                    }
                }

                item(key = "section_finding_suggestions") {
                    PreferenceGroupHeader(title = stringResource(SYMR.strings.rec_section_finding_suggestions))
                    Text(
                        text = stringResource(SYMR.strings.rec_finding_suggestions_summary),
                        modifier = Modifier
                            .padding(horizontal = PrefsHorizontalPadding)
                            .secondaryItemAlpha(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                item(key = "keyword_search_full_title") {
                    SwitchRow(
                        title = stringResource(SYMR.strings.rec_search_by_title),
                        subtitle = stringResource(SYMR.strings.rec_search_by_title_example),
                        checked = searchFullTitle,
                        onCheckedChange = { recommendationPreferences.keywordSearchFullTitle.set(it) },
                    )
                }
                item(key = "keyword_search_original_title") {
                    SwitchRow(
                        title = stringResource(SYMR.strings.rec_search_by_original_title),
                        subtitle = stringResource(SYMR.strings.rec_search_by_original_title_example),
                        checked = searchOriginalTitle,
                        onCheckedChange = { recommendationPreferences.keywordSearchOriginalTitle.set(it) },
                    )
                }
                item(key = "keyword_search_title_words") {
                    SwitchRow(
                        title = stringResource(SYMR.strings.rec_search_by_title_words),
                        subtitle = stringResource(SYMR.strings.rec_search_by_title_words_example),
                        checked = searchTitleWords,
                        onCheckedChange = { recommendationPreferences.keywordSearchTitleWords.set(it) },
                    )
                }

                item(key = "section_navigation") {
                    PreferenceGroupHeader(title = stringResource(SYMR.strings.rec_section_navigation))
                }
                item(key = "home_button_preference") {
                    SwitchRow(
                        title = stringResource(SYMR.strings.pref_show_home_on_related_mangas),
                        subtitle = stringResource(SYMR.strings.pref_show_home_on_related_mangas_summary),
                        checked = showHomeOnRecommendations,
                        onCheckedChange = { showHomeOnRecommendationsPref.set(it) },
                    )
                }
            }
        }
    }

    @Composable
    private fun SwitchRow(
        title: String,
        subtitle: String?,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
    ) {
        TextPreferenceWidget(
            title = title,
            subtitle = subtitle?.takeIf { it.isNotBlank() },
            widget = {
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.padding(start = TrailingWidgetBuffer),
                )
            },
            onPreferenceClick = { onCheckedChange(!checked) },
        )
    }
}

@Composable
private fun ReorderableCollectionItemScope.RecommendationProviderItem(
    provider: RecommendationProviderConfig,
    onDragFinished: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleAutoExpand: (Boolean) -> Unit,
) {
    val (titleRes, descRes) = remember(provider.id) {
        when (provider.id) {
            RecommendationPreferences.PROVIDER_WEBSITE ->
                SYMR.strings.rec_provider_website to SYMR.strings.rec_provider_website_desc
            RecommendationPreferences.PROVIDER_ANILIST ->
                SYMR.strings.rec_provider_anilist to SYMR.strings.rec_provider_anilist_desc
            RecommendationPreferences.PROVIDER_MYANIMELIST ->
                SYMR.strings.rec_provider_myanimelist to SYMR.strings.rec_provider_myanimelist_desc
            RecommendationPreferences.PROVIDER_MANGAUPDATES_SIMILAR ->
                SYMR.strings.rec_provider_mangaupdates_similar to SYMR.strings.rec_provider_mangaupdates_similar_desc
            RecommendationPreferences.PROVIDER_MANGAUPDATES_COMMUNITY ->
                SYMR.strings.rec_provider_mangaupdates_community to SYMR.strings.rec_provider_mangaupdates_community_desc
            else ->
                SYMR.strings.pref_source_related_mangas to SYMR.strings.pref_source_related_mangas_summary
        }
    }

    Column {
        BasePreferenceWidget(
            title = stringResource(titleRes),
            subcomponent = {
                Text(
                    text = stringResource(descRes),
                    modifier = Modifier
                        .padding(horizontal = PrefsHorizontalPadding)
                        .secondaryItemAlpha(),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            icon = {
                val haptic = LocalHapticFeedback.current
                Icon(
                    imageVector = MaterialSymbols.Rounded.DragHandle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.draggableHandle(
                        onDragStarted = {
                            haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        },
                        onDragStopped = {
                            haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            onDragFinished()
                        },
                    ),
                )
            },
            widget = {
                Switch(
                    checked = provider.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.padding(start = TrailingWidgetBuffer),
                )
            },
        )
        AnimatedVisibility(
            visible = provider.enabled,
            enter = fadeIn() + expandVertically(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAutoExpand(!provider.autoExpand) }
                    .padding(start = 48.dp, end = PrefsHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(SYMR.strings.rec_auto_expand_grid),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = provider.autoExpand,
                    onCheckedChange = onToggleAutoExpand,
                )
            }
        }
    }
}
