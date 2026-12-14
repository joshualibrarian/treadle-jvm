package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.describeDefinitions
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.load
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.string
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The load as a host sees it (SPEC §3.6): the value model. */
class LoadTest {
    @Test
    fun `fields bind, and each scalar keeps its kind`() {
        val evaluation = loadOne("id: \"pancakes\"\ncount: 12\nratio: 0.5\nkeeps: true\nnothing: null").assertClean()
        assertEquals("pancakes", evaluation.string("id"))
        assertTrue(assertIs<NumberValue>(evaluation.field("count")).isInteger)
        assertTrue(assertIs<NumberValue>(evaluation.field("ratio")).isFloat)
        assertIs<BooleanValue>(evaluation.field("keeps"))
        assertIs<NullValue>(evaluation.field("nothing"))
    }

    @Test
    fun `a document is not changed by loading it, the same parse loads twice, the same way`() {
        val es = Fragment("locale/es", "#recipe: { @name: \"Receta\" }")
        repeat(2) {
            val evaluation = load(listOf(es)).assertClean()
            assertEquals(mapOf("name" to mapOf("es" to "Receta")), describeDefinitions(evaluation).getValue("#recipe").annotations)
        }
    }

    @Test
    fun `what a computed key read in one load is that load's, so the same parse loaded twice says the same`() {
        val fragment = Fragment("main", "x: { (\"a\" + x.b): 1 }")
        val said = listOf("main:1:13: `b` could come from an entry still being decided, and deciding that entry reads `b`")
        repeat(2) {
            assertEquals(said, load(listOf(fragment), LoadOptions(standardLibrary = false)).verify().map { "${it.span}: ${it.message}" })
        }
    }
}
