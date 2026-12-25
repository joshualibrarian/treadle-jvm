package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.annotationsOf
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.loadMany
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Editing (SPEC §9): what describes the value an edit leaves, as a host reads it. */
class EditTest {
    /** Where `g` is written: at the root, or in a container, its path as a message writes it. */
    private class Place(val wrap: (String) -> String, val holder: (Evaluation) -> Value, val path: String)

    @Test
    fun `an annotation outlives an edit of its field's value, and an edit that gives a container replaces it`() {
        val places = listOf(Place({ it }, { it.root }, "g"), Place({ "s: { $it }" }, { it.field("s") }, "s.g"))
        for (place in places) {
            fun fragments(vararg sources: String): Evaluation =
                loadOf(*sources.mapIndexed { index, source -> "f$index" to place.wrap(source) }.toTypedArray(), standardLibrary = true)
            fun name(evaluation: Evaluation): Any? = (annotationsOf(place.holder(evaluation), "g")?.toHost() as? Map<*, *>)?.get("name")
            assertEquals("x", name(fragments("g: 1 & { @name: \"x\" }", "g = 2").assertClean()), place.path)
            val conflict = fragments("g: 1 & { @name: \"x\" }", "g = 2 & { @name: \"y\" }").messages()
            assertTrue(conflict.single().startsWith("${place.path}.@name: \"y\" and \"x\" are different values"), "$conflict")
            for (edit in listOf("g = #label & { @name: \"y\" }", "g = #label & { @name = \"y\" }")) {
                assertEquals("y", name(fragments("g: { @name: \"x\" }", edit).assertClean()), edit)
            }
            assertEquals("y", name(fragments("g: { k: 1 } & { @name: \"x\" }", "g = { k: 2 } & { @name: \"y\" }").assertClean()))
        }
    }

    @Test
    fun `the hint to write = is offered between a chain's literals, never for a value a name, call, ternary, arm or sibling entry gives`() {
        fun message(vararg sources: String): String = loadMany(*sources).messages().single()
        assertTrue(message("x: { a: 1 } & { a: 2 }").endsWith(EDIT_HINT))
        assertTrue(message("x: { a: 1 }", "x: { a: 2 }").endsWith(EDIT_HINT))
        assertTrue(message("x: 1", "x: 2").endsWith(EDIT_HINT))
        for (sources in listOf(
            listOf("f: { a: 2 }\nx: { a: 1 } & f"),
            listOf("f(k): { a: k }\nx: { a: 1 } & f(2)"),
            listOf("x: { a: 1 } & (true ? { a: 2 } : {})"),
            listOf("e: { a = 2 }\nx: { a: 1 } & e"),
            listOf("e: 2\nx: 1", "x: e"),
            listOf("x: 1\nx: 2"),
            listOf("x: { a: 1 }\nx: { a: 2 }"),
        )) {
            assertFalse("write `=`" in message(*sources.toTypedArray()), sources.joinToString(" / "))
        }
    }

    @Test
    fun `a conflict at an = entry that a name, a call or a ternary hands over says only the field's own chain writes an edit`() {
        fun message(source: String): String = loadMany(source).messages().single()
        for (source in listOf(
            "#light: { after: 2 }\natNightfall(): { after = 4 }\nx: #light & atNightfall()",
            "e: { a = 2 }\nx: { a: 1 } & e",
            "f(k): { a = k }\nx: { a: 1 } & f(2)",
            "x: { a: 1 } & (true ? { a = 2 } : {})",
        )) {
            assertTrue(message(source).endsWith(ONLY_WRITTEN_EDITS), source)
        }
        for (source in listOf("#mug: { colour: \"white\" }\nx: { colour = \"blue\" } & #mug", "f: { a: 2 }\nx: { a: 1 } & f")) {
            assertFalse("own chain" in message(source), source)
        }
    }

    private companion object {
        const val EDIT_HINT = " — to replace the other value, write `=` instead of `:`"
        const val ONLY_WRITTEN_EDITS = " — only an `=` the field's own chain writes is an edit"
    }
}
