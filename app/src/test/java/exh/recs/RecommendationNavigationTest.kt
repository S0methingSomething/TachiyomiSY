package exh.recs

import io.kotest.matchers.shouldBe
import mihon.core.navigation.HomeRoute
import mihon.core.navigation.MangaRoute
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class RecommendationNavigationTest {
    private val manga = MangaRoute(1)
    private val recommendations = RecommendsRoute(RecommendsArgs.SingleSourceManga(1, 2))
    private val browser = BrowseRecommendsRoute(BrowseRecommendsArgs.SingleSourceManga(1, 2, "website"), false)

    @Test
    fun `recommendation trail returns to its first manga`() {
        findRecommendationOriginRoute(listOf(HomeRoute, manga, recommendations, MangaRoute(3))) shouldBe manga
    }

    @Test
    fun `a lone manga has no origin`() {
        findRecommendationOriginRoute(listOf(HomeRoute, manga)) shouldBe null
    }

    @Test
    fun `provider browser is part of the trail`() {
        findRecommendationOriginRoute(listOf(HomeRoute, manga, recommendations, browser, MangaRoute(3))) shouldBe manga
    }

    @Test
    fun `an unrelated route breaks the trail`() {
        findRecommendationOriginRoute(listOf(manga, recommendations, HomeRoute, MangaRoute(3))) shouldBe null
    }

    @Test
    fun `origin selection retains the root`() {
        val routes = listOf(manga, recommendations, MangaRoute(3))
        val origin = findRecommendationOriginRoute(routes)
        routes.take(routes.indexOfLast { it == origin } + 1) shouldBe listOf(manga)
    }
}
