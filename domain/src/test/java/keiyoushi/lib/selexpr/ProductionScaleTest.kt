// Adapted from https://github.com/S0methingSomething/extensions-source (ad6442719a)
// Copyright extensions-source contributors, Apache-2.0
package keiyoushi.lib.selexpr

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Locale

/** SY-specific file */
class ProductionScaleTest {

    private val defaultLocale = Locale.getDefault()

    @BeforeEach
    fun setTurkishLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    }

    @AfterEach
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `thousands of rules and uploads reuse one frame`() {
        val source = (0 until 2_000).joinToString("\n") { "1: value >= 0" }
        val rules = SelExpr.compile(source, variables())
        val frame = rules.newFrame()

        repeat(2_000) { upload ->
            frame.set("value", upload.toDouble())
            val score = rules.score(frame)
            assertTrue(score.isFinite())
            assertEquals(2_000.0, score, 0.0)
            assertFalse(rules.hides(frame))
        }
    }

    @Test
    fun `specialization happens once for thousands of uploads`() {
        val source = buildString {
            appendLine("let l0 = value")
            for (index in 1 until 100) {
                appendLine("let l$index = l${index - 1} + 1")
            }
            repeat(2_000) {
                appendLine("1: title == 'Series'")
            }
            appendLine("score: l99")
        }
        val rules = SelExpr.compile(source, variables())
        val specialized = rules.specialize(mapOf("title" to "Series"))
        val frame = specialized.newFrame()

        repeat(2_000) { upload ->
            frame.set("value", upload.toDouble())
            val score = specialized.score(frame)
            assertTrue(score.isFinite())
            assertEquals(2_099.0 + upload, score, 0.0)
        }
        assertFalse("title" in specialized.variables)
    }

    @Test
    fun `matcher caches remain bounded across thousands of uploads`() {
        val fieldVariables = (0 until 100).associate { "field$it" to VariableType.STRING }
        val source = (0 until 1_000).joinToString("\n") { index ->
            val field = index % 100
            val call = index / 100
            "1: includes(field$field, 'needle-$field-$call')"
        }
        val rules = SelExpr.compile(source, fieldVariables)
        val frame = rules.newFrame()

        repeat(2_000) { upload ->
            repeat(100) { field ->
                frame.set("field$field", "needle-$field-9 upload-$upload")
            }
            assertEquals(100.0, rules.score(frame), 0.0)
        }

        assertEquals(100, rules.program.matcherCount)
        assertTrue(matcherCacheSize(frame) <= rules.program.matcherCount * 64)
    }

    private fun matcherCacheSize(frame: EvaluationFrame): Int {
        val field = EvaluationFrame::class.java.getDeclaredField("matcherValues")
        field.isAccessible = true
        val caches = (field.get(frame) ?: error("matcherValues field is null")) as Array<*>
        return caches.sumOf { cache ->
            val entries = (cache ?: error("null matcher cache")) as Map<*, *>
            entries.size
        }
    }

    private fun variables(): Map<String, VariableType> = mapOf(
        "title" to VariableType.STRING,
        "value" to VariableType.NUMBER,
    )
}
