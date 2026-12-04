package exh.source

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject

/**
 * SY-specific file
 * Complete source metadata, independent of optional tag-display preferences.
 */
interface ContentMetadataSource {
    suspend fun getContentMetadata(manga: SManga): JsonObject
}
