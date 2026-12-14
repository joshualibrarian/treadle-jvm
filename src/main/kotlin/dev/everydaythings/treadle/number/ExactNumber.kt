package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.map

/** A number held exactly while a conversion is worked out, and whether a float went into it: only the answer is rounded (SPEC §6.2). */
internal data class ExactNumber(val ratio: Ratio, val fromFloat: Boolean) {
    operator fun plus(other: ExactNumber): ExactNumber = ExactNumber(ratio + other.ratio, fromFloat || other.fromFloat)

    operator fun minus(other: ExactNumber): ExactNumber = ExactNumber(ratio - other.ratio, fromFloat || other.fromFloat)

    operator fun times(other: ExactNumber): ExactNumber = ExactNumber(ratio * other.ratio, fromFloat || other.fromFloat)

    operator fun div(other: ExactNumber): ExactNumber = ExactNumber(ratio / other.ratio, fromFloat || other.fromFloat)

    /** Raised to a whole [power] within [budget] (SPEC §5.3, §11). */
    fun pow(power: Int, budget: Budget): Outcome<ExactNumber> =
        ratio.powWithin(power.toBigInteger(), budget).map { ExactNumber(it, fromFloat) }

    /** The ratio, unless a float went into it. */
    val exact: Ratio? get() = if (fromFloat) null else ratio

    /** As an operand: the nearest double, rounded once, an infinity past a double's range, never a negative zero. */
    val double: Double get() = nearestDouble(ratio)

    /** As a value, rounded once: [PAST_A_DOUBLE] where a float has no double. */
    fun toNumber(): Outcome<NumberValue> = if (fromFloat) floatOf(double) else Outcome.Ok(NumberValue.exactly(ratio))

    companion object {
        val ONE: ExactNumber = ExactNumber(Ratio.ONE, fromFloat = false)
    }
}
