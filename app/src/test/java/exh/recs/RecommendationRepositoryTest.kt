package exh.recs

import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.source.KeywordSearchOptions
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.sy.SYMR

/**
 * SY-specific file
 */
class RecommendationRepositoryTest {
    private val seed = RecommendationSeed(1, 7, "/seed", "Title", "Original", "source", true, KeywordSearchOptions(), emptyList())
    private val provider = RecommendationProvider("website", "Website", SYMR.strings.similar_titles, 7)
    private val materialize = NetworkToLocalManga(
        mockk<MangaRepository>().also {
            coEvery { it.insertNetworkManga(any(), false) } coAnswers { firstArg<List<Manga>>() }
        },
    )
    private val payload = RecommendationPage.freeze(
        MangasPage(
            List(20) { index ->
                SManga.create().apply {
                    title = "Title $index"
                    url = "/$index"
                }
            },
            false,
        ),
        7,
    ).let { it.copy(batches = listOf(RecommendationBatch("keyword", it.items))) }

    @Test
    fun `concurrent consumers and later cache hit share complete batches`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            calls++
            gate.await()
            payload
        }
        val a = launch { repository.await(request).batches.single().items.size shouldBe 20 }
        val b = launch { repository.await(request) }
        runCurrent()
        calls shouldBe 1
        gate.complete(Unit)
        a.join()
        b.join()
        advanceTimeBy(5_001)
        repository.await(request).items.size shouldBe 20
        calls shouldBe 1
    }

    @Test
    fun `all network inputs distinguish requests but presentation preferences do not`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        var calls = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            calls++
            payload
        }
        val seeds = listOf(
            seed, seed.copy(id = 2), seed.copy(sourceId = 8), seed.copy(url = "/other"),
            seed.copy(title = "Other"), seed.copy(originalTitle = "Other"),
            seed.copy(effectiveSource = "delegate"), seed.copy(delegationEnabled = false),
            seed.copy(options = KeywordSearchOptions(false)), seed.copy(tracks = listOf(1L to 88L)),
        )
        seeds.forEach { repository.await(request.copy(seed = it)) }
        repository.await(request.copy(provider = provider.copy(orderIndex = 9, autoExpand = true)))
        calls shouldBe seeds.size
        repository.await(request.copy(provider = provider.copy(associatedSourceId = 8)))
        calls shouldBe seeds.size + 1
    }

    @Test
    fun `empty refresh replaces old data and a failed refresh is retryable`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        var result = payload
        var fail = false
        var calls = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            calls++
            if (fail) error("retry me")
            result
        }
        repository.await(request)
        result = RecommendationPage(emptyList(), false)
        repository.await(request, refresh = true).items.size shouldBe 0
        repository.await(request).items.size shouldBe 0
        fail = true
        runCatching { repository.await(request, refresh = true) }.isFailure shouldBe true
        fail = false
        result = payload
        repository.await(request).items.size shouldBe 20
        calls shouldBe 4
    }

    @Test
    fun `refresh supersedes active generation and rejects late uncancellable completion`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val oldGate = CompletableDeferred<Unit>()
        var calls = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            if (++calls == 1) {
                withContext(NonCancellable) {
                    oldGate.await()
                    payload
                }
            } else {
                RecommendationPage(emptyList(), false)
            }
        }
        val consumer = launch { repository.observe(request).collect() }
        runCurrent()
        repository.await(request, refresh = true).items.size shouldBe 0
        oldGate.complete(Unit)
        runCurrent()
        repository.await(request).items.size shouldBe 0
        calls shouldBe 2
        consumer.cancel()
    }

    @Test
    fun `consumer ownership isolates cancellation and navigation grace reuses work`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        var calls = 0
        var stopped = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            calls++
            try {
                awaitCancellation()
            } finally {
                stopped++
            }
        }
        val a = launch { repository.await(request) }
        val b = launch { repository.await(request) }
        runCurrent()
        a.cancel()
        advanceTimeBy(5_001)
        stopped shouldBe 0
        b.cancel()
        runCurrent()
        advanceTimeBy(4_000)
        val c = launch { repository.await(request) }
        runCurrent()
        advanceTimeBy(2_000)
        calls shouldBe 1
        stopped shouldBe 0
        c.cancel()
        runCurrent()
        advanceTimeBy(5_001)
        stopped shouldBe 1
        val d = launch { repository.await(request) }
        runCurrent()
        calls shouldBe 2
        d.cancel()
    }

    @Test
    fun `shared provider permits bound suspended loads to five`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        val gate = CompletableDeferred<Unit>()
        var active = 0
        var peak = 0
        var entered = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            active++
            entered++
            peak = maxOf(peak, active)
            try {
                gate.await()
                payload
            } finally {
                active--
            }
        }
        val jobs = List(8) { index -> launch { repository.await(request.copy(seed = seed.copy(id = index.toLong()))) } }
        runCurrent()
        entered shouldBe 5
        gate.complete(Unit)
        jobs.forEach { it.join() }
        peak shouldBe 5
        entered shouldBe 8
    }

    @Test
    fun `cache evicts least recently accessed seed after twenty five entries`() = runTest {
        val repository = RecommendationRepository(backgroundScope, materialize, disabledContentFilter())
        var calls = 0
        val request = RecommendationRequest(seed, provider) { _, _ ->
            calls++
            payload
        }
        repeat(25) { repository.await(request.copy(seed = seed.copy(id = it.toLong()))) }
        repository.await(request.copy(seed = seed.copy(id = 0)))
        repository.await(request.copy(seed = seed.copy(id = 25)))
        advanceTimeBy(5_001)
        repository.await(request.copy(seed = seed.copy(id = 0)))
        calls shouldBe 26
        repository.await(request.copy(seed = seed.copy(id = 1)))
        calls shouldBe 27
    }
}
