package exh.recs

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.pref.DelegateSourcePreferences
import exh.source.DelegatedHttpSource
import exh.source.EnhancedHttpSource
import exh.source.KeywordSearchOptions
import exh.source.RecommendationRequestTimeoutException
import exh.source.fetchRelatedMangaBatches
import exh.source.resolveRecommendationSource
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.source.model.StubSource

/**
 * SY-specific file
 */
class RelatedMangaFetchTest {
    private val seed = object : SManga by (
        SManga.create().apply {
            title = "Alpha Beta"
            url = "/seed"
        }
        ) {
        override val originalTitle = "Gamma Delta"
    }
    private val result = SManga.create().apply {
        title = "Result"
        url = "/result"
    }

    private class FakeSource(
        override val supportsRelatedMangas: Boolean = false,
        private val parse: suspend () -> List<SManga> = { emptyList() },
        private val search: suspend (String) -> List<SManga> = { emptyList() },
    ) : Source by StubSource(1, "en", "Fake") {
        override suspend fun fetchRelatedMangaList(manga: SManga) = parse()
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) =
            MangasPage(search(query), false)
    }

    @Test
    fun `keyword options independently select their queries`() = runTest {
        val cases = listOf(
            KeywordSearchOptions(true, false, false) to listOf("Alpha Beta"),
            KeywordSearchOptions(false, true, false) to listOf("Gamma Delta"),
            KeywordSearchOptions(false, false, true) to listOf("alpha", "beta", "gamma", "delta"),
            KeywordSearchOptions(false, false, false) to emptyList(),
        )
        cases.forEach { (options, expected) ->
            val queries = mutableListOf<String>()
            FakeSource(search = {
                queries += it
                emptyList()
            })
                .fetchRelatedMangaBatches(seed, options) {}
            queries shouldBe expected
        }
    }

    @Test
    fun `duplicate titles and repeated words produce one query`() = runTest {
        val queries = mutableListOf<String>()
        val duplicateSeed = object : SManga by (SManga.create().apply { title = "Alpha Alpha" }) {
            override val originalTitle = "alpha alpha"
        }
        FakeSource(search = {
            queries += it
            emptyList()
        }).fetchRelatedMangaBatches(duplicateSeed) {}
        queries shouldBe listOf("Alpha Alpha", "alpha")
    }

    @Test
    fun `blocked parse does not gate search and its timeout is local`() = runTest {
        val batches = mutableListOf<String>()
        val failures = mutableListOf<Throwable>()
        val job = launch {
            FakeSource(true, parse = { awaitCancellation() }, search = { listOf(result) })
                .fetchRelatedMangaBatches(seed, onFailure = { failures += it }) { batches += it.first }
        }
        runCurrent()
        batches.size shouldBe 6
        advanceTimeBy(30_001)
        job.join()
        failures.single()::class shouldBe RecommendationRequestTimeoutException::class
    }

    @Test
    fun `parse and search failures retain successful sibling batches`() = runTest {
        val batches = mutableListOf<String>()
        val failures = mutableListOf<Throwable>()
        FakeSource(
            true,
            parse = { error("parse") },
            search = { if (it == "alpha") error("search") else listOf(result) },
        ).fetchRelatedMangaBatches(seed, onFailure = { failures += it }) { batches += it.first }
        failures.size shouldBe 2
        batches.size shouldBe 5
    }

    @Test
    fun `parent cancellation stops requests without callbacks or failure reporting`() = runTest {
        var callbacks = 0
        var failures = 0
        var stopped = 0
        val source = FakeSource(true, parse = {
            try {
                awaitCancellation()
            } finally {
                stopped++
            }
        }, search = {
            try {
                awaitCancellation()
            } finally {
                stopped++
            }
        })
        val job = launch {
            source.fetchRelatedMangaBatches(seed, onFailure = { failures++ }) { callbacks++ }
        }
        runCurrent()
        job.cancel()
        job.join()
        stopped shouldBe 3
        callbacks shouldBe 0
        failures shouldBe 0
    }

    @Test
    fun `one shared semaphore limits suspended requests across consumers`() = runTest {
        val permit = Semaphore(2)
        val gate = CompletableDeferred<Unit>()
        var active = 0
        var peak = 0
        var entered = 0
        val source = FakeSource(search = {
            active++
            entered++
            peak = maxOf(peak, active)
            try {
                gate.await()
                emptyList()
            } finally {
                active--
            }
        })
        val jobs = List(3) {
            launch {
                source.fetchRelatedMangaBatches(seed, searchSemaphore = permit) {}
            }
        }
        runCurrent()
        entered shouldBe 2
        active shouldBe 2
        gate.complete(Unit)
        jobs.forEach { it.join() }
        entered shouldBe 18
        peak shouldBe 2
    }

    @Test
    fun `search deadline preserves a successful parse`() = runTest {
        val batches = mutableListOf<String>()
        val failures = mutableListOf<Throwable>()
        val job = launch {
            FakeSource(true, parse = { listOf(result) }, search = { awaitCancellation() })
                .fetchRelatedMangaBatches(
                    seed,
                    KeywordSearchOptions(true, false, false),
                    onFailure = { failures += it },
                ) { batches += it.first }
        }
        runCurrent()
        batches shouldBe listOf("")
        advanceTimeBy(30_001)
        job.join()
        failures.size shouldBe 1
    }

    @Test
    fun `recursive wrappers select the effective preference source and its flags`() = runTest {
        val preferences = DelegateSourcePreferences(InMemoryPreferenceStore())
        val original = mockk<HttpSource>()
        val enhanced = mockk<HttpSource>()
        every { original.disableRelatedMangas } returns true
        every { enhanced.disableRelatedMangas } returns true
        val wrapper = EnhancedHttpSource(original, enhanced, preferences)
        val outer = mockk<DelegatedHttpSource>()
        every { outer.delegate } returns wrapper
        outer.resolveRecommendationSource() shouldBe enhanced
        outer.fetchRelatedMangaBatches(seed) { error("disabled source published results") }
        preferences.delegateSources.set(false)
        outer.resolveRecommendationSource() shouldBe original
        outer.fetchRelatedMangaBatches(seed) { error("disabled source published results") }
    }
}
