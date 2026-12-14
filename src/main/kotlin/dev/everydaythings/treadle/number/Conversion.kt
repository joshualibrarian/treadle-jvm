package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.numberPastBits
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitPart
import dev.everydaythings.treadle.value.map
import dev.everydaythings.treadle.value.refused
import dev.everydaythings.treadle.value.then
import dev.everydaythings.treadle.value.valueText
import java.math.BigInteger

// Unit conversion within a dimension (SPEC §6.2): computed exactly and rounded once, so no answer depends on step order.

/** [quantity]'s number in [units], a unit of the same dimension. */
internal fun convert(quantity: QuantityValue, units: List<UnitPart>, budget: Budget): Outcome<ExactNumber> {
    val number = quantity.number.toExact()
    // Already in those units, it uses no size, so a float one makes it no less exact (SPEC §6.2).
    if (quantity.units == units) return Outcome.Ok(number)
    val target = units.singleOrNull()?.takeIf { it.power == 1 }?.unit
    val zero = target?.exactZero
    val targetLevel = target?.level
    val level = quantity.level
    val converted = when {
        targetLevel != null && level != null -> levelToLevel(quantity, number, level, targetLevel)
        targetLevel != null -> toLevel(quantity, number, targetLevel, budget)
        // Into a point's unit: (place − zero) / step; an amount counts from the base's zero.
        target != null && zero != null -> toBase(quantity, number, budget).map { base -> (base - zero) / target.exactSize }
        else -> toBase(quantity, number, budget).then { base -> scaleOf(units, budget).map { base / it } }
    }
    return converted.then { sizedIfExact(it, budget) }
}

/** Each in the base exactly, then exact if both are, else as doubles; operand order never matters (SPEC §6.2). */
internal fun compareQuantities(left: QuantityValue, right: QuantityValue, budget: Budget): Outcome<Int> = ordered(left, right) {
    val leftLevel = left.level
    val rightLevel = right.level
    if (leftLevel != null && rightLevel != null) {
        return@ordered decadesBetween(left, leftLevel, right, rightLevel).map {
            if (!it.fromFloat) it.ratio.signum else compareDoubles(nearestDouble(it.ratio), 0.0)
        }
    }
    inBase(left, right, budget).map { (leftBase, rightBase) ->
        if (!leftBase.fromFloat && !rightBase.fromFloat) {
            leftBase.ratio.compareTo(rightBase.ratio)
        } else {
            compareDoubles(nearestDouble(leftBase.ratio), nearestDouble(rightBase.ratio))
        }
    }
}

/** Met when alike in exactness and equal in the base, unrounded, so order cannot decide it (SPEC §3.3, §6.2). */
internal fun sameQuantity(left: QuantityValue, right: QuantityValue, budget: Budget): Outcome<Boolean> = ordered(left, right) {
    if (left.number.isExact != right.number.isExact) return@ordered Outcome.Ok(false)
    val leftLevel = left.level
    val rightLevel = right.level
    if (leftLevel != null && rightLevel != null) {
        return@ordered decadesBetween(left, leftLevel, right, rightLevel).map { it.ratio.signum == 0 }
    }
    inBase(left, right, budget).map { (leftBase, rightBase) -> leftBase.ratio == rightBase.ratio }
}

/** What comparing [left] and [right] comes to; one past what a double holds gives them no order (SPEC §6.2). */
private inline fun <T> ordered(left: QuantityValue, right: QuantityValue, compare: () -> Outcome<T>): Outcome<T> =
    when (val compared = compare()) {
        is Outcome.Refused -> if (compared.code != ErrorCode.OUT_OF_RANGE) {
            compared
        } else {
            Outcome.Refused(
                ErrorCode.OUT_OF_RANGE,
                "${valueText(left)} and ${valueText(right)} have no order, as one is past what a double holds",
            )
        }
        is Outcome.Ok -> compared
    }

/** Where [quantity] lies in the base units, a point at its place; null where the budget or a double has no room for it. */
internal fun magnitude(quantity: QuantityValue, budget: Budget): ExactNumber? = (sizedInBase(quantity, budget) as? Outcome.Ok)?.value

/** The amount between two points, in the base: `25°C - 20°C` is 5 (kelvin). */
internal fun difference(left: QuantityValue, right: QuantityValue, budget: Budget): Outcome<ExactNumber> =
    inBase(left, right, budget).then { (leftBase, rightBase) -> sizedIfExact(leftBase - rightBase, budget) }

/** Both quantities exactly in the base, each sized against [budget], or why one has no value there. */
private fun inBase(left: QuantityValue, right: QuantityValue, budget: Budget): Outcome<Pair<ExactNumber, ExactNumber>> =
    sizedInBase(left, budget).then { leftBase -> sizedInBase(right, budget).map { rightBase -> leftBase to rightBase } }

/** [quantity] exactly in the base, sized against [budget], or why it has no value there. */
private fun sizedInBase(quantity: QuantityValue, budget: Budget): Outcome<ExactNumber> =
    toBase(quantity, quantity.number.toExact(), budget).then { sizedIfExact(it, budget) }

/** A logarithmic unit, and what one tenfold counts for in it (SPEC §6.2). */
private class LevelUnit(val unit: UnitDeclaration, val decade: ExactNumber)

private val UnitDeclaration.level: LevelUnit? get() = decade?.let { LevelUnit(this, it.exactNumber) }

/** The unit of a level, `20dBm`'s; null for a quantity that is no level. */
private val QuantityValue.level: LevelUnit? get() = units.singleOrNull()?.unit?.level

/** Decades between two levels, `e₁ − e₂ + log₁₀(r₁ / r₂)` with `e = L / n`, compared against zero (SPEC §6.2). */
private fun decadesBetween(left: QuantityValue, leftLevel: LevelUnit, right: QuantityValue, rightLevel: LevelUnit): Outcome<ExactNumber> {
    val decades = left.number.toExact() / leftLevel.decade - right.number.toExact() / rightLevel.decade
    val references = log10(leftLevel.unit.exactSize / rightLevel.unit.exactSize) ?: return PAST_A_DOUBLE
    return Outcome.Ok(decades + references)
}

/** A level into another logarithmic unit of its measure: `n₂ × (L / n₁ + log₁₀(r₁ / r₂))`. */
private fun levelToLevel(quantity: QuantityValue, number: ExactNumber, from: LevelUnit, target: LevelUnit): Outcome<ExactNumber> {
    val references = log10(from.unit.exactSize / target.unit.exactSize) ?: return notPositive(quantity, target.unit)
    return Outcome.Ok(target.decade * (number / from.decade + references))
}

/** An amount or a point into a level: `n × log₁₀(q / r)`; a quantity that is not positive has none. */
private fun toLevel(quantity: QuantityValue, number: ExactNumber, target: LevelUnit, budget: Budget): Outcome<ExactNumber> {
    val base = when (val inBase = toBase(quantity, number, budget)) {
        is Outcome.Ok -> inBase.value
        is Outcome.Refused -> return inBase
    }
    val tenfolds = log10(base / target.unit.exactSize) ?: return notPositive(quantity, target.unit)
    return Outcome.Ok(target.decade * tenfolds)
}

/** In the base: an amount's `value × size`, a point's `zero + value × step`, a level's `ref × 10^(L / n)`. */
private fun toBase(quantity: QuantityValue, number: ExactNumber, budget: Budget): Outcome<ExactNumber> {
    val unit = quantity.units.singleOrNull()?.unit
    val zero = unit?.exactZero
    val decade = unit?.decade
    return when {
        zero != null -> Outcome.Ok(zero + number * unit.exactSize)
        decade != null -> tenTo(number / decade.exactNumber, budget).map { unit.exactSize * it }
        else -> scaleOf(quantity.units, budget).map { number * it }
    }
}

/** log₂ 10 to twenty digits, `332192809488736234787 / 10^20`: `10^k` has ⌊k · log₂ 10⌋ + 1 bits. */
private val LOG2_OF_TEN = Ratio.of(BigInteger("332192809488736234787"), BigInteger.TEN.pow(20))

/** `10^e`: exact for a whole `e`, sized before it is built; otherwise the float power of SPEC §5.3. */
private fun tenTo(exponent: ExactNumber, budget: Budget): Outcome<ExactNumber> {
    if (exponent.ratio.isInteger) {
        val bits = exponent.ratio.numerator.abs() * LOG2_OF_TEN.numerator / LOG2_OF_TEN.denominator + BigInteger.ONE
        if (bits.bitLength() > 31 || !budget.number(bits.toInt())) return overBudget(budget)
        return Outcome.Ok(ExactNumber(Ratio.of(BigInteger.TEN).pow(exponent.ratio.numerator.toInt()), exponent.fromFloat))
    }
    val tenfolds = nearestDouble(exponent.ratio)
    val raised = Fdlibm.pow(10.0, tenfolds)
    if (raised.isInfinite()) return PAST_A_DOUBLE
    return Outcome.Ok(ExactNumber(exactRatioOf(raised), fromFloat = true))
}

/** `log₁₀ R`: exact for a whole power of ten, else fdlibm's of the nearest double; null unless `R` is positive. */
private fun log10(number: ExactNumber): ExactNumber? {
    if (number.ratio.signum <= 0) return null
    powerOfTen(number.ratio)?.let { return ExactNumber(Ratio.of(BigInteger.valueOf(it.toLong())), number.fromFloat) }
    val tenfolds = Fdlibm.log10(nearestDouble(number.ratio))
    if (!tenfolds.isFinite()) return null
    return ExactNumber(exactRatioOf(tenfolds), fromFloat = true)
}

/** `k` when [ratio] is exactly `10^k`. */
private fun powerOfTen(ratio: Ratio): Int? {
    val (power, sign) = when {
        ratio.isInteger -> ratio.numerator to 1
        ratio.numerator == BigInteger.ONE -> ratio.denominator to -1
        else -> return null
    }
    val digits = power.toString()
    if (digits[0] != '1' || digits.drop(1).any { it != '0' }) return null
    return sign * (digits.length - 1)
}

private fun notPositive(quantity: QuantityValue, target: UnitDeclaration): Outcome.Refused = Outcome.Refused(
    ErrorCode.OUT_OF_RANGE,
    "${valueText(quantity)} has no level in ${quoted(target.name)}, which counts tenfolds of a positive quantity",
)

private fun sizedIfExact(number: ExactNumber, budget: Budget): Outcome<ExactNumber> =
    if (!number.fromFloat && !budget.number(number.ratio.bitLength)) overBudget(budget) else Outcome.Ok(number)

/** A conversion's exact answer past the number budget, unless the budget latched already. */
private fun overBudget(budget: Budget): Outcome.Refused {
    budget.exhaust(ErrorCode.BUDGET_NUMBER_BITS, numberPastBits(budget.budgets))
    return budget.refused()
}
