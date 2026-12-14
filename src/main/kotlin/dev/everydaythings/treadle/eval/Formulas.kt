package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.lattice.placedAt
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun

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
                    ?: Thunk.buildingAt(formula.writtenAt) { evaluator.evaluate(formula.body, formula.scope, formula.role) }
                Thunk.buildingAt(formula.path) { heldToConstraints(value, formula.constraints, formula.body.span) }
            }
            return (formula.inBody?.let { Thunk.inBody(it, read) } ?: read()).also { computed = it }
        } finally {
            memory?.end(computed)
        }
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
