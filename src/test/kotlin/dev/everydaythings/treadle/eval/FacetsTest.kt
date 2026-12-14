package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.int
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.string
import dev.everydaythings.treadle.value.Axis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Facets as a host reads them (SPEC §6.3, §6.4): the axes declared, one the host declares, and a fragment name the host gives. */
class FacetsTest {
    @Test
    fun `a facet the host declares is selected by a fragment's directory, as a document's own is`() {
        val environments = loadOne("~environment: [\"dev\", \"staging\", \"prod\"]").assertClean().declarations
        val evaluation = loadOf(
            "base" to "db: { port: 5432 }",
            "environment/dev" to "db: { host: \"localhost\", pool: 2 }",
            "environment/prod" to "db: { host: \"db.internal\", pool: 40 }",
            options = LoadOptions(declarations = environments),
        ).assertClean()
        assertEquals("localhost", evaluation.string("db.host.dev"))
        assertEquals(40L, evaluation.int("db.pool.prod"))
        assertEquals(5432L, evaluation.int("db.port"), "the base fragment's value is every environment's")
    }

    @Test
    fun `an axis is declared by its value, a struct of units a measure and a list of keys a facet`() {
        val evaluation = loadOne("~theme: [\"light\", \"dark\"]", standardLibrary = true).assertClean()
        assertIs<Axis.Measure>(evaluation.declarations["duration"])
        assertIs<Axis.Facet>(evaluation.declarations["theme"])
    }

    @Test
    fun `a fragment's name selects as the host gives it, its facet all of it before the last slash`() {
        val suffixed = loadOf("locale/es.treadle" to "x: 1", standardLibrary = true)
        assertEquals(
            listOf("unknown-axis: locale/es.treadle:1:1: `~locale` has no key \"es.treadle\""),
            suffixed.verify().map { it.format() },
        )
        val nested = loadOf("extra/locale/es" to "x: 1", standardLibrary = true).assertClean()
        assertEquals(mapOf("x" to 1L), nested.toHost())
    }
}
