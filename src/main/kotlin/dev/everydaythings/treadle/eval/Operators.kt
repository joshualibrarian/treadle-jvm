package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.lattice.RangeBound
import dev.everydaythings.treadle.lattice.admitsNothing
import dev.everydaythings.treadle.lattice.rangeBound
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.number.unaryMinus
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.Ternary
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.syntax.UnaryOp
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.withRole

/** The operators but `&` and `|`: `!` and `-`, `&&` and `||`, `?:`, `..`, and arithmetic and comparison. */
internal class Operators(private val evaluator: Evaluator) {
    fun unary(unary: Unary, scope: Scope, role: Role): Value {
        val value = evaluator.operand(unary.operand, scope, role, unary.span) { return it }
        return when (unary.operator) {
            UnaryOp.NOT -> when (value) {
                is BooleanValue -> BooleanValue(!value.value, unary.span, role)
                else -> refused(unary.span, unary.operand, scope, "!", value, "a #bool")
            }
            UnaryOp.NEGATE -> when (value) {
                is NumberValue -> (-value).copy(span = unary.span, role = role)
                is QuantityValue -> value.copy(number = -value.number, span = unary.span, role = role)
                else -> refused(unary.span, unary.operand, scope, "-", value, "a number")
            }
        }
    }

    /** [operator]'s refusal of [value], which [operand] in [scope] writes and is no [wanted]: a value yet to be settled, or one of another kind. */
    private fun refused(span: Span, operand: Expr, scope: Scope, operator: String, value: Value, wanted: String): Value {
        val why = unsettled(operator, value) ?: return typeError(span, "`$operator` needs $wanted, not ${valueText(value)}")
        return unsettledRead(span, why, operand, scope)
    }

    /** Any binary operator but `&` and `|`. */
    fun binary(binary: Binary, scope: Scope, role: Role): Value = when (binary.operator) {
        BinaryOp.AND, BinaryOp.OR -> logic(binary, scope, role)
        else -> {
            val errors = evaluator.errors
            val before = errors.size
            val left = unlessWaiting(binary.left, scope, role) { return it }
            val between = errors.size
            val right = unlessWaiting(binary.right, scope, role) { return it }
            if (left == null || right == null) throw WaitsForRun()
            val met = evaluator.arithmetic.apply(
                Operation(binary.operator, binary.span),
                left,
                right,
                role,
                binary.left to binary.right,
                scope,
            )
            // A container literal the operator refuses by its kind is not read: what writing it said is not said (SPEC §7.4).
            if (met is Bottom && met.error.code == ErrorCode.TYPE_MISMATCH) {
                if (binary.right.isContainerLiteral) errors.truncate(between)
                if (binary.left.isContainerLiteral && errors.size == between) errors.truncate(before)
            }
            met
        }
    }

    private val Expr.isContainerLiteral: Boolean get() = ungrouped.let { it is ContainerLiteral || it is ListLiteral }

    /** [operand]'s value, null where it waits for a run; [refuse] takes a ⊥. A container is refused by its kind (SPEC §7.4). */
    private inline fun unlessWaiting(operand: Expr, scope: Scope, role: Role, refuse: (Value) -> Nothing): Value? {
        val value = try {
            evaluator.evaluate(operand, scope, role)
        } catch (_: WaitsForRun) {
            return null
        }
        if (value is Bottom) refuse(value)
        // An operand that reads as ⊥, a disjunction with no one default among them, is the operation's, read no further (SPEC §12.2).
        (value as? DisjunctionValue)?.let(evaluator::readAsBottom)?.let(refuse)
        return value
    }

    /** `low..high`, `low..` or `..high` (SPEC §5.3); one that admits nothing is ⊥, unless [iterated], where `5..3` is empty (SPEC §7.2). */
    fun range(range: Range, scope: Scope, role: Role, iterated: Boolean = false): Value {
        val written = listOfNotNull(range.low, range.high)
        val bounds = try {
            written.map { bound ->
                evaluator.defaulted(evaluator.evaluate(bound, scope, role), range.span).also { if (it is Bottom) return it }
            }
        } catch (wait: WaitsForRun) {
            throw WaitsForRun(wait.formula, wait.readAt, refusingAtLoad(range, scope).takeIf { role == Role.CLAIM })
        }
        if (role == Role.VOCABULARY && bounds.any(::isLeftOpen)) return awaiting(range.span, role, *written.zip(bounds).toTypedArray())
        val low = if (range.low != null) bounds.first() else null
        val high = if (range.high != null) bounds.last() else null
        val kinds = bounds.map { it.rangeBound }.toSet()
        when {
            null in kinds || RangeBound.INSTANT in kinds && kinds.size > 1 -> return typeError(
                range.span,
                if (low != null && high != null) {
                    "a range runs between two numbers, two quantities or two instants, not ${valueText(low)} and ${valueText(high)}"
                } else {
                    "a range runs between numbers, quantities or instants, not ${valueText(bounds.single())}"
                },
            )
            kinds == setOf(RangeBound.NUMBER, RangeBound.QUANTITY) ->
                return evaluator.quantities.quantityWithNumber(Operation(BinaryOp.RANGE, range.span), low!!, high!!)
            low is QuantityValue && high is QuantityValue && low.dimension != high.dimension ->
                return evaluator.quantities.mismatch(Operation(BinaryOp.RANGE, range.span), low, high)
        }
        // A range is a constraint wherever it is written, and its bounds take no role from where it is built.
        val value = RangeValue(low?.withRole(Role.CLAIM), high?.withRole(Role.CLAIM), range.span, Role.VOCABULARY)
        if (iterated) return value
        return when (val empty = value.admitsNothing(evaluator.budget)) {
            is Outcome.Refused -> empty.bottomAt(range.span)
            is Outcome.Ok -> if (!empty.value) {
                value
            } else {
                Bottom.of(
                    ErrorCode.OUT_OF_RANGE,
                    range.span,
                    "${valueText(value)} admits nothing — write the low bound first",
                )
            }
        }
    }

    /** What the load knows of [range], a bound of which waits for a run: its written bound, else the kind the contract gives the bound that
     * waits, which refuses at load a value of another kind; with neither, a container (SPEC §7.4, §10.4). */
    private fun refusingAtLoad(range: Range, scope: Scope): (Value) -> Bottom? {
        fun known(bound: Expr?): Value? = try {
            bound?.let { evaluator.defaulted(evaluator.evaluate(it, scope, Role.CLAIM), range.span) }?.withRole(Role.CLAIM)
        } catch (_: WaitsForRun) {
            null
        }
        val low = known(range.low)
        val high = known(range.high)
        val kind = if (low != null ||
            high != null
        ) {
            null
        } else {
            listOfNotNull(range.low, range.high).firstNotNullOfOrNull { kindOf(it, scope) }
        }
        val known =
            kind?.let { RangeValue(it, null, range.span) } ?: RangeValue(low, high, range.span).takeIf { low != null || high != null }
        return { value ->
            val refused = known?.let { evaluator.meet.meet(it, value) as? Bottom }
                ?: typeError(range.span, "${valueText(value)} is in no range").takeIf { value is KeyedValue || value is ListValue }
            refused?.takeUnless { kind != null && it.error.code == ErrorCode.OUT_OF_RANGE }
        }
    }

    /** A bound of the kind the contract holds [bound] to, which tells a value of another kind from it: a number, or an instant. */
    private fun kindOf(bound: Expr, scope: Scope): Value? = when ((evaluator.contractShapeOf(bound, scope) as? TypeValue)?.type) {
        PrimitiveType.INT, PrimitiveType.RATIONAL, PrimitiveType.FLOAT -> NumberValue.exactly(Ratio.ZERO)
        PrimitiveType.INSTANT -> InstantValue(0)
        else -> null
    }

    private fun logic(binary: Binary, scope: Scope, role: Role): Value {
        val left = evaluator.operand(binary.left, scope, role, binary.span) { return it }
        if (left !is BooleanValue) return refused(binary.left.span, binary.left, scope, binary.operator.text, left, "a #bool")
        // Short-circuit, so a right side left unread cannot make the expression a formula.
        if (binary.operator == BinaryOp.AND && !left.value) return BooleanValue(false, binary.span, role)
        if (binary.operator == BinaryOp.OR && left.value) return BooleanValue(true, binary.span, role)
        val right = evaluator.operand(binary.right, scope, role, binary.span) { return it }
        if (right !is BooleanValue) return refused(binary.right.span, binary.right, scope, binary.operator.text, right, "a #bool")
        return BooleanValue(right.value, binary.span, role)
    }

    fun ternary(ternary: Ternary, scope: Scope, role: Role): Value {
        val condition = evaluator.operand(ternary.condition, scope, role, ternary.span) { return it }
        // A condition that reads an oracle waits for the run, whatever reads it (SPEC §7.4, §10.4).
        if (condition is FormulaValue) throw WaitsForRun()
        if (condition !is BooleanValue) return typeError(ternary.condition.span, notABool(condition))
        return evaluator.evaluate(if (condition.value) ternary.then else ternary.otherwise, scope, role)
    }
}
