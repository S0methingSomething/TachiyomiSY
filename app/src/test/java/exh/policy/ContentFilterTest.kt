package exh.policy

import eu.kanade.tachiyomi.source.Source
import exh.source.ContentMetadataSource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.ContentFilterPreferences
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
class ContentFilterTest {
    private val preferences = ContentFilterPreferences(InMemoryPreferenceStore())
    private val manager = mockk<SourceManager>()
    private val getManga = mockk<GetManga>()
    private val filter = ContentFilter(preferences, manager, getManga)
    private val manga = Manga.create().copy(source = 7, url = "series")
    private val safe = Json.parseToJsonElement("""{"rating":"safe","adult":false,"tags":["Adventure","Gore"]}""") as JsonObject

    @Test
    fun `disabled filter performs no metadata requests`() = runTest {
        assertTrue(filter.allows(manga))
    }

    @Test
    fun `unsupported missing failed and adult metadata fail closed`() = runTest {
        preferences.enabled.set(true)
        coEvery { manager.get(7) } returns mockk<Source>()
        assertFalse(filter.allows(manga))
        val source = mockk<Source>(moreInterfaces = arrayOf(ContentMetadataSource::class))
        coEvery { manager.get(7) } returns source
        coEvery { (source as ContentMetadataSource).getContentMetadata(any()) } throws IllegalStateException("offline")
        assertFalse(filter.allows(manga))
        assertFalse(ContentFilter.allowsMetadata(JsonObject(emptyMap()), ""))
        assertFalse(ContentFilter.allowsMetadata(Json.parseToJsonElement("""{"rating":"suggestive","adult":false,"tags":[]}""") as JsonObject, ""))
        assertFalse(ContentFilter.allowsMetadata(Json.parseToJsonElement("""{"rating":"safe","adult":true,"tags":[]}""") as JsonObject, ""))
    }

    @Test
    fun `cache stores metadata not decisions so edited exclusions take effect`() = runTest {
        preferences.enabled.set(true)
        val source = mockk<Source>(moreInterfaces = arrayOf(ContentMetadataSource::class))
        coEvery { manager.get(7) } returns source
        var requests = 0
        coEvery { (source as ContentMetadataSource).getContentMetadata(any()) } answers {
            requests++
            safe
        }
        assertTrue(filter.allows(manga))
        preferences.excludedTags.set(" Romance,\n GORE ")
        assertFalse(filter.allows(manga))
        assertEquals(1, requests)
        preferences.excludedTags.set("Romance")
        assertTrue(filter.allows(manga))
    }

    @Test
    fun `cancellation is not converted to an allowed or blocked result`() = runTest {
        preferences.enabled.set(true)
        val source = mockk<Source>(moreInterfaces = arrayOf(ContentMetadataSource::class))
        coEvery { manager.get(7) } returns source
        coEvery { (source as ContentMetadataSource).getContentMetadata(any()) } throws CancellationException()
        try {
            filter.allows(manga)
            error("Cancellation must propagate")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun `detail decoder reads complete tags and rejects malformed cycles`() {
        val detail = Json.parseToJsonElement(
            """{"pages/MangaDetailPage":{"data":{"mangaData":{"manga":{
               "genres":["Adventure"],"content_rating":"safe",
               "tags":[{"is_adult":false,"tags":[{"name":"Gore","is_adult":false}]}]
            }}}}}""",
        )
        val metadata = MangaDotContentMetadata.parse(flatten(detail))
        assertFalse(ContentFilter.allowsMetadata(metadata, "gore"))
        assertTrue(ContentFilter.allowsMetadata(metadata, "romance"))
        assertThrows(IllegalArgumentException::class.java) {
            MangaDotContentMetadata.parse("""[["Z",0]]""")
        }
    }

    private fun flatten(root: JsonElement): String {
        val slots = mutableListOf<JsonElement>(JsonNull)
        fun add(element: JsonElement): Int {
            val index = slots.size
            slots += JsonNull
            slots[index] = when (element) {
                is JsonObject -> JsonObject(element.map { (key, value) -> "_${add(JsonPrimitive(key))}" to JsonPrimitive(add(value)) }.toMap())
                is JsonArray -> JsonArray(element.map { JsonPrimitive(add(it)) })
                else -> element
            }
            return index
        }
        val index = add(root)
        slots[0] = JsonArray(listOf(JsonPrimitive("Z"), JsonPrimitive(index)))
        return JsonArray(slots).toString()
    }
}
