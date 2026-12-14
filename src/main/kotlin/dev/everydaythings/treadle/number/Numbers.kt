package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.map
import dev.everydaythings.treadle.value.refused
import dev.everydaythings.treadle.value.valueText
import java.math.BigDecimal
import java.math.BigInteger

internal val DIVISION_BY_ZERO: Outcome.Refused = Outcome.Refused(ErrorCode.OUT_OF_RANGE, "division by zero")

/** A float result no double holds: no value is ever an infinity or a NaN (SPEC §5.3). */
internal val PAST_A_DOUBLE: Outcome.Refused =
    Outcome.Refused(ErrorCode.OUT_OF_RANGE, "this float is past what a double holds, and treadle has no infinity or NaN")

internal fun floatOf(value: Double): Outcome<NumberValue> = if (value.isFinite()) Outcome.Ok(NumberValue.float(value)) else PAST_A_DOUBLE

/** Two doubles in order as IEEE orders them, so `-0.0` and `0.0` are equal (SPEC §5.3). */
internal fun compareDoubles(left: Double, right: Double): Int = when {
    left < right -> -1
    left > right -> 1
    else -> 0
}

/** A finite double's exact value. */
internal fun exactRatioOf(value: Double): Ratio {
    if (value == 0.0) return Ratio.ZERO
    val bits = value.toRawBits()
    val biasedExponent = ((bits ushr 52) and 0x7FF).toInt()
    val fraction = bits and 0xFFFFFFFFFFFFFL
    val mantissa = if (biasedExponent == 0) fraction else fraction or (1L shl 52)
    val exponent = if (biasedExponent == 0) -1074 else biasedExponent - 1075
    val signed = BigInteger.valueOf(if (value < 0) -mantissa else mantissa)
    return if (exponent >= 0) Ratio.of(signed.shiftLeft(exponent)) else Ratio.of(signed, BigInteger.ONE.shiftLeft(-exponent))
}

/** Its exact value, a float's flagged as from a float (SPEC §6.2). */
internal fun NumberValue.toExact(): ExactNumber = ExactNumber(exact ?: exactRatioOf(value), fromFloat = exact == null)

/** The whole number this is, `2` and `2.0` alike; null for a fraction. */
internal val NumberValue.whole: BigInteger?
    get() {
        val ratio = exact ?: return value.takeIf { it == Math.floor(it) }?.let { BigDecimal(it).toBigInteger() }
        return ratio.numerator.takeIf { ratio.isInteger }
    }

internal fun NumberValue.plus(other: NumberValue): Outcome<NumberValue> = combined(other.value, other.exact, Ratio::plus, Double::plus)

internal fun NumberValue.plus(other: ExactNumber): Outcome<NumberValue> = combined(other.double, other.exact, Ratio::plus, Double::plus)

internal fun NumberValue.minus(other: NumberValue): Outcome<NumberValue> = combined(other.value, other.exact, Ratio::minus, Double::minus)

internal fun NumberValue.minus(other: ExactNumber): Outcome<NumberValue> = combined(other.double, other.exact, Ratio::minus, Double::minus)

internal fun NumberValue.times(other: NumberValue): Outcome<NumberValue> = combined(other.value, other.exact, Ratio::times, Double::times)

internal fun NumberValue.times(other: ExactNumber): Outcome<NumberValue> = combined(other.double, other.exact, Ratio::times, Double::times)

internal fun NumberValue.divide(other: NumberValue): Outcome<NumberValue> = quotient(other.value, other.exact)

internal fun NumberValue.divide(other: ExactNumber): Outcome<NumberValue> = quotient(other.double, other.exact)

internal fun NumberValue.remainder(other: NumberValue): Outcome<NumberValue> = remainder(other.value, other.exact)

internal fun NumberValue.remainder(other: ExactNumber): Outcome<NumberValue> = remainder(other.double, other.exact)

internal operator fun NumberValue.unaryMinus(): NumberValue = exact?.let { NumberValue.exactly(-it) } ?: NumberValue.float(-value)

/** Exact operands by cross-multiplication, so no precision is lost past 2^53; otherwise as doubles (SPEC §5.3). */
internal operator fun NumberValue.compareTo(other: NumberValue): Int {
    val left = exact
    val right = other.exact
    return if (left != null && right != null) left.compareTo(right) else compareDoubles(value, other.value)
}

internal fun numbersEqual(left: NumberValue, right: NumberValue): Boolean = left.compareTo(right) == 0

/** Two exact operands stay exact; a float makes the result a float. */
private inline fun NumberValue.combined(
    otherValue: Double,
    otherExact: Ratio?,
    exactly: (Ratio, Ratio) -> Ratio,
    inDoubles: (Double, Double) -> Double,
): Outcome<NumberValue> {
    val left = exact
    return if (left != null && otherExact != null) {
        Outcome.Ok(NumberValue.exactly(exactly(left, otherExact)))
    } else {
        floatOf(inDoubles(value, otherValue))
    }
}

private fun NumberValue.quotient(otherValue: Double, otherExact: Ratio?): Outcome<NumberValue> {
    val left = exact
    if (left != null && otherExact != null) {
        return if (otherExact.signum == 0) DIVISION_BY_ZERO else Outcome.Ok(NumberValue.exactly(left / otherExact))
    }
    return if (otherValue == 0.0) DIVISION_BY_ZERO else floatOf(value / otherValue)
}

/** Truncated, `a - b·trunc(a/b)`, the sign of `a`: BigInteger division truncates toward zero (SPEC §5.3). */
private fun NumberValue.remainder(otherValue: Double, otherExact: Ratio?): Outcome<NumberValue> {
    val left = exact
    if (left != null && otherExact != null) {
        if (otherExact.signum == 0) return DIVISION_BY_ZERO
        val truncated = (left.numerator * otherExact.denominator) / (left.denominator * otherExact.numerator)
        val numerator = left.numerator * otherExact.denominator - otherExact.numerator * truncated * left.denominator
        return Outcome.Ok(NumberValue.rational(numerator, left.denominator * otherExact.denominator))
    }
    return if (otherValue == 0.0) DIVISION_BY_ZERO else floatOf(value % otherValue)
}

/** `base ^ exponent` (SPEC §5.3): exact with an exact base and whole exponent, sized before it is built; else fdlibm's `pow`. */
internal fun NumberValue.power(exponent: NumberValue, budget: Budget): Outcome<NumberValue> {
    val base = exact
    val whole = exponent.exact?.takeIf { it.isInteger }?.numerator
    if (base != null && whole != null) {
        if (base.signum == 0) {
            return when (whole.signum()) {
                0 -> Outcome.Ok(NumberValue.integer(1))
                1 -> Outcome.Ok(NumberValue.integer(0))
                else -> Outcome.Refused(ErrorCode.OUT_OF_RANGE, "${valueText(this)} ^ ${valueText(exponent)} divides by zero")
            }
        }
        if (base.isInteger && base.numerator.abs() == BigInteger.ONE) {
            return Outcome.Ok(NumberValue.integer(if (base.signum < 0 && whole.testBit(0)) -1 else 1))
        }
        return base.powWithin(whole, budget).map { NumberValue.exactly(it) }
    }
    val raised = Fdlibm.pow(value, exponent.value)
    return when {
        raised.isNaN() -> Outcome.Refused(ErrorCode.OUT_OF_RANGE, "${valueText(this)} ^ ${valueText(exponent)} has no real value")
        raised.isInfinite() -> Outcome.Refused(
            ErrorCode.OUT_OF_RANGE,
            "${valueText(this)} ^ ${valueText(exponent)} is past what a double holds",
        )
        else -> Outcome.Ok(NumberValue.float(raised))
    }
}

/** Raised to a whole [power] within [budget]: refused unbuilt where even its least size, k(w−1)+1 bits, is past it (SPEC §11). */
internal fun Ratio.powWithin(power: BigInteger, budget: Budget): Outcome<Ratio> {
    val least = power.abs() * (bitLength.toBigInteger() - BigInteger.ONE) + BigInteger.ONE
    if (least > budget.budgets.numberBits.toBigInteger()) {
        budget.number(least.min(Int.MAX_VALUE.toBigInteger()).toInt())
        return budget.refused()
    }
    val raised = pow(power.toInt())
    return if (budget.number(raised.bitLength)) Outcome.Ok(raised) else budget.refused()
}
