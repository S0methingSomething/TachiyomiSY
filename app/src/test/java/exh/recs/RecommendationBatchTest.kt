package exh.recs

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.pref.DelegateSourcePreferences
import exh.pref.RecommendationPreferences
import exh.recs.batch.RecommendationSearchHelper
import exh.recs.batch.SearchFlags
import exh.recs.batch.collectRecommendationBatch
import exh.source.KeywordSearchOptions
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.sy.SYMR

/**
 * SY-specific file
 */
class RecommendationBatchTest {
    private val native = RecommendationProvider("website", "Website", SYMR.strings.similar_titles, 7)
    private val seed = RecommendationSeed(1, 7, "/seed", "Title Words", "Original Words", "source", true, KeywordSearchOptions(), emptyList())
    private val materialize = NetworkToLocalManga(
        mockk<MangaRepository>().also {
            coEvery { it.insertNetworkManga(any(), false) } coAnswers { firstArg<List<Manga>>() }
        },
    )
    private val seeds = listOf(Manga.create().copy(id = 1, source = 7), Manga.create().copy(id = 2, source = 8))

    private fun page(source: Long?) = RecommendationPage.freeze(
        MangasPage(
            listOf(
                SManga.create().apply {
                    title = "Same"
                    url = "/same"
                },
            ),
            false,
        ),
        source,
    )

    @Test
    fun `colliding website paths retain associations and same source occurrences aggregate`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val results = collectRecommendationBatch(
            seeds + seeds.first().copy(id = 3), SearchFlags.INCLUDE_SOURCES, repository,
            requests = { manga ->
                listOf(RecommendationRequest(seed.copy(id = manga.id, sourceId = manga.source), native.copy(associatedSourceId = manga.source)) { _, _ -> page(manga.source) })
            },
            filter = { _, mangas -> mangas }, acquire = { AutoCloseable {} }, throttle = {}, processing = { _, _ -> },
            failure = { _, error -> throw error },
        )
        results.map { it.recAssociatedSourceId } shouldBe listOf(7L, 8L)
        results.map { it.results.values.single() } shouldBe listOf(2, 1)
        results.all { it.recProviderId == "website" } shouldBe true
        val registry = RecommendationProviderRegistry(mockk(), mockk(), materialize, mockk(), mockk(), mockk(), Json)
        results.forEach { result ->
            val request = registry.merged(result)
            val loaded = repository.await(request)
            loaded.items.single().manga.source shouldBe result.recAssociatedSourceId
            (loaded.items.single().metadata() as exh.metadata.metadata.RankedSearchMetadata).rank shouldBe result.results.values.single()
            val changed = result.copy(
                results = result.results.mapKeys { (remote, _) ->
                    SManga.create().apply {
                        title = "Updated"
                        url = remote.url
                    }
                },
            )
            repository.await(registry.merged(changed)).items.single().manga.title shouldBe "Updated"
        }
    }

    @Test
    fun `external ranking remains provider local and source tracker flags select only their providers`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val tracker = native.copy(id = "anilist", associatedSourceId = null, associatedTrackerId = 1)
        val otherTracker = tracker.copy(id = "myanimelist", associatedTrackerId = 2)
        var nativeCalls = 0
        var trackerCalls = 0
        suspend fun search(flags: Int) = collectRecommendationBatch(
            seeds, flags, repository,
            requests = { manga ->
                listOf(
                    RecommendationRequest(seed.copy(id = manga.id), native) { _, _ ->
                        nativeCalls++
                        page(7)
                    },
                    RecommendationRequest(seed.copy(id = manga.id), tracker) { _, _ ->
                        trackerCalls++
                        page(null)
                    },
                    RecommendationRequest(seed.copy(id = manga.id), otherTracker) { _, _ ->
                        trackerCalls++
                        page(null)
                    },
                )
            },
            filter = { _, mangas -> mangas }, acquire = { AutoCloseable {} }, throttle = {}, processing = { _, _ -> },
            failure = { _, error -> throw error },
        )
        val external = search(SearchFlags.INCLUDE_TRACKERS)
        nativeCalls shouldBe 0
        trackerCalls shouldBe 4
        external.map { it.recProviderId } shouldBe listOf("anilist", "myanimelist")
        external.map { it.results.values.single() } shouldBe listOf(2, 2)
        search(SearchFlags.INCLUDE_SOURCES).map { it.recProviderId } shouldBe listOf("website")
        nativeCalls shouldBe 2
    }

    @Test
    fun `batch uses the real registry disabled providers and keyword options`() = runTest {
        val preferences = RecommendationPreferences(InMemoryPreferenceStore())
        preferences.providers.set(preferences.providers.get().map { it.copy(enabled = it.id == "website") })
        preferences.keywordSearchFullTitle.set(false)
        preferences.keywordSearchOriginalTitle.set(false)
        preferences.keywordSearchTitleWords.set(true)
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val source = object : Source by StubSource(7, "en", "Website") {
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                queries += query
                return MangasPage(emptyList(), false)
            }
        }
        val tracks = mockk<GetTracks>()
        coEvery { tracks.await(any<Long>()) } returns emptyList()
        val network = mockk<eu.kanade.tachiyomi.network.NetworkHelper>()
        every { network.client } returns mockk()
        val registry = RecommendationProviderRegistry(
            preferences, DelegateSourcePreferences(InMemoryPreferenceStore()), materialize, tracks, mockk(relaxed = true), network, Json,
        )
        collectRecommendationBatch(
            listOf(seeds.first().copy(ogTitle = "Title Words")), SearchFlags.INCLUDE_SOURCES or SearchFlags.INCLUDE_TRACKERS,
            RecommendationRepository(backgroundScope, materialize, disabledContentFilter()), requests = { registry.requests(it, source) },
            filter = { provider, mangas ->
                provider.id shouldBe "website"
                mangas
            },
            acquire = { AutoCloseable {} }, throttle = {}, processing = { _, _ -> }, failure = { _, error -> throw error },
        )
        queries.sorted() shouldBe listOf("title", "words")
    }

    @Test
    fun `hide library compares actual source and url and leaves other source collisions visible`() = runTest {
        val helper = RecommendationSearchHelper(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
        val existing = Manga.create().copy(id = 10, source = 7, url = "/same")
        val library = listOf(mockk<LibraryManga>().also { every { it.manga } returns existing })
        val candidates = listOf(existing.copy(id = -1), existing.copy(source = 8, id = -1))
        with(helper) {
            candidates.filterLibraryItemsIfEnabled(native, SearchFlags.HIDE_LIBRARY_RESULTS, library, emptyList())
                .map { it.source } shouldBe listOf(8L)
            candidates.filterLibraryItemsIfEnabled(native, 0, library, emptyList()) shouldBe candidates
        }
    }

    @Test
    fun `hide library keeps tracker associations separate when remote paths collide`() = runTest {
        io.mockk.mockkStatic(android.net.Uri::class)
        try {
            every { android.net.Uri.parse(any()) } answers {
                val parsedPath = java.net.URI(firstArg<String>()).path
                mockk<android.net.Uri>().also { every { it.path } returns parsedPath }
            }
            val helper = RecommendationSearchHelper(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
            val track = mockk<tachiyomi.domain.track.model.Track>()
            every { track.trackerId } returns 1
            every { track.remoteUrl } returns "https://tracker/manga/123"
            val candidate = Manga.create().copy(source = -1, url = "https://other/manga/123")
            with(helper) {
                listOf(candidate).filterLibraryItemsIfEnabled(
                    native.copy(associatedSourceId = null, associatedTrackerId = 1),
                    SearchFlags.HIDE_LIBRARY_RESULTS, emptyList(), listOf(track),
                ) shouldBe emptyList()
                listOf(candidate).filterLibraryItemsIfEnabled(
                    native.copy(associatedSourceId = null, associatedTrackerId = 2),
                    SearchFlags.HIDE_LIBRARY_RESULTS, emptyList(), listOf(track),
                ) shouldBe listOf(candidate)
            }
        } finally {
            io.mockk.unmockkStatic(android.net.Uri::class)
        }
    }

    @Test
    fun `cancellation closes resources once emits no result and leaves another consumer alive`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val gate = CompletableDeferred<Unit>()
        var cancelled = 0
        var acquired = 0
        var released = 0
        var finished = false
        val request = RecommendationRequest(seed, native) { _, _ ->
            try {
                gate.await()
                page(7)
            } finally {
                cancelled++
            }
        }
        val other = backgroundScope.async { repository.await(request) }
        val batch = launch {
            collectRecommendationBatch(
                seeds, SearchFlags.INCLUDE_SOURCES, repository, requests = { listOf(request) },
                filter = { _, mangas -> mangas }, acquire = {
                    acquired++
                    AutoCloseable { released++ }
                },
                throttle = {}, processing = { _, _ -> }, failure = { _, error -> throw error },
            )
            finished = true
        }
        runCurrent()
        batch.cancelAndJoin()
        acquired shouldBe 1
        released shouldBe 1
        finished shouldBe false
        advanceTimeBy(5_001)
        cancelled shouldBe 0
        gate.complete(Unit)
        runCurrent()
        other.await().items.size shouldBe 1
        released shouldBe 1
        finished shouldBe false
    }
}
