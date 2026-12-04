package tachiyomi.domain.chapter.service

import dev.zacsweers.metro.Inject
import tachiyomi.core.common.preference.PreferenceStore

/**
 * SY-specific file
 */
@Inject
class ChapterPolicyPreferences(preferenceStore: PreferenceStore) {
    val mangaDotRules = preferenceStore.getString("chapter_policy_mangadot", "")
}
