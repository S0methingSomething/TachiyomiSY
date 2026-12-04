// Adapted from https://github.com/S0methingSomething/extensions-source (ad6442719a)
// Copyright extensions-source contributors, Apache-2.0
package keiyoushi.lib.selexpr

import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** SY-specific file */
class CompiledRulesCacheTest {

    private val variables = setOf("group", "partial")

    @Test
    fun `identical raw rules reuse the compiled instance`() {
        val cache = CompiledRulesCache(variables)
        val first = cache.getOrCompile("10: group == 'Asura'")
        val second = cache.getOrCompile("10: group == 'Asura'")

        assertSame(first, second)
    }

    @Test
    fun `cache is bounded and evicts the least recently used entry`() {
        val cache = CompiledRulesCache(variables, maxSize = 2)
        val first = cache.getOrCompile("1: group == 'One'")
        val second = cache.getOrCompile("2: group == 'Two'")
        cache.getOrCompile("1: group == 'One'")
        cache.getOrCompile("3: group == 'Three'")

        assertSame(first, cache.getOrCompile("1: group == 'One'"))
        assertNotSame(second, cache.getOrCompile("2: group == 'Two'"))
    }

    @Test
    fun `cache returns one compiled instance to concurrent callers`() {
        val cache = CompiledRulesCache(variables)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val results = executor.invokeAll(
                List(32) {
                    Callable { cache.getOrCompile("5: group == 'Asura'") }
                },
            ).map { it.get(5, TimeUnit.SECONDS) }

            assertSame(results.first(), results.distinct().single())
        } finally {
            executor.shutdownNow()
        }
    }
}
