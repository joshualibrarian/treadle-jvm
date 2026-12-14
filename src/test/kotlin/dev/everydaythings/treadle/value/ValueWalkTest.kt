package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Budget
import kotlin.test.Test
import kotlin.test.assertEquals

/** The one walk the sweeps and a run's report share: what it reaches, and what it spends (SPEC §11). */
class ValueWalkTest {
    private fun struct(vararg fields: Pair<String, Value>): StructValue =
        StructValue(fields.associate { (name, value) -> name to Binding(Thunk.of(value)) })

    private fun number(value: Long): Value = NumberValue.integer(value)

    /** Every value [walk] visits from [root], in order, and every one it meets again. */
    private fun reached(walk: ValueWalk, root: Value): Pair<List<Value>, List<Value>> {
        val visited = mutableListOf<Value>()
        val revisited = mutableListOf<Value>()
        fun into(value: Value, isRoot: Boolean = false) {
            walk.into(value, isRoot, revisit = { revisited += it }) { reached ->
                visited += reached
                (reached as? KeyedValue)?.fields?.values?.forEach { into(it.value) }
            }
        }
        into(root, isRoot = true)
        return visited to revisited
    }

    @Test
    fun `a value two fields share is walked once, and met again the second time`() {
        val shared = struct("n" to number(1))
        val root = struct("a" to shared, "b" to shared)
        val (visited, revisited) = reached(ValueWalk(budget = null), root)
        assertEquals(3, visited.size)
        assertEquals(listOf<Value>(shared), revisited)
    }

    @Test
    fun `a step is spent on each value reached, and a level only on one below the roots that holds values`() {
        val shared = struct("n" to number(1))
        val budget = Budget()
        reached(ValueWalk(budget), struct("a" to shared, "b" to shared, "c" to number(2)))
        // The root, a, its n, b met again, and c.
        assertEquals(5, budget.stepsTaken)
        val nested = Budget()
        reached(ValueWalk(nested), struct("a" to struct("b" to struct("c" to number(1)))))
        // a and b hold values; c, a number, is no level.
        assertEquals(2, nested.deepest)
    }
}
