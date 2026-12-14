package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Generator
import dev.everydaythings.treadle.value.KeyPredicate
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PendingGenerator
import dev.everydaythings.treadle.value.Placed
import dev.everydaythings.treadle.value.Produced
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SettlingFields
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.writtenOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/** A container's fields settle on first read (SPEC §3.5): a meet reads what was written, and never settles it. */
class SettlingTest {
    private fun field(value: Long) = Binding(Thunk.of(NumberValue.integer(value)))

    /** Entries that give `g` after `a`, and a key rule, counting how often they run. */
    private class GivesAfterA : Generator {
        var runs = 0

        override fun produce(container: SettlingFields): Produced {
            runs++
            return Produced(
                placed = listOf(Placed(after = "a", fields = mapOf("g" to Binding(Thunk.of(NumberValue.integer(3)))))),
                rules = listOf(KeyRule(KeyPredicate.AnyKey, null)),
            )
        }
    }

    private fun Meet.unsettled(written: Map<String, Binding>, pending: List<PendingGenerator>) =
        UnsettledFields(written, pending, gather.literal(written, Role.CLAIM), Role.CLAIM)

    @Test
    fun `fields with nothing to settle are the written ones themselves`() {
        val written = linkedMapOf("a" to field(1))
        val meet = Meet(Budget())
        assertSame(written, meet.settler.fieldsOf(meet.unsettled(written, emptyList())))
    }

    @Test
    fun `a meet reads the written fields without running a generator, which runs once on first read`() {
        val generator = GivesAfterA()
        val meet = Meet(Budget())
        val written = meet.unsettled(linkedMapOf("a" to field(1), "b" to field(2)), listOf(PendingGenerator(generator, listOf("a", "b"))))
        val fields = meet.settler.fieldsOf(written)
        val settling = assertNotNull(settlingOf(fields))
        assertEquals(listOf("a", "b"), writtenOf(fields).keys.toList())
        assertEquals(emptyList(), settling.producedRules)
        assertEquals(0, generator.runs)
        assertEquals(listOf("a", "g", "b"), fields.keys.toList())
        assertEquals(listOf("a", "g", "b"), fields.keys.toList(), "read again, the generator runs no more")
        assertEquals(1, generator.runs)
        assertEquals(1, settling.producedRules.size)
    }

    @Test
    fun `printing a container runs no generator, so building a message changes nothing`() {
        val generator = GivesAfterA()
        val meet = Meet(Budget())
        val written = meet.unsettled(linkedMapOf("a" to field(1)), listOf(PendingGenerator(generator, listOf("a"))))
        val fields = meet.settler.fieldsOf(written)
        val struct = StructValue(fields, role = Role.CLAIM)
        assertEquals("{a}", struct.toString())
        assertEquals(0, generator.runs)
        assertEquals(listOf("a", "g"), fields.keys.toList())
        assertEquals("{a, g}", struct.toString())
    }
}
