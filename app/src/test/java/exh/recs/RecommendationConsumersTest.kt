package exh.recs

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingSource
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.recs.sources.RepositoryRecommendationPagingSource
import exh.source.KeywordSearchOptions
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.sy.SYMR

/**
 * SY-specific file
 */
class RecommendationConsumersTest {
    private val seed = RecommendationSeed(1, 7, "/seed", "Title", "Original", "source", true, KeywordSearchOptions(), emptyList())
    private val website = RecommendationProvider("website", "Website", SYMR.strings.similar_titles, 7)
    private val materialize = NetworkToLocalManga(
        mockk<MangaRepository>().also {
            coEvery { it.insertNetworkManga(any(), false) } coAnswers { firstArg<List<Manga>>() }
        },
    )

    private fun entries(vararg urls: String) = RecommendationPage.freeze(
        MangasPage(
            urls.map { url ->
                SManga.create().apply {
                    title = url
                    this.url = url
                }
            },
            false,
        ),
        7,
    ).items

    private val page get() = RecommendationPage(entries("/1", "/2"), false, listOf(RecommendationBatch("", entries("/1", "/2"))))

    @Test
    fun `preview overview and browser reuse one completed website request and empty refresh clears preview`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        var calls = 0
        var result = page
        val request = RecommendationRequest(seed, website) { _, _ ->
            calls++
            result
        }
        val requests = MutableStateFlow(listOf(request))
        val refreshes = MutableStateFlow(0)
        val suggestions = repository.websiteSuggestions(requests, refreshes)
        var preview = emptyList<Manga>()
        val subscription = backgroundScope.launch {
            suggestions.collect { preview = it.second }
        }
        runCurrent()
        preview.map { it.url } shouldBe listOf("/1", "/2")
        repository.observe(request).first { it is RecommendationLoadState.Success }
        val browser = RepositoryRecommendationPagingSource(repository, request)
        (browser.load(PagingSource.LoadParams.Refresh(null, 25, false)) as PagingSource.LoadResult.Page).data.size shouldBe 2
        calls shouldBe 1
        result = RecommendationPage(emptyList(), false)
        refreshes.value++
        runCurrent()
        preview shouldBe emptyList()
        calls shouldBe 2
        subscription.cancel()
        runCurrent()
        val reopened = backgroundScope.launch { suggestions.collect { preview = it.second } }
        runCurrent()
        preview shouldBe emptyList()
        calls shouldBe 2
        reopened.cancel()
    }

    @Test
    fun `preview retains existing keyword ranking then removes seed duplicates and limits to fifteen`() {
        val twenty = entries(*Array(20) { "/$it" })
        val raw = RecommendationPage(
            twenty, false,
            listOf(
                RecommendationBatch("short", entries("/short")),
                RecommendationBatch("Original", entries("/original")),
                RecommendationBatch("Title", entries("/title", "/0")),
                RecommendationBatch("", entries("/seed", "/parse", "/0")),
                RecommendationBatch("long keyword", twenty),
            ),
        )
        val ranked = raw.websitePreview(seed)
        ranked.take(5).map { it.url } shouldBe listOf("/parse", "/0", "/title", "/original", "/short")
        ranked.size shouldBe 15
        ranked.map { it.url }.distinct().size shouldBe 15
        ranked.any { it.url == "/seed" } shouldBe false
    }

    @Test
    fun `changed title selects new seed and cancelled screen cannot publish into replacement`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val oldGate = CompletableDeferred<Unit>()
        val old = RecommendationRequest(seed, website) { _, _ ->
            oldGate.await()
            page
        }
        val replacement = old.copy(seed = seed.copy(title = "Updated"), load = { _, _ ->
            RecommendationPage(emptyList(), false)
        })
        val requests = MutableStateFlow(listOf(old))
        var current: Pair<RecommendationRequest?, List<Manga>>? = null
        backgroundScope.launch {
            repository.websiteSuggestions(requests, flowOf(0)).collect { current = it }
        }
        runCurrent()
        requests.value = listOf(replacement)
        runCurrent()
        current?.first?.seed?.title shouldBe "Updated"
        oldGate.complete(Unit)
        runCurrent()
        current?.first?.seed?.title shouldBe "Updated"
        current?.second shouldBe emptyList()
    }

    @Test
    fun `simultaneous overview completions retain both provider results atomically`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val registry = mockk<RecommendationProviderRegistry>()
        val manga = mockk<GetManga>()
        every { manga.subscribe(1L) } returns flowOf(Manga.create().copy(id = 1, ogTitle = "Title"))
        val gate = CompletableDeferred<Unit>()
        val a = RecommendationRequest(seed, website) { _, _ ->
            gate.await()
            page
        }
        val b = a.copy(provider = website.copy(id = "other"))
        every { registry.observeRequests(any(), any()) } returns flowOf(listOf(a, b))
        val model = RecommendsViewModel(
            RecommendsArgs.SingleSourceManga(1, 7), mockk(), manga, registry,
            RecommendationRepository(backgroundScope, materialize, disabledContentFilter()),
        )
        try {
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            model.state.value.items.values.filterIsInstance<RecommendationItemResult.Success>().size shouldBe 2
        } finally {
            model.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `card subscriptions use source and url and receive current favorite state`() = runTest {
        val initial = Manga.create().copy(source = 7, url = "/same")
        val first = MutableStateFlow<Manga?>(initial)
        val second = MutableStateFlow<Manga?>(initial.copy(source = 8))
        val subscriptions = mutableListOf<Pair<Long, String>>()
        val subscribe = { url: String, source: Long ->
            subscriptions += source to url
            if (source == 7L) first else second
        }
        var shown: Manga? = null
        val old = backgroundScope.launch { observeRecommendationManga(initial, subscribe).collect { shown = it } }
        runCurrent()
        first.value = initial.copy(favoriteAt = kotlin.time.Instant.fromEpochMilliseconds(1))
        runCurrent()
        shown?.favorite shouldBe true
        old.cancel()
        backgroundScope.launch { observeRecommendationManga(initial.copy(source = 8), subscribe).collect { shown = it } }
        runCurrent()
        first.value = initial.copy(favoriteAt = null, ogTitle = "Stale")
        second.value = initial.copy(source = 8, favoriteAt = kotlin.time.Instant.fromEpochMilliseconds(1), ogTitle = "Current")
        runCurrent()
        shown?.source shouldBe 8
        shown?.ogTitle shouldBe "Current"
        subscriptions shouldBe listOf(7L to "/same", 8L to "/same")
    }
}
