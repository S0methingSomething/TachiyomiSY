// Adapted from https://github.com/keiyoushi/extensions-source (5582de79d8)
// Copyright extensions-source contributors, Apache-2.0
package exh.policy

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Instant

/**
 * SY-specific file
 * Keeps MangaDot upload fields before the extension's conversion and deduplication.
 */
internal object MangaDotMetadata {
    const val MEMO_KEY = "sy.chapterPolicy"
    private val json = Json { ignoreUnknownKeys = true }

    fun chapters(payload: String, language: String, volumes: Boolean): List<SChapter> {
        val queryLanguage = queryLanguage(language)
        val entries = json.parseToJsonElement(payload) as? JsonArray
            ?: error("MangaDot returned an invalid chapter list")
        return entries.map { it.jsonObject }
            .filter {
                val actualLanguage = it["language"]?.jsonPrimitive?.contentOrNull
                actualLanguage == null || actualLanguage.equals(language, true) ||
                    actualLanguage.equals(queryLanguage, true)
            }
            .map { upload ->
                val id = requireNotNull(upload["id"]?.jsonPrimitive?.contentOrNull)
                val origin = upload["source"]?.jsonPrimitive?.contentOrNull ?: "user"
                val number = upload[if (volumes) "volume_number" else "chapter_number"]
                    ?.jsonPrimitive?.contentOrNull
                val groups = (upload["groups"] as? JsonArray).orEmpty()
                    .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                    .ifEmpty {
                        listOfNotNull(
                            upload["group_name"]?.jsonPrimitive?.contentOrNull
                                ?: upload["scanlator_name"]?.jsonPrimitive?.contentOrNull,
                        )
                    }.filter { it.isNotBlank() }
                val displayName = upload["chapter_title"]?.jsonPrimitive?.contentOrNull
                    ?: upload["name"]?.jsonPrimitive?.contentOrNull
                val date = upload["date_added"]?.jsonPrimitive?.contentOrNull
                    ?.replace(" ", "T")?.let { Instant.parseOrNull(it) }
                SChapter.create().apply {
                    url = buildJsonObject {
                        put("id", id)
                        put("source", origin)
                        put("isVolume", volumes)
                    }.toString()
                    name = if (volumes) {
                        "Volume ${number ?: "0"}"
                    } else {
                        val prefix = "Chapter ${number ?: "0"}"
                        displayName?.takeIf { it.isNotBlank() }?.let { "$prefix: $it" } ?: prefix
                    }
                    chapter_number = if (volumes) 0f else number?.toFloatOrNull() ?: -1f
                    scanlator = groups.joinToString(" • ").ifBlank { null }
                    date_upload = date?.toEpochMilliseconds() ?: 0L
                    memo = buildJsonObject {
                        put(
                            MEMO_KEY,
                            buildJsonObject {
                                put("schema", 1)
                                put("provider", "mangadot")
                                put("id", id)
                                put("source", origin)
                                put("isVolume", volumes)
                                number?.let { put(if (volumes) "volume" else "number", it) }
                                if (!volumes) {
                                    upload["volume_number"]?.jsonPrimitive?.contentOrNull?.let { put("volume", it) }
                                }
                                upload["page_count"]?.jsonPrimitive?.intOrNull?.let { put("pages", it) }
                                put("groups", JsonArray(groups.map(::JsonPrimitive)))
                                date?.let { put("uploadedAt", it.toEpochMilliseconds()) }
                            },
                        )
                    }
                }
            }.asReversed()
    }

    fun queryLanguage(language: String): String = when (language) {
        "pt-BR" -> "pt-br"
        "es-419" -> "es-la"
        "zh-Hant" -> "zh-hk"
        else -> language
    }
}
