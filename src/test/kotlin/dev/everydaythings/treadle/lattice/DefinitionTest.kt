package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** A `#name` declaration (SPEC §4.4, §4.5): what a reference to it brings, and one name's declarations composed. */
class DefinitionTest {
    private val label = Binding(Thunk.of(Top(span = Span.SYNTHETIC)))
    private val note = Binding(Thunk.of(StringValue("said once")))
    private val shape = StructValue(
        fields = mapOf("serves" to Binding(Thunk.of(Top(span = Span.SYNTHETIC)), isRequired = true)),
        annotations = mapOf("note" to note),
        role = Role.VOCABULARY,
        declares = mapOf("name" to label),
    )

    @Test
    fun `a reference brings the shape with its name and what it declares, no annotations, the same value every time`() {
        val definition = Definition("recipe", "#recipe", Thunk.of(shape))
        val referenced = assertIs<StructValue>(definition.referenced())
        assertSame(referenced, definition.referenced())
        assertEquals(listOf(definition), referenced.provenance)
        assertEquals(emptySet(), referenced.annotations.keys)
        assertEquals(setOf("name"), referenced.declares.keys)
    }

    @Test
    fun `one declaration is itself, and several compose with what they say of themselves`() {
        val one = Definition("recipe", "#recipe", Thunk.of(shape))
        val meet = Meet(Budget())
        assertSame(one, meet.composed(listOf(one)))
        val own = Thunk.of(Top(annotations = mapOf("note" to note), span = Span.SYNTHETIC))
        val composed = meet.composed(listOf(one, Definition("recipe", "#recipe", Thunk.of(shape), own)))
        assertEquals("recipe" to "#recipe", composed.name to composed.path)
        assertSame(own, composed.ownAnnotations)
        assertEquals(setOf("serves"), assertIs<StructValue>(composed.thunk.force()).fields.keys)
    }
}
