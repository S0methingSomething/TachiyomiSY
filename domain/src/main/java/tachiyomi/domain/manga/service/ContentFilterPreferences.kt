package tachiyomi.domain.manga.service

import dev.zacsweers.metro.Inject
import tachiyomi.core.common.preference.PreferenceStore

/**
 * SY-specific file
 */
@Inject
class ContentFilterPreferences(store: PreferenceStore) {
    val enabled = store.getBoolean("metadata_content_filter_enabled", false)
    val excludedTags = store.getString("metadata_content_filter_excluded_tags", "")
}
