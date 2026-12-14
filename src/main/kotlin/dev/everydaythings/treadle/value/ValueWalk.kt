package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Budget

/** A depth-first walk of values, each reached once: a step for each, and a level of depth for each container below the roots (SPEC §11). */
internal class ValueWalk(
    /** What the walk spends; with none, it reads what is there and spends nothing. */
    private val budget: Budget?,
) {
    private val walked: MutableSet<Value> = identitySet()

    /** Each value walked so far. */
    val reached: Set<Value> get() = walked

    /** [visit]s [value], unless the budget is spent; [revisit] instead where it was walked already. */
    fun into(value: Value, isRoot: Boolean = false, revisit: (Value) -> Unit = {}, visit: (Value) -> Unit) {
        if (budget == null) return reach(value, revisit, visit)
        budget.nested({ }, charge = !isRoot && value.nests) { if (budget.step()) reach(value, revisit, visit) }
    }

    private inline fun reach(value: Value, revisit: (Value) -> Unit, visit: (Value) -> Unit) {
        if (walked.add(value)) visit(value) else revisit(value)
    }
}

/** Whether a value holds values — a level of a walk's depth (SPEC §11); a scalar or a constraint is a leaf. */
internal val Value.nests: Boolean
    get() = this is KeyedValue || this is ListValue || this is DisjunctionValue ||
        this is ConjunctionValue || this is Top || this is Awaiting
