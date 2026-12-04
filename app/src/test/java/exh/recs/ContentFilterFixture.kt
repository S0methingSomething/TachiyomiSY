package exh.recs

import exh.policy.ContentFilter
import io.mockk.mockk
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.service.ContentFilterPreferences

/**
 * SY-specific file
 */
fun disabledContentFilter() = ContentFilter(ContentFilterPreferences(InMemoryPreferenceStore()), mockk(), mockk())
