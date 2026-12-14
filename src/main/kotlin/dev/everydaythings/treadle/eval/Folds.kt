package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.Call
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.resolveDefault
import dev.everydaythings.treadle.value.valueText

/** `math.sum` and `math.fold` (SPEC §7.5): what a comprehension iterates, one element at a time, added or carried through a step. */
internal class Folds(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget

    /** [how]'s value at [call]: its first argument read as an iteration reads its source, so `5..3` has no elements (SPEC §7.2). */
    fun apply(how: MathBuiltIn.Iterating, call: Call, scope: Scope, role: Role): Value {
        val written = call.arguments[0]
        val source = evaluator.comprehensions.iterated(written, scope, role)
        if (source is Bottom) return source
        val arguments =
            listOf(source) + call.arguments.drop(1).map { evaluator.operand(it, scope, role, call.span) { bottom -> return bottom } }
        return applied(how, arguments, Applied(call.span, call, written), role)
    }

    /** [how] applied to [arguments] where [at] says, the first its source. */
    fun applied(how: MathBuiltIn.Iterating, arguments: List<Value>, at: Applied, role: Role): Value {
        val iterator = quoted("math.${how.label}")
        val source = arguments[0]
        val sourceAt = at.source?.span ?: at.span
        val built = at.source?.buildsWhatItReads == true
        if (how == MathBuiltIn.Iterating.SUM) {
            evaluator.comprehensions.awaitingSource(source, at.source, at.span, role)?.let { return it }
            return sum(evaluator.elementsOf(source, sourceAt, iterator, built = built) { return it }, at, role)
        }
        val step = arguments[2]
        if (step !is FunctionValue) return typeError(at.span, "$iterator applies a function, not ${valueText(step)}")
        evaluator.comprehensions.awaitingSource(source, at.source, at.span, role)?.let { return it }
        var carried = arguments[1]
        for ((_, element) in evaluator.elementsOf(source, sourceAt, iterator, built = built) { return it }) {
            if (!budget.step()) return budget.bottom()
            carried = resolveDefault(evaluator.appliedBy(iterator, step, listOf(carried, element.force()), Applied(at.span, at.call), role))
            if (carried is Bottom) return carried
        }
        return carried
    }

    /** The [elements] added left to right from the first, so a sum of quantities needs no zero of their unit; 0 for none. */
    private fun sum(elements: Sequence<Pair<Value, Thunk>>, at: Applied, role: Role): Value {
        // Each addition is `+`'s, said at the call (SPEC §7.4).
        val addition = Operation(BinaryOp.ADD, at.span)
        var total: Value? = null
        for ((key, element) in elements) {
            if (!budget.step()) return budget.bottom()
            val term = resolveDefault(evaluator.asRead(element.force(), at.span, "[${valueText(key)}]"))
            if (term is Bottom) return term
            // In a shape, an item no claim has given is no value yet, as an operator's operand is (SPEC §3.5).
            if (role == Role.VOCABULARY && isLeftOpen(term)) return awaiting(at.span, role, at.source to term)
            unsettled("+", term)?.let { return typeError(at.span, it) }
            total = if (total == null) term else evaluator.arithmetic.apply(addition, total, term, role, at.source to at.source)
            if (total is Bottom) return total
        }
        return total ?: NumberValue.integer(0L, at.span, role)
    }
}
