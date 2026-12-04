package tachiyomi.domain.chapter.service

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 */
class SelectChapterPolicyTest {
    private val preferences = ChapterPolicyPreferences(InMemoryPreferenceStore())
    private val getManga = mockk<GetManga>()
    private val getChapters = mockk<GetChaptersByMangaId>()
    private val selector = SelectChapterPolicy(ChapterPolicyEvaluator(preferences), preferences, getManga, getChapters)

    private fun chapter(id: Long, mangaId: Long, pages: Int) = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        chapterNumber = 1.0,
        url = "upload:$id",
        memo = buildJsonObject {
            put(
                "sy.chapterPolicy",
                buildJsonObject {
                    put("provider", "mangadot")
                    put("id", id.toString())
                    put("number", "1")
                    put("pages", pages)
                },
            )
        },
    )

    @Test
    fun `queued subset uses complete canonical series and merged series stay separate`() = runTest {
        preferences.mangaDotRules.set("score: pages\ndedup: true\ndedupKey: number")
        val losing = chapter(1, 10, 5)
        val winning = chapter(2, 10, 20)
        val otherSeries = chapter(3, 11, 10)
        coEvery { getManga.await(10) } returns Manga.create().copy(id = 10)
        coEvery { getManga.await(11) } returns Manga.create().copy(id = 11)
        coEvery { getChapters.await(10, false) } returns listOf(losing, winning)
        coEvery { getChapters.await(11, false) } returns listOf(otherSeries)

        assertEquals(listOf(otherSeries), selector.await(listOf(losing, otherSeries)))
        assertEquals(listOf(winning), selector.await(listOf(winning)))
    }

    @Test
    fun `disabled policy keeps input without loading or changing stored chapters`() = runTest {
        val input = listOf(chapter(1, 10, 5))
        assertEquals(input, selector.await(input))
        coVerify(exactly = 0) { getChapters.await(any(), any()) }
        coVerify(exactly = 0) { getManga.await(any<Long>()) }
    }
}
