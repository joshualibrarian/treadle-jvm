package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.lattice.placedAt
import dev.everydaythings.treadle.lattice.withFields
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.identitySet
import java.util.IdentityHashMap

/** Formulas: inferred where a field reads an oracle answered only at a run, and evaluated at each run (SPEC §10.4). */
internal class Formulas(private val evaluator: Evaluator) {
    /** [formula]'s value at a run, its body read in its scope or the field it waits on answered, held to what the load met it with;
     * computed once while the run keeps it. */
    fun evaluateAtRun(formula: FormulaValue): Value {
        val memory = evaluator.moment.memory
        memory?.begin(formula)?.let { return it }
        var computed: Value? = null
        try {
            // Read in the role it is written in, what its text alone finds the field's that writes it, whatever reads it (SPEC §10.3, §12.2).
            val read = {
                val value = formula.answeredAtRun?.invoke()
                    ?: formula.choice?.let { decidedAtRun(it, formula.path.orEmpty()) }
                    ?: Thunk.buildingAt(formula.writtenAt) { evaluator.evaluate(formula.body, formula.scope, formula.role) }
                Thunk.buildingAt(formula.path) { heldToConstraints(value, formula.constraints, formula.body.span) }
            }
            return (formula.inBody?.let { Thunk.inBody(it, read) } ?: read()).also { computed = it }
        } finally {
            memory?.end(computed)
        }
    }

    /** [choice] decided at this run, each formula it holds its value here (SPEC §3.4, §10.4). */
    private fun decidedAtRun(choice: Value, path: String): Value {
        val moment = evaluator.moment
        return readAtRun(Sweep(Errors(), moment.budget, moment.meet, formulas = this).settle(choice, path), IdentityHashMap())
    }

    /** [value] with each formula it holds as its data its value at this run, the containers that hold one copied. */
    private fun readAtRun(value: Value, read: MutableMap<Value, Value>): Value {
        read[value]?.let { return it }
        read[value] = value
        val out = when (value) {
            is FormulaValue -> readAtRun(evaluateAtRun(value), read)
            is KeyedValue -> {
                var fields: MutableMap<String, Binding>? = null
                for ((key, field) in value.fields) {
                    if (!field.thunk.isForced) continue
                    val held = field.thunk.force()
                    val atRun = readAtRun(held, read)
                    if (atRun === held) continue
                    val holding = fields ?: LinkedHashMap(value.fields).also { fields = it }
                    holding[key] = field.copy(thunk = Thunk.of(atRun), readInContainer = null)
                }
                fields?.let(value::withFields) ?: value
            }
            is ListValue -> {
                val items = value.itemThunks.map { item -> if (item.isForced) readAtRun(item.force(), read) else null }
                if (items.withIndex().none { (index, item) -> item != null && item !== value.itemThunks[index].force() }) {
                    value
                } else {
                    value.copy(itemThunks = items.mapIndexed { index, item -> item?.let(Thunk::of) ?: value.itemThunks[index] })
                }
            }
            else -> value
        }
        read[value] = out
        return out
    }

    /** At load a formula read makes its reader a formula; at a run it evaluates, a cycle ⊥ for the rest of the run. */
    fun read(formula: FormulaValue, span: Span, read: FormulaRead): Value {
        val moment = evaluator.moment
        if (moment.answers == null) throw WaitsForRun(formula, span.takeIf { read is FormulaRead.Via })
        moment.cycles[formula]?.let { return it }
        if (!moment.runningFormulas.add(formula)) {
            return Bottom.of(ErrorCode.REFERENCE_CYCLE, span, "${read.text} depends on itself at this run")
        }
        return try {
            evaluateAtRun(formula).also {
                if (it is Bottom && it.error.code == ErrorCode.REFERENCE_CYCLE) moment.cycles[formula] = it
            }
        } finally {
            moment.runningFormulas.remove(formula)
        }
    }

    /** A run's answer met as the load met its formula, a range formula valued at the run, a refusal said at the formula (SPEC §10.4). */
    private fun heldToConstraints(value: Value, constraints: List<Value>, span: Span): Value = constraints.fold(value) { held, constraint ->
        val atRun = if (constraint is FormulaValue) read(constraint, constraint.span, FormulaRead.Constraint) else constraint
        if (atRun is ConstraintValue ||
            atRun.role == Role.VOCABULARY
        ) {
            return@fold evaluator.meet.meet(held, atRun).placedAt(span)
        }
        // What another operand of the field writes meets the answer, which comes to it at the run: what they disagree on is said in the later (SPEC §10.4, §12.2).
        val met = evaluator.meet.meet(atRun, held)
        if (met is Bottom && !met.error.code.isBudget &&
            writtenAfter(atRun.span, held.span.takeIf { it.isWritten } ?: span)
        ) {
            met.saying(met.error.copy(span = atRun.span))
        } else {
            met.placedAt(span)
        }
    }
}

/** Whether [span] is written after [other], in load order. */
private fun writtenAfter(span: Span, other: Span): Boolean {
    val fragment = span.fragmentIndex ?: return false
    val otherFragment = other.fragmentIndex ?: return true
    return fragment > otherFragment || fragment == otherFragment && span.start > other.start
}

/** What reads a formula, as a cycle a run closes names it (SPEC §10.4). */
internal sealed interface FormulaRead {
    val text: String

    /** A name or a selection as written: `pancakes`, `.serves`, `[0]`. */
    class Via(written: String) : FormulaRead {
        override val text: String = "this read of ${quoted(written)}"
    }

    data object Default : FormulaRead {
        override val text: String = "this default"
    }

    data object Constraint : FormulaRead {
        override val text: String = "this constraint"
    }
}

/** The first formula [value] holds as its data, in field order, for which [test] holds; each value read once. */
internal fun formulaIn(value: Value, test: (FormulaValue) -> Boolean = { true }): FormulaValue? {
    val seen = identitySet<Value>()
    val toRead = ArrayDeque(listOf(value))
    while (toRead.isNotEmpty()) {
        val next = toRead.removeFirst()
        if (!seen.add(next)) continue
        when (next) {
            is FormulaValue -> if (test(next)) return next
            is KeyedValue -> for (field in next.fields.values) if (field.thunk.isForced) toRead += field.thunk.force()
            is ListValue -> for (item in next.itemThunks + listOfNotNull(next.tailThunk)) if (item.isForced) toRead += item.force()
            is DisjunctionValue -> for (arm in next.arms) if (arm.thunk.isForced) toRead += arm.thunk.force()
            else -> Unit
        }
    }
    return null
}
