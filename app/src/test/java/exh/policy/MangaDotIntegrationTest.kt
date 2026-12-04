package exh.policy

import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MangaDot
import exh.pref.DelegateSourcePreferences
import exh.source.ContentMetadataSource
import exh.source.EnhancedHttpSource
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterPolicyEvaluator
import tachiyomi.domain.chapter.service.ChapterPolicyPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.ContentFilterPreferences
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
class MangaDotIntegrationTest {
    private open class GeneratedBase : Source by mockk(relaxed = true)
    private class LanguageSource : GeneratedBase()

    @Test
    fun `MangaDot legacy language ids match even when class package differs`() {
        val registration = AndroidSourceManager.DELEGATED_SOURCES.first { it.newSourceClass == MangaDot::class }
        val legacy = mockk<Source> { every { id } returns 5900936305360403385L }
        assertTrue(registration.matches(legacy))
        val unrelated = mockk<Source> { every { id } returns 7L }
        assertFalse(registration.matches(unrelated))
    }

    @Test
    fun `factory matching includes generated subclasses through their base class`() {
        val registration = AndroidSourceManager.Companion.DelegatedSource(
            "Generated", emptyList(), GeneratedBase::class.java.name, MangaDot::class, factory = true,
        )
        assertTrue(registration.matches(LanguageSource()))
        assertFalse(registration.copy(factory = false).matches(LanguageSource()))
    }

    @Test
    fun `enhanced source refresh supplies policy candidates and metadata capability`() = runTest {
        val store = InMemoryPreferenceStore()
        val preferences = ChapterPolicyPreferences(store)
        preferences.mangaDotRules.set(
            """
            candidate('eligible-upload'): (pages ?? 1) > 0
            tier('tier-s-verified', 4300): hasWord(group, 'viz')
            tier('asura', 1250): hasWord(group, 'asura')
            dedup('aggressive-policy'): (number ?? -1) >= 0 and not isVolume
            dedupKey('slot-flat'): number
            label 'Official': hasWord(group, 'viz')
            """.trimIndent(),
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val payload = when {
                chain.request().url.encodedPath.endsWith("/chapters/list") ->
                    """[
                      {"id":1,"chapter_number":1,"page_count":20,"group_name":"Asura"},
                      {"id":2,"chapter_number":1,"page_count":20,"group_name":"VIZ Media"}
                    ]"""
                chain.request().url.encodedPath.endsWith("/volumes") -> "[]"
                else -> """[{"_1":2},"pages/MangaDetailPage",{"_3":4},"data",{"_5":6},
                    "mangaData",{"_7":8},"manga",{"_9":10,"_11":12,"_13":14},
                    "genres",[],"tags",[],"content_rating","safe"]""".replace("\n", "")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(payload.toResponseBody()).build()
        }.build()
        try {
            val original = mockk<HttpSource>(relaxUnitFun = true) {
                every { id } returns 5900936305360403385L
                every { baseUrl } returns "https://mangadot.test"
                every { lang } returns "en"
                every { headers } returns Headers.Builder().build()
                every { this@mockk.client } returns client
            }
            val enhanced = EnhancedHttpSource(original, MangaDot(original, preferences), DelegateSourcePreferences(store))
            val remote = SManga.create().apply {
                url = "175"
                title = "Test"
            }
            val updated = enhanced.getMangaUpdate(remote, emptyList(), fetchDetails = false, fetchChapters = true)
            val canonical = updated.chapters.mapIndexed { index, chapter ->
                Chapter.create().copy(
                    id = index.toLong() + 1, mangaId = 10, url = chapter.url, name = chapter.name,
                    scanlator = chapter.scanlator, chapterNumber = chapter.chapter_number.toDouble(), memo = chapter.memo,
                )
            }
            val manga = Manga.create().copy(id = 10, source = original.id, url = "175")
            val result = ChapterPolicyEvaluator(preferences).evaluate(manga, canonical, preferences.mangaDotRules.get())
            assertEquals(2, result.decisions.size)
            assertEquals(listOf("VIZ Media"), result.selected.map { it.scanlator })

            val filterPreferences = ContentFilterPreferences(store)
            filterPreferences.enabled.set(true)
            val metadata = (enhanced.source() as ContentMetadataSource).getContentMetadata(manga.toSManga())
            assertTrue(ContentFilter.allowsMetadata(metadata, ""), metadata.toString())
            val manager = mockk<SourceManager> {
                io.mockk.coEvery { get(manga.source) } returns enhanced
            }
            assertSame(enhanced, manager.get(manga.source))
            assertTrue(ContentFilter(filterPreferences, manager, mockk<GetManga>()).allows(manga))
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
