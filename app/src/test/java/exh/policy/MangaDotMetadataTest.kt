package exh.policy

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class MangaDotMetadataTest {
    @Test
    fun `preserves exact number alternatives and known metadata without inventing quality`() {
        val chapters = MangaDotMetadata.chapters(
            """[
              {"id":1,"source":"mirror","chapter_number":"12.10000001","volume_number":"2",
               "chapter_title":"Arrival","page_count":27,"language":"en","groups":[{"name":"Team"}]},
              {"id":2,"chapter_number":"12.10000001","language":"en"},
              {"id":3,"chapter_number":"13","language":"fr"}
            ]""",
            "en",
            false,
        )
        assertEquals(2, chapters.size)
        val chapter = chapters.last()
        val metadata = chapter.memo.getValue(MangaDotMetadata.MEMO_KEY).jsonObject
        assertEquals("12.10000001", metadata.getValue("number").jsonPrimitive.content)
        assertEquals("27", metadata.getValue("pages").jsonPrimitive.content)
        assertEquals("Team", chapter.scanlator)
        assertEquals("""{"id":"1","source":"mirror","isVolume":false}""", chapter.url)
        assertFalse("partial" in metadata)
        assertFalse("width" in metadata)
        assertFalse("uploadedAt" in metadata)
        assertEquals(0L, chapter.date_upload)
    }

    @Test
    fun `volume routes retain extension format and language mapping`() {
        val volume = MangaDotMetadata.chapters(
            """[{"id":9,"volume_number":"3","language":"pt-br","date_added":"2026-01-01T00:00:00Z"}]""",
            "pt-BR",
            true,
        ).single()
        assertEquals("""{"id":"9","source":"user","isVolume":true}""", volume.url)
        assertEquals("3", volume.memo.getValue(MangaDotMetadata.MEMO_KEY).jsonObject.getValue("volume").jsonPrimitive.content)
        assertEquals(1767225600000L, volume.date_upload)
    }

    @Test
    fun `malformed response cannot masquerade as remote deletion`() {
        assertThrows(IllegalStateException::class.java) {
            MangaDotMetadata.chapters("""{"error":"offline"}""", "en", false)
        }
    }
}
