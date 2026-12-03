package exh.recs

import androidx.paging.PagingSource
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RankedSearchMetadata
import exh.recs.batch.RankedSearchResults
import exh.recs.sources.StaticResultPagingSource
import exh.recs.sources.materializeRecommendationPage
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * SY-specific file
 */
class RecommendationMaterializationTest {
    private val repository = mockk<MangaRepository>()
    private val materialize = NetworkToLocalManga(repository)
    private val remote = SManga.create().apply {
        title = "Title"
        url = "/same"
    }

    @Test
    fun `native conversion passes association and disables updates`() = runTest {
        coEvery { repository.insertNetworkManga(any(), false) } coAnswers { firstArg<List<Manga>>() }
        val result = materializeRecommendationPage(MangasPage(listOf(remote), false), 77, materialize)
        result.single().first.source shouldBe 77
        coVerify(exactly = 1) { repository.insertNetworkManga(match { it.single().source == 77L }, false) }
    }

    @Test
    fun `external conversion does not persist`() = runTest {
        val result = materializeRecommendationPage(MangasPage(listOf(remote), false), null, materialize)
        result.single().first.source shouldBe -1
        coVerify(exactly = 0) { repository.insertNetworkManga(any(), any()) }
    }

    @Test
    fun `static browser retains source and rank metadata`() = runTest {
        coEvery { repository.insertNetworkManga(any(), false) } coAnswers { firstArg<List<Manga>>() }
        val data = RankedSearchResults("Website", 1, 77, mapOf(remote to 9))
        val source = StaticResultPagingSource(data, materialize)
        val page = source.requestNextPage(null, 1)
        val loaded = source.getPageLoadResult(null, PagingSource.LoadParams.Refresh(null, 25, false), page)
        loaded.data.single().first.source shouldBe 77
        (loaded.data.single().second as RankedSearchMetadata).rank shouldBe 9
    }
}
