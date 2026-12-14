package dev.everydaythings.treadle.number

import java.math.BigInteger

/** An exact number in lowest terms, its sign on the numerator (SPEC §5.1). */
public class Ratio internal constructor(public val numerator: BigInteger, public val denominator: BigInteger) {
    init {
        require(denominator.signum() > 0) { "a ratio's denominator is positive" }
    }

    internal val isInteger: Boolean get() = denominator == BigInteger.ONE

    internal val signum: Int get() = numerator.signum()

    /** The bit length of its larger term, what a budget measures an exact number by. */
    internal val bitLength: Int get() = maxOf(numerator.abs().bitLength(), denominator.bitLength())

    internal operator fun plus(other: Ratio): Ratio =
        of(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)

    internal operator fun minus(other: Ratio): Ratio =
        of(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)

    internal operator fun times(other: Ratio): Ratio = of(numerator * other.numerator, denominator * other.denominator)

    internal operator fun div(other: Ratio): Ratio = of(numerator * other.denominator, denominator * other.numerator)

    internal operator fun unaryMinus(): Ratio = Ratio(numerator.negate(), denominator)

    internal operator fun compareTo(other: Ratio): Int = (numerator * other.denominator).compareTo(other.numerator * denominator)

    /** Raised to a whole [power], built in full: a caller sizes it against the budget first. */
    internal fun pow(power: Int): Ratio {
        val magnitude = Math.absExact(power)
        val top = numerator.pow(magnitude)
        val bottom = denominator.pow(magnitude)
        return when {
            power >= 0 -> Ratio(top, bottom)
            top.signum() < 0 -> Ratio(bottom.negate(), top.negate())
            else -> Ratio(bottom, top)
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || other is Ratio && numerator == other.numerator && denominator == other.denominator

    override fun hashCode(): Int = 31 * numerator.hashCode() + denominator.hashCode()

    /** Its canonical text, `n/d`, or the integer it is (SPEC §5.2). */
    override fun toString(): String = if (isInteger) numerator.toString() else "$numerator/$denominator"

    internal companion object {
        val ZERO: Ratio = Ratio(BigInteger.ZERO, BigInteger.ONE)
        val ONE: Ratio = Ratio(BigInteger.ONE, BigInteger.ONE)

        fun of(integer: BigInteger): Ratio = Ratio(integer, BigInteger.ONE)

        /** [numerator] over [denominator], in lowest terms. */
        fun of(numerator: BigInteger, denominator: BigInteger): Ratio {
            require(denominator.signum() != 0) { "a ratio's denominator is not zero" }
            val sign = denominator.signum()
            val divisor = numerator.gcd(denominator)
            return Ratio(numerator / divisor * sign.toBigInteger(), denominator.abs() / divisor)
        }
    }
}

internal fun nearestDouble(ratio: Ratio): Double = nearestDouble(ratio.numerator, ratio.denominator)

/** The double nearest `numerator / denominator`, ties to even, rounded once (SPEC §6.2); never a negative zero (SPEC §5.3). */
internal fun nearestDouble(numerator: BigInteger, denominator: BigInteger): Double {
    if (numerator.signum() == 0) return 0.0
    val magnitude = numerator.abs()
    val negative = numerator.signum() < 0
    // Dividing two doubles is correctly rounded only while both are exact (< 2^53).
    if (magnitude.bitLength() <= 53 && denominator.bitLength() <= 53) {
        val quotient = magnitude.toDouble() / denominator.toDouble()
        return if (negative) -quotient else quotient
    }
    val guess = magnitude.bitLength() - denominator.bitLength()
    val atLeastGuess = if (guess >= 0) magnitude >= denominator.shiftLeft(guess) else magnitude.shiftLeft(-guess) >= denominator
    val exponent = if (atLeastGuess) guess else guess - 1
    if (exponent > 1023) return if (negative) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
    // 53 significant bits for a normal double, the subnormals' fixed 2^-1074 below them.
    val quantum = maxOf(exponent - 52, -1074)
    val dividend = if (quantum <= 0) magnitude.shiftLeft(-quantum) else magnitude
    val divisor = if (quantum <= 0) denominator else denominator.shiftLeft(quantum)
    val (whole, rest) = dividend.divideAndRemainder(divisor)
    val half = rest.shiftLeft(1).compareTo(divisor)
    val mantissa = if (half > 0 || (half == 0 && whole.testBit(0))) whole.add(BigInteger.ONE) else whole
    val rounded = Math.scalb(mantissa.toDouble(), quantum)
    return if (negative && rounded != 0.0) -rounded else rounded
}
