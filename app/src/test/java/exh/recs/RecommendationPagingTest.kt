package exh.recs

import androidx.paging.PagingSource
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RankedSearchMetadata
import exh.recs.sources.RepositoryRecommendationPagingSource
import exh.source.KeywordSearchOptions
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.i18n.sy.SYMR

/**
 * SY-specific file
 */
class RecommendationPagingTest {
    @Test
    fun `fresh paging adapters share snapshots retain metadata and continue pages`() = runTest {
        val repository = RecommendationRepository(backgroundScope, mockk(), disabledContentFilter())
        var calls = 0
        val metadata = RankedSearchMetadata().apply { rank = 4 }
        val request = RecommendationRequest(
            RecommendationSeed(1, 7, "/seed", "Title", "Title", "source", true, KeywordSearchOptions(), emptyList()),
            RecommendationProvider("anilist", "AniList", SYMR.strings.similar_titles, null),
        ) { page, _ ->
            calls++
            RecommendationPage.freeze(
                MetadataMangasPage(
                    listOf(
                        SManga.create().apply {
                            title = "Title"
                            url = "/$page"
                        },
                    ),
                    page == 1, listOf(metadata),
                ),
                null,
            )
        }
        val factory = { RepositoryRecommendationPagingSource(repository, request) }
        val a = factory()
        val b = factory()
        (a === b) shouldBe false
        val first = a.load(PagingSource.LoadParams.Refresh(null, 25, false)) as PagingSource.LoadResult.Page
        first.nextKey shouldBe 2
        (first.data.single().second as RankedSearchMetadata).rank shouldBe 4
        metadata.rank = 99
        val cached = b.load(PagingSource.LoadParams.Refresh(null, 25, false)) as PagingSource.LoadResult.Page
        (cached.data.single().second as RankedSearchMetadata).rank shouldBe 4
        calls shouldBe 1
        val next = a.load(PagingSource.LoadParams.Append(2, 25, false)) as PagingSource.LoadResult.Page
        next.data.single().first.url shouldBe "/2"
        next.nextKey shouldBe null
        a.invalidate()
        val replacement = factory()
        (replacement === a) shouldBe false
        replacement.load(PagingSource.LoadParams.Refresh(null, 25, false))
        calls shouldBe 2
        RepositoryRecommendationPagingSource(repository, request, refresh = true)
            .load(PagingSource.LoadParams.Refresh(null, 25, false))
        calls shouldBe 4
    }
}
