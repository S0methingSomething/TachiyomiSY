package exh.recs

import exh.pref.DelegateSourcePreferences
import exh.pref.RecommendationPreferences
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.track.interactor.GetTracks

/**
 * SY-specific file
 */
class RecommendationProviderRegistryTest {
    @Test
    fun `registry uses current enable order expand and keyword settings`() = runTest {
        val preferences = RecommendationPreferences(InMemoryPreferenceStore())
        val tracks = mockk<GetTracks>()
        coEvery { tracks.await(any<Long>()) } returns emptyList()
        val network = mockk<eu.kanade.tachiyomi.network.NetworkHelper>()
        io.mockk.every { network.client } returns mockk()
        val registry = RecommendationProviderRegistry(
            preferences, DelegateSourcePreferences(InMemoryPreferenceStore()), mockk(), tracks, mockk(relaxed = true), network, Json,
        )
        val original = preferences.providers.get()
        preferences.providers.set(original.reversed().map { it.copy(enabled = it.id != "anilist", autoExpand = true) })
        preferences.keywordSearchFullTitle.set(false)
        val requests = registry.requests(Manga.create().copy(source = 7), StubSource(7, "en", "Website"))
        requests.map { it.provider.id } shouldBe original.reversed().filter { it.id != "anilist" }.map { it.id }
        requests.all { it.provider.autoExpand } shouldBe true
        requests.all { !it.seed.options.searchFullTitle } shouldBe true
        registry.find(requests, "exh.recs.sources.WebsiteSuggestionPagingSource")?.provider?.id shouldBe "website"
        registry.find(requests, "website")?.provider?.id shouldBe "website"
        registry.find(requests, "anilist") shouldBe null
    }

    @Test
    fun `stable ids retain persisted ids and conditional extras`() {
        listOf(
            "WebsiteSuggestionPagingSource" to "website", "AniListPagingSource" to "anilist",
            "MyAnimeListPagingSource" to "myanimelist", "MangaUpdatesSimilarPagingSource" to "mangaupdates_similar",
            "MangaUpdatesCommunityPagingSource" to "mangaupdates_community",
            "MangaDexSimilarPagingSource" to "mangadex", "ComickPagingSource" to "comick",
        ).forEach { (name, id) -> RecommendationProviderRegistry.stableId(name) shouldBe id }
    }

    @Test
    fun `subscriptions wait for loaded titles and ignore favorite only changes`() = runTest {
        val preferences = RecommendationPreferences(InMemoryPreferenceStore())
        preferences.providers.set(preferences.providers.get().map { it.copy(enabled = it.id == "website") })
        val tracks = mockk<GetTracks>()
        every { tracks.subscribe(any<Long>()) } returns flowOf(emptyList())
        coEvery { tracks.await(any<Long>()) } returns emptyList()
        val network = mockk<eu.kanade.tachiyomi.network.NetworkHelper>()
        every { network.client } returns mockk()
        val registry = RecommendationProviderRegistry(
            preferences, DelegateSourcePreferences(InMemoryPreferenceStore()), mockk(), tracks, mockk(relaxed = true), network, Json,
        )
        val manga = MutableStateFlow(Manga.create().copy(id = 1, source = 7))
        val observed = mutableListOf<RecommendationSeed>()
        backgroundScope.launch {
            registry.observeRequests(manga) { StubSource(7, "en", "Website") }.collect {
                observed += it.single().seed
            }
        }
        runCurrent()
        observed.size shouldBe 0
        manga.value = manga.value.copy(ogTitle = "Loaded")
        runCurrent()
        observed.map { it.originalTitle } shouldBe listOf("Loaded")
        manga.value = manga.value.copy(ogTitle = "Updated")
        runCurrent()
        observed.map { it.originalTitle } shouldBe listOf("Loaded", "Updated")
        manga.value = manga.value.copy(favoriteAt = kotlin.time.Instant.fromEpochMilliseconds(1))
        runCurrent()
        observed.size shouldBe 2
    }
}
