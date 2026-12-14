package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How two sequences' orders meet (SPEC §3.7): one order must hold both sides' entries, and every other agree. */
class SequenceOrderTest {
    private fun keys(written: String): List<String> = written.split(" ").filter { it.isNotEmpty() }

    private fun verdict(left: String, right: String, vararg declared: String): SequenceVerdict =
        sequenceVerdict(Budget(Budgets.DEFAULT), keys(left), keys(right), declared.map(::keys))

    private fun ordered(left: String, right: String, vararg declared: String): SequenceVerdict.Ordered =
        assertIs<SequenceVerdict.Ordered>(verdict(left, right, *declared))

    @Test
    fun `the side holding the other's entries gives the order, and is the base`() {
        val leftHolds = ordered("a b c", "a c")
        assertEquals(keys("a b c"), leftHolds.order)
        assertEquals(Side.LEFT, leftHolds.base)
        assertEquals(Side.RIGHT, ordered("a c", "a b c").base)
    }

    @Test
    fun `two sides ordering their shared keys differently disagree`() {
        val disagree = assertIs<SequenceVerdict.Conflict.Disagree>(verdict("a b", "b a"))
        assertEquals(keys("b a"), disagree.disagreeing)
        assertEquals(Side.RIGHT, disagree.by)
    }

    @Test
    fun `two sides each adding a key nothing orders cannot be interleaved`() {
        val bothExtend = assertIs<SequenceVerdict.Conflict.BothExtend>(verdict("a x", "a y"))
        assertEquals("x" to "y", bothExtend.left to bothExtend.right)
        assertTrue(bothExtend.unsettled)
    }

    @Test
    fun `an order a shape declares interleaves what each side adds`() {
        val interleaved = ordered("a x", "a y", "a x y")
        assertEquals(keys("a x y"), interleaved.order)
        assertNull(interleaved.base)
    }

    @Test
    fun `a declared order the sides contradict is a disagreement`() {
        assertIs<SequenceVerdict.Conflict.Disagree>(verdict("a b", "a b", "b a"))
    }

    @Test
    fun `a slot goes after its nearest declared predecessor, an undeclared key last`() {
        assertEquals(keys("a s b z"), arranged(keys("a z s b"), keys("a b"), listOf(keys("a s b"))))
        assertEquals(keys("s a b"), arranged(keys("a b s"), keys("a b"), listOf(keys("s a b"))))
    }

    @Test
    fun `a shape's entry no value fills is a slot, not an entry`() {
        val unfilled = Binding(Thunk.of(Top(span = Span.SYNTHETIC)))
        val filled = Binding(Thunk.of(NumberValue.integer(1)))
        assertTrue(isUnfilledSlot(unfilled, inShape = true))
        assertFalse(isUnfilledSlot(filled, inShape = true))
        assertFalse(isUnfilledSlot(unfilled, inShape = false))
    }
}
