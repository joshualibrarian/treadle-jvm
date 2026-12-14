package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.clipped
import dev.everydaythings.treadle.lattice.isNumeric
import dev.everydaythings.treadle.number.DIVISION_BY_ZERO
import dev.everydaythings.treadle.number.ExactNumber
import dev.everydaythings.treadle.number.UnitProduct
import dev.everydaythings.treadle.number.compareQuantities
import dev.everydaythings.treadle.number.convert
import dev.everydaythings.treadle.number.difference
import dev.everydaythings.treadle.number.divide
import dev.everydaythings.treadle.number.invertUnits
import dev.everydaythings.treadle.number.minus
import dev.everydaythings.treadle.number.multiplyUnits
import dev.everydaythings.treadle.number.plus
import dev.everydaythings.treadle.number.power
import dev.everydaythings.treadle.number.remainder
import dev.everydaythings.treadle.number.rescaled
import dev.everydaythings.treadle.number.scaleOf
import dev.everydaythings.treadle.number.times
import dev.everydaythings.treadle.number.unitPowerPast
import dev.everydaythings.treadle.number.whole
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.resemblance
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.UnitTerm
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Decade
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitKind
import dev.everydaythings.treadle.value.UnitPart
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.dimensionOf
import dev.everydaythings.treadle.value.dimensionText
import dev.everydaythings.treadle.value.map
import dev.everydaythings.treadle.value.then
import dev.everydaythings.treadle.value.valueText
import kotlin.math.abs

/** Quantities (SPEC §6.2): the right operand converts into the left's unit, exact and rounded once; a point or a level is not an amount. */
internal class Quantities(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget

    /** [number] in the unit [terms] write; a host's number that is no value is refused once the unit is judged. */
    fun literal(number: Outcome<NumberValue>, terms: List<UnitTerm>, written: String, span: Span, role: Role): Value {
        val units = ArrayList<UnitPart>(terms.size)
        for ((index, term) in terms.withIndex()) {
            when (val found = evaluator.world.units?.lookup(term.name)) {
                null -> return unknownUnit(term.name, divides = index == terms.indexOfFirst { it.power < 0 }, span)
                is UnitLookup.Failed -> return found.bottom
                is UnitLookup.Found -> units.add(UnitPart(found.unit, term.power))
            }
        }
        units.firstOrNull { it.unit.kind != UnitKind.LINEAR }?.let { point ->
            if (units.size > 1 || point.power != 1) {
                return notAnAmount(
                    span,
                    "${quoted(written)} puts ${quoted(point.unit.name)}, a unit of ${pointKind(point.unit)}s, in a compound unit",
                )
            }
        }
        // Written twice, a unit is multiplied in: `m·m` is `m²`, as `1m * 1m` is.
        return build(number, product(emptyList(), units) { return it }, span, role)
    }

    /** `point` or `level`: what a quantity in [unit] is, rather than an amount (SPEC §6.2). */
    private fun pointKind(unit: UnitDeclaration): String = if (unit.kind == UnitKind.LOGARITHMIC) "level" else "point"

    /** [quantity], a point or a level, refused by [operator], which takes amounts (SPEC §6.2). */
    private fun takesAmounts(span: Span, quantity: QuantityValue, operator: String): Value =
        notAnAmount(span, "${valueText(quantity)} is a ${pointKind(quantity.units[0].unit)}, and `$operator` takes amounts")

    /** A point or a level where an amount is meant: added as one, multiplied, divided or raised (SPEC §6.2). */
    private fun notAnAmount(span: Span, message: String): Value = Bottom.of(ErrorCode.UNIT_MISMATCH, span, message)

    /** No measure declares [name]; if it is the first after the unit's `/` ([divides]), the literal likely meant a division (SPEC §2.5). */
    private fun unknownUnit(name: String, divides: Boolean, span: Span): Value {
        val literal = span.fragment?.source?.substring(span.start, span.end)?.takeIf { divides && '/' in it }
            ?: return unknownUnit(name, span)
        return Bottom.of(
            ErrorCode.UNKNOWN_UNIT,
            span,
            "no measure declares ${quoted(name)}, so ${quoted(literal)} has no unit",
            hint = "to divide, write ${quoted("${literal.substringBefore('/')} / ${literal.substringAfter('/')}")}",
        )
    }

    /** No measure declares [name], said at [span] with how to put it right. */
    fun unknownUnit(name: String, span: Span): Value =
        Bottom.of(ErrorCode.UNKNOWN_UNIT, span, "no measure declares ${quoted(name)}", hint = unknownUnitHint(name))

    /** How to put an unknown unit right: an operator the position made a unit's is the likely slip, then a lookalike, then a missing
     * declaration (SPEC §2.5). */
    private fun unknownUnitHint(name: String): String {
        val operator = name.firstOrNull()?.takeIf { it in OPERATOR_CHARACTERS }
            ?: return resemblance(name) ?: "add ${quoted("${clipped(name)}: …")} to a measure"
        val bracketed = quoted(if (operator == '^') "^(-3)" else "$operator (-3)")
        return "after a number, an operator with no operand after it is part of the unit: bracket a negative operand, as in $bracketed"
    }

    /** [number] in [units], as it is. */
    private fun build(number: Outcome<NumberValue>, units: List<UnitPart>, span: Span, role: Role): Value =
        build(number, UnitProduct(ExactNumber.ONE, units), span, role)

    /** [number] times the product's factor, rounded once, in its units; a plain number where they cancel, as `90km / 30km` (SPEC §6.2). */
    private fun build(number: Outcome<NumberValue>, product: UnitProduct, span: Span, role: Role): Value {
        val units = product.units
        val dimension = try {
            dimensionOf(units)
        } catch (_: ArithmeticException) {
            return powerTooLarge()
        }
        if (pastPowerBudget(units.map { it.power }) || pastPowerBudget(dimension.values)) return powerTooLarge()
        val factor = if (dimension.isEmpty()) scaleOf(units, budget).map { product.factor * it } else Outcome.Ok(product.factor)
        val sized = evaluator.sized(number.then { value -> factor.then { value.rescaled(it).toNumber() } }, span, role)
        if (dimension.isEmpty() || sized !is NumberValue) return sized
        return QuantityValue(sized, units, span, role)
    }

    /** Whether a unit's power is past the number budget, which bounds it (SPEC §6.2, §11): `m⁵⁰⁰⁰` is past 4,096. */
    private fun pastPowerBudget(powers: Collection<Int>): Boolean = powers.any { abs(it.toLong()) > budget.budgets.numberBits }

    private fun powerTooLarge(): Value {
        budget.exhaust(ErrorCode.BUDGET_NUMBER_BITS, unitPowerPast(budget.budgets))
        return budget.bottom()
    }

    /** [left] times [right], the factor sized as it is built (SPEC §11); or what [orElse] makes of a refusal. */
    private inline fun product(left: List<UnitPart>, right: List<UnitPart>, orElse: (Value) -> Nothing): UnitProduct =
        when (val product = multiplyUnits(left, right, budget)) {
            is Outcome.Ok -> product.value
            is Outcome.Refused -> orElse(budget.bottom())
        }

    /** `+ - * / %` with a quantity on at least one side. */
    fun arithmetic(operation: Operation, left: Value, right: Value, role: Role): Value = when (operation.operator) {
        BinaryOp.MULTIPLY, BinaryOp.DIVIDE -> multiply(operation, left, right, role)
        else -> add(operation, left, right, role)
    }

    /** A right unit of a measure the left also has converts into the left's first: `2km * 500m` is `1km²`. */
    private fun multiply(operation: Operation, left: Value, right: Value, role: Role): Value {
        val divide = operation.operator == BinaryOp.DIVIDE
        // An operand's kind is judged first, then whether a quantity is an amount (SPEC §6.2, §7.4).
        if (!isNumeric(left) || !isNumeric(right)) return evaluator.arithmetic.cannot(operation, left, right)
        for (side in listOf(left, right)) {
            if (side is QuantityValue && side.isPoint) return takesAmounts(operation.span, side, operation.operator.text)
        }
        val leftNumber = (left as? QuantityValue)?.number ?: left as NumberValue
        val rightNumber = (right as? QuantityValue)?.number ?: right as NumberValue
        val leftUnits = (left as? QuantityValue)?.units.orEmpty()
        val rightUnits = (right as? QuantityValue)?.units.orEmpty()
        // The numbers in their own units, then the product rescaled into the left's, once (SPEC §6.2).
        val number = if (divide) leftNumber.divide(rightNumber) else leftNumber.times(rightNumber)
        // Said before the unit is judged; a result past a double, only after.
        if (number == DIVISION_BY_ZERO) return divideByZero(operation.span)
        return build(number, product(leftUnits, if (divide) invertUnits(rightUnits) else rightUnits) { return it }, operation.span, role)
    }

    /** Only a whole power (SPEC §6.2), judged on the exponent's value so `2.0` will do: a unit's powers are whole. */
    fun power(operation: Operation, quantity: QuantityValue, exponent: NumberValue, role: Role): Value {
        if (quantity.isPoint) return takesAmounts(operation.span, quantity, "^")
        val whole = exponent.whole
        if (whole == null) {
            return typeError(operation.span, "${valueText(quantity)} is raised only to whole powers, not ${valueText(exponent)}")
        }
        val times = whole.takeIf { it.bitLength() < 32 }?.toInt() ?: return powerTooLarge()
        // The unit's powers are judged before the number is raised.
        val units = try {
            quantity.units.map { it.copy(power = Math.multiplyExact(it.power, times)) }.filter { it.power != 0 }
        } catch (_: ArithmeticException) {
            return powerTooLarge()
        }
        if (pastPowerBudget(units.map { it.power })) return powerTooLarge()
        val number = when (val raised = quantity.number.power(exponent, budget)) {
            is Outcome.Ok -> raised.value
            is Outcome.Refused -> return evaluator.sized(raised, operation.span, role)
        }
        return build(Outcome.Ok(number), units, operation.span, role)
    }

    /** `+`, `-` and `%` need one dimension, and the right operand converts into the left's unit. */
    private fun add(operation: Operation, left: Value, right: Value, role: Role): Value {
        val leftQuantity = left as? QuantityValue
        val rightQuantity = right as? QuantityValue
        // A level on either side of `%` is no operand for it, whatever the other is; a point, once the two share a dimension (SPEC §6.2).
        if (operation.operator == BinaryOp.REMAINDER) {
            if (!isNumeric(left) || !isNumeric(right)) return evaluator.arithmetic.cannot(operation, left, right)
            val quantities = listOfNotNull(leftQuantity, rightQuantity)
            val apart = leftQuantity != null && rightQuantity != null && leftQuantity.dimension != rightQuantity.dimension
            val refused = quantities.firstOrNull { it.isPoint && it.units[0].unit.kind == UnitKind.LOGARITHMIC }
                ?: quantities.firstOrNull { it.isPoint }?.takeUnless { apart }
            if (refused != null) return takesAmounts(operation.span, refused, "%")
        }
        if (leftQuantity == null || rightQuantity == null) return quantityWithNumber(operation, left, right)
        levels(operation, leftQuantity, rightQuantity, role)?.let { return it }
        if (leftQuantity.dimension != rightQuantity.dimension) return mismatch(operation, leftQuantity, rightQuantity)
        if (leftQuantity.isPoint || rightQuantity.isPoint) return points(operation, leftQuantity, rightQuantity, role)
        val rightNumber = converted(rightQuantity, leftQuantity.units, operation) { return it }
        val number = when (operation.operator) {
            BinaryOp.ADD -> leftQuantity.number.plus(rightNumber)
            BinaryOp.SUBTRACT -> leftQuantity.number.minus(rightNumber)
            else -> leftQuantity.number.remainder(rightNumber)
        }
        return inUnitOf(leftQuantity, number, operation.span, role)
    }

    /** SPEC §6.2's table for offset units; `%` never reaches here, as [add] refuses it first. */
    private fun points(operation: Operation, left: QuantityValue, right: QuantityValue, role: Role): Value {
        return when {
            left.isPoint && right.isPoint ->
                if (operation.operator == BinaryOp.ADD) {
                    notAnAmount(
                        operation.span,
                        "${valueText(left)} and ${valueText(right)} are points, and two points do not add — " +
                            "subtract them for the amount between",
                    )
                } else {
                    // A point minus a point is an amount in the measure's base: `25°C - 20°C` is `5K`; offset units need one (SPEC §6.2).
                    val base =
                        checkNotNull((evaluator.declarations[left.units[0].unit.measure] as? Axis.Measure)?.base) {
                            "an offset unit's measure has a base"
                        }
                    val between = when (val outcome = difference(left, right, budget)) {
                        is Outcome.Ok -> outcome.value
                        is Outcome.Refused -> return outcome.bottomAt(operation.span)
                    }
                    build(between.toNumber(), listOf(UnitPart(base, 1)), operation.span, role)
                }
            // A point moves by an amount, and stays in its own unit: `70°F - 5K` is `61°F`.
            left.isPoint -> {
                val moved = converted(right, stepUnit(left), operation) { return it }
                inUnitOf(left, operation.moving(left.number, moved), operation.span, role)
            }
            // An amount plus a point is a point too: `5K + 20°C` is `25°C`.
            operation.operator == BinaryOp.ADD -> {
                val moved = converted(left, stepUnit(right), operation) { return it }
                inUnitOf(right, right.number.plus(moved), operation.span, role)
            }
            else -> notAnAmount(operation.span, "${valueText(right)} is a point, and is not taken from an amount — write the point first")
        }
    }

    /** A point's unit without its zero: one step of it, the amount a move converts into. */
    private fun stepUnit(point: QuantityValue): List<UnitPart> = listOf(UnitPart(point.units[0].unit.copy(zero = null), 1))

    /** SPEC §6.2's table for logarithmic units: a gain moves a level, two levels differ by one; null where neither is a level. */
    private fun levels(operation: Operation, left: QuantityValue, right: QuantityValue, role: Role): Value? {
        val leftDecade = left.decade
        val rightDecade = right.decade
        return when {
            leftDecade != null && rightDecade != null -> {
                if (left.dimension != right.dimension) return mismatch(operation, left, right)
                if (operation.operator == BinaryOp.ADD) {
                    return notAnAmount(
                        operation.span,
                        "${valueText(left)} and ${valueText(right)} are levels, and two levels do not " +
                            "add — subtract them for the gain between",
                    )
                }
                val rightNumber = converted(right, left.units, operation) { return it }
                build(left.number.minus(rightNumber), leftDecade.units, operation.span, role)
            }
            leftDecade != null -> moved(operation, left, leftDecade, right, levelFirst = true, role)
            rightDecade != null -> moved(operation, right, rightDecade, left, levelFirst = false, role)
            else -> null
        }
    }

    /** The [level] moved by [other], a gain of its [decade]'s dimension, taken from it only where the level is [levelFirst]. */
    private fun moved(
        operation: Operation,
        level: QuantityValue,
        decade: Decade,
        other: QuantityValue,
        levelFirst: Boolean,
        role: Role,
    ): Value {
        if (other.dimension != decade.dimension) {
            return notAnAmount(operation.span, "${valueText(level)} is a level, and moves by a gain, not by ${valueText(other)}")
        }
        if (!levelFirst && operation.operator == BinaryOp.SUBTRACT) {
            return notAnAmount(operation.span, "${valueText(level)} is a level, and is not taken from a gain — write the level first")
        }
        val gain = converted(other, decade.units, operation) { return it }
        return inUnitOf(level, operation.moving(level.number, gain), operation.span, role)
    }

    /** [number] moved by [amount]: forward for `+`, back for `-`. */
    private fun Operation.moving(number: NumberValue, amount: ExactNumber): Outcome<NumberValue> =
        if (operator == BinaryOp.ADD) number.plus(amount) else number.minus(amount)

    private inline fun converted(
        quantity: QuantityValue,
        units: List<UnitPart>,
        operation: Operation,
        orElse: (Value) -> Nothing,
    ): ExactNumber = when (val conversion = convert(quantity, units, budget)) {
        is Outcome.Ok -> conversion.value
        is Outcome.Refused -> orElse(conversion.bottomAt(operation.span))
    }

    /** [number] in [quantity]'s unit, sized like any computed number. */
    private fun inUnitOf(quantity: QuantityValue, number: Outcome<NumberValue>, span: Span, role: Role): Value {
        val sized = evaluator.sized(number, span, role)
        return if (sized is NumberValue) quantity.copy(number = sized, span = span, role = role) else sized
    }

    /** Compared in the base, as numbers are (SPEC §5.3, §6.2), so the order of the operands never matters. */
    fun order(operation: Operation, left: QuantityValue, right: QuantityValue, holds: (Int) -> Boolean): Value {
        if (left.dimension != right.dimension) return mismatch(operation, left, right)
        return when (val order = compareQuantities(left, right, budget)) {
            is Outcome.Ok -> BooleanValue(holds(order.value), operation.span)
            is Outcome.Refused -> order.bottomAt(operation.span)
        }
    }

    /** A quantity against a bare number, which is dimensionless, not of every unit. */
    fun quantityWithNumber(operation: Operation, left: Value, right: Value): Value {
        val quantity = (left as? QuantityValue) ?: (right as QuantityValue)
        val other = if (left === quantity) right else left
        if (other !is NumberValue) return evaluator.arithmetic.cannot(operation, left, right)
        return Bottom.of(ErrorCode.UNIT_MISMATCH, operation.span, "${valueText(quantity)} has a unit and ${valueText(other)} has none")
    }

    fun mismatch(operation: Operation, left: QuantityValue, right: QuantityValue): Value = Bottom.of(
        ErrorCode.UNIT_MISMATCH,
        operation.span,
        "${valueText(left)} measures ${dimensionText(left.dimension)}, and ${valueText(right)} ${dimensionText(right.dimension)}",
    )
}

/** The characters of treadle's operators, any of which a number's position can make the first of its unit's (SPEC §2.5). */
private val OPERATOR_CHARACTERS: Set<Char> = "+-*/%^<>=!&|?:".toSet()
