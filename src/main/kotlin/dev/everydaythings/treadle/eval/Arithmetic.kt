package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.lattice.sameData
import dev.everydaythings.treadle.number.compareQuantities
import dev.everydaythings.treadle.number.compareTo
import dev.everydaythings.treadle.number.convert
import dev.everydaythings.treadle.number.divide
import dev.everydaythings.treadle.number.minus
import dev.everydaythings.treadle.number.numbersEqual
import dev.everydaythings.treadle.number.plus
import dev.everydaythings.treadle.number.power
import dev.everydaythings.treadle.number.remainder
import dev.everydaythings.treadle.number.times
import dev.everydaythings.treadle.number.whole
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.INSTANT_RANGE_TEXT
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitPart
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.withRole
import java.math.BigInteger
import java.util.EnumSet
import kotlin.math.abs

/** A binary operator applied where [span] writes it: an operator expression's, or one a fold applies at its call. */
internal class Operation(val operator: BinaryOp, val span: Span)

/** Arithmetic and comparison: `%` is the truncated remainder, defined on floats (SPEC §5.3); `/` stays exact. */
internal class Arithmetic(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget

    private val quantities get() = evaluator.quantities

    /** [operation] of [leftOperand] and [rightOperand], which [operands] write, read in [scope]. */
    fun apply(
        operation: Operation,
        leftOperand: Value,
        rightOperand: Value,
        role: Role,
        operands: Pair<Expr?, Expr?>,
        scope: Scope? = null,
    ): Value {
        val left = evaluator.defaulted(leftOperand, operation.span)
        if (left is Bottom) return left
        val right = evaluator.defaulted(rightOperand, operation.span)
        if (right is Bottom) return right
        // A shape's field reading what the shape leaves open waits, re-read in each container it meets (SPEC §3.5).
        if (role == Role.VOCABULARY && (isLeftOpen(left) || isLeftOpen(right))) {
            return awaiting(operation.span, role, operands.first to left, operands.second to right)
        }
        // An operand still unsettled is no value yet, not even `null` (SPEC §3.4, §7.4): said at that operand.
        for ((operand, written) in listOf(left to operands.first, right to operands.second)) {
            unsettled(operation.operator.text, operand)?.let { return unsettledRead(written?.span ?: operation.span, it, written, scope) }
        }
        // A power is judged by its base's kind first, an instant exponent too (SPEC §7.4).
        if (operation.operator == BinaryOp.POWER) return power(operation, left, right, role)
        if (left is InstantValue || right is InstantValue) return instant(operation, left, right, role)
        return when (operation.operator) {
            BinaryOp.ADD, BinaryOp.SUBTRACT, BinaryOp.MULTIPLY, BinaryOp.DIVIDE, BinaryOp.REMAINDER -> numeric(operation, left, right, role)
            BinaryOp.POWER -> power(operation, left, right, role)
            BinaryOp.EQUAL, BinaryOp.NOT_EQUAL -> equality(operation, left, right, role)
            BinaryOp.LESS, BinaryOp.GREATER, BinaryOp.LESS_OR_EQUAL, BinaryOp.GREATER_OR_EQUAL -> compare(operation, left, right, role)
            BinaryOp.AND, BinaryOp.OR, BinaryOp.RANGE -> error("'${operation.operator}' is not arithmetic")
        }
    }

    private fun numeric(operation: Operation, left: Value, right: Value, role: Role): Value {
        if (operation.operator == BinaryOp.ADD && left is StringValue && right is StringValue) {
            // Checked before building: the budget exists to prevent the allocation.
            if (!budget.string(left.value.length.toLong() + right.value.length)) return budget.bottom()
            return StringValue(left.value + right.value, operation.span, role)
        }
        if (left is QuantityValue || right is QuantityValue) return quantities.arithmetic(operation, left, right, role)
        if (left !is NumberValue || right !is NumberValue) return cannot(operation, left, right)
        // Two exact operands stay exact (a rational when `/` must); an inexact one makes a float.
        val result = when (operation.operator) {
            BinaryOp.ADD -> left.plus(right)
            BinaryOp.SUBTRACT -> left.minus(right)
            BinaryOp.MULTIPLY -> left.times(right)
            BinaryOp.DIVIDE -> left.divide(right)
            BinaryOp.REMAINDER -> left.remainder(right)
            else -> error("'${operation.operator}' is not a numeric operator")
        }
        return evaluator.sized(result, operation.span, role)
    }

    /** `a ^ b` and `a²` (SPEC §5.3): exact for an exact base and whole exact exponent, else fdlibm's `pow`. */
    private fun power(operation: Operation, base: Value, exponent: Value, role: Role): Value {
        // An operand of a kind `^` never takes is refused with the other, whatever that is (SPEC §7.4).
        if (base !is NumberValue && base !is QuantityValue) return cannot(operation, base, exponent)
        if (exponent is QuantityValue) {
            val ratio = "${valueText(exponent)} / 1${exponent.unit}"
            return typeError(
                operation.span,
                "an exponent is a number, and ${valueText(exponent)} is a quantity — take its ratio to a unit, as in ${quoted(ratio)}",
            )
        }
        if (exponent !is NumberValue) return cannot(operation, base, exponent)
        return when (base) {
            is QuantityValue -> quantities.power(operation, base, exponent, role)
            is NumberValue -> evaluator.sized(base.power(exponent, budget), operation.span, role)
            else -> cannot(operation, base, exponent)
        }
    }

    /** An instant is a point (SPEC §8.3): it compares, moves by a ~duration, and subtracts to one; nothing else. */
    private fun instant(operation: Operation, left: Value, right: Value, role: Role): Value {
        when (operation.operator) {
            BinaryOp.EQUAL, BinaryOp.NOT_EQUAL -> return equality(operation, left, right, role)
            BinaryOp.LESS, BinaryOp.GREATER, BinaryOp.LESS_OR_EQUAL, BinaryOp.GREATER_OR_EQUAL -> {
                if (left is InstantValue && right is InstantValue) {
                    return BooleanValue(satisfies(operation.operator, left.epochMillis.compareTo(right.epochMillis)), operation.span, role)
                }
                return cannot(operation, left, right)
            }
            BinaryOp.ADD, BinaryOp.SUBTRACT -> Unit
            else -> return cannot(operation, left, right)
        }
        if (left is InstantValue && right is InstantValue) return difference(operation, left, right, role)
        val point = (left as? InstantValue) ?: (right as InstantValue)
        val other = if (left === point) right else left
        val duration = (other as? QuantityValue)?.takeIf { it.dimension == mapOf(DURATION to 1) }
        if (duration == null) return typeError(operation.span, "only a `~duration` moves an #instant, not ${valueText(other)}")
        if (operation.operator == BinaryOp.SUBTRACT && right === point) {
            return typeError(operation.span, "an #instant is not taken from a `~duration` — write the instant first")
        }
        val offset = wholeMilliseconds(operation, duration) { return it }
        val moved = try {
            if (operation.operator == BinaryOp.ADD) {
                Math.addExact(point.epochMillis, offset)
            } else {
                Math.subtractExact(point.epochMillis, offset)
            }
        } catch (_: ArithmeticException) {
            return outOfInstantRange(operation)
        }
        if (!InstantValue.inRange(moved)) return outOfInstantRange(operation)
        return InstantValue(moved, operation.span, role)
    }

    private fun difference(operation: Operation, left: InstantValue, right: InstantValue, role: Role): Value {
        if (operation.operator == BinaryOp.ADD) {
            return typeError(operation.span, "two instants do not add — subtract them for the `~duration` between")
        }
        val millisecond = millisecond() ?: return noMilliseconds(operation)
        val between = try {
            Math.subtractExact(left.epochMillis, right.epochMillis)
        } catch (_: ArithmeticException) {
            return outOfInstantRange(operation)
        }
        return QuantityValue(NumberValue.integer(between, operation.span, role), listOf(UnitPart(millisecond, 1)), operation.span, role)
    }

    /** An instant moves by whole milliseconds, never rounded (SPEC §8.3); range is checked before wholeness. */
    private inline fun wholeMilliseconds(operation: Operation, duration: QuantityValue, refuse: (Value) -> Nothing): Long {
        val millisecond = millisecond() ?: refuse(noMilliseconds(operation))
        val converted = when (val conversion = convert(duration, listOf(UnitPart(millisecond, 1)), budget)) {
            is Outcome.Ok -> conversion.value
            is Outcome.Refused -> refuse(conversion.bottomAt(operation.span))
        }
        val milliseconds = when (val number = converted.toNumber()) {
            is Outcome.Ok -> number.value
            is Outcome.Refused -> refuse(outOfInstantRange(operation))
        }
        val exact = milliseconds.exact
        val past = if (exact != null) {
            exact.numerator.abs() / exact.denominator > MAX_MILLISECONDS
        } else {
            abs(milliseconds.value) >= Long.MAX_VALUE.toDouble()
        }
        if (past) refuse(outOfInstantRange(operation))
        val whole = milliseconds.whole ?: refuse(
            typeError(
                operation.span,
                "`${operation.operator.text}` would move an #instant by ${valueText(duration)}, which is not a whole " +
                    "number of milliseconds",
            ),
        )
        return whole.toLong()
    }

    /** The unit an instant counts: the standard library's `~duration` declares it, and a load without that library may not (SPEC §8.3). */
    private fun millisecond(): UnitDeclaration? = (evaluator.declarations[DURATION] as? Axis.Measure)?.units?.get("ms")

    private fun noMilliseconds(operation: Operation): Value =
        typeError(operation.span, "an #instant counts milliseconds, and the `~duration` axis declares no `ms`")

    private fun outOfInstantRange(operation: Operation): Value = Bottom.of(
        ErrorCode.OUT_OF_RANGE,
        operation.span,
        "`${operation.operator.text}` would move an #instant past the instants treadle holds, $INSTANT_RANGE_TEXT",
    )

    private fun compare(operation: Operation, left: Value, right: Value, role: Role): Value {
        val order = when {
            left is StringValue && right is StringValue -> left.value.compareTo(right.value)
            // On the tower: through Double, two values one apart would compare equal past 2^53.
            left is NumberValue && right is NumberValue -> left.compareTo(right)
            // Across any units: `1km/h < 1m/s`, `20°C < 300K`.
            left is QuantityValue && right is QuantityValue ->
                return quantities.order(operation, left, right) { satisfies(operation.operator, it) }.withRole(role)
            left is QuantityValue || right is QuantityValue -> return quantities.quantityWithNumber(operation, left, right)
            else -> return cannot(operation, left, right)
        }
        return BooleanValue(satisfies(operation.operator, order), operation.span, role)
    }

    private fun satisfies(operator: BinaryOp, comparison: Int): Boolean = when (operator) {
        BinaryOp.LESS -> comparison < 0
        BinaryOp.GREATER -> comparison > 0
        BinaryOp.LESS_OR_EQUAL -> comparison <= 0
        BinaryOp.GREATER_OR_EQUAL -> comparison >= 0
        else -> false
    }

    /** Unlike kinds are an error, since `false` would be a guess; `null` compares with anything (SPEC §7.4). */
    private fun equality(operation: Operation, left: Value, right: Value, role: Role): Value {
        val same = when {
            left is NullValue || right is NullValue -> left is NullValue && right is NullValue
            left is QuantityValue && right is QuantityValue ->
                return quantities.order(operation, left, right) { (it == 0) == (operation.operator == BinaryOp.EQUAL) }.withRole(role)
            (left is QuantityValue) != (right is QuantityValue) && (left is NumberValue || right is NumberValue) ->
                return quantities.quantityWithNumber(operation, left, right)
            else -> equalValue(left, right, budget) ?: return cannot(operation, left, right)
        }
        return BooleanValue(same == (operation.operator == BinaryOp.EQUAL), operation.span, role)
    }

    /** An operator's operands of kinds it does not take (SPEC §5.3, §7.4). */
    fun cannot(operation: Operation, left: Value, right: Value): Value {
        val verb = if (operation.operator in COMPARISONS) "compare" else "combine"
        val refused = "`${operation.operator.text}` does not $verb ${valueText(left)} and ${valueText(right)}"
        return Bottom(TreadleError(ErrorCode.TYPE_MISMATCH, refused, operation.span).between(left, right))
    }

    private companion object {
        /** The measure an instant moves along (SPEC §8.3), declared in core/measures.treadle. */
        const val DURATION: String = "duration"

        val COMPARISONS: Set<BinaryOp> = EnumSet.of(
            BinaryOp.EQUAL,
            BinaryOp.NOT_EQUAL,
            BinaryOp.LESS,
            BinaryOp.GREATER,
            BinaryOp.LESS_OR_EQUAL,
            BinaryOp.GREATER_OR_EQUAL,
        )

        /** An instant is a `Long` of milliseconds; no move past this can land on one. */
        val MAX_MILLISECONDS: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
    }
}

/** Why [operand] is no operand for [operator] yet: a disjunction with no default, or a constraint (SPEC §3.4, §7.4); null for a value. */
internal fun unsettled(operator: String, operand: Value): String? = when {
    operand is DisjunctionValue -> "`$operator` needs values, and ${valueText(operand)} has no default"
    // A pattern given as data is a value (SPEC §8.2).
    operand is PatternValue && operand.isDatum -> null
    operand is ConstraintValue || operand is Top || operand is Awaiting ->
        "`$operator` needs values, and ${valueText(operand)} is a constraint"
    else -> null
}

/** Whether `==` holds (SPEC §5.3, §7.4): numbers across the tower; null across kinds or dimensions. */
internal fun equalValue(left: Value, right: Value, budget: Budget): Boolean? = when {
    left is NumberValue && right is NumberValue -> numbersEqual(left, right)
    left is QuantityValue && right is QuantityValue ->
        if (left.dimension != right.dimension) null else (compareQuantities(left, right, budget) as? Outcome.Ok)?.value == 0
    else -> sameData(left, right)
}
