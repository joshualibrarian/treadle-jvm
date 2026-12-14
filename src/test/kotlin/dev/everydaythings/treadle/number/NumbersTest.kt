package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.ok
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.canonicalText
import dev.everydaythings.treadle.value.readerText
import org.junit.jupiter.api.Nested
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import kotlin.random.Random
import kotlin.random.asJavaRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The number tower (SPEC §5): exact numbers and floats, the one rounding between them, and how a number is spelled. */
class NumbersTest {
    private fun integer(value: Long) = NumberValue.integer(value)

    private fun rational(numerator: Long, denominator: Long) =
        NumberValue.rational(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator))

    private fun float(value: Double) = NumberValue.float(value)

    /** The nearest double by a much longer road: 1100 digits, then one parse. */
    private fun reference(numerator: BigInteger, denominator: BigInteger): Double =
        BigDecimal(numerator).divide(BigDecimal(denominator), MathContext(1100, RoundingMode.HALF_EVEN)).toDouble()

    private fun randomInteger(random: Random, maxBits: Int): BigInteger = BigInteger(random.nextInt(1, maxBits), random.asJavaRandom())

    @Nested
    inner class Rounding {
        @Test
        fun `a ratio becomes the nearest double, rounded once`() {
            val random = Random(1729)
            repeat(5000) {
                val numerator = randomInteger(random, 200).let { if (random.nextBoolean()) it.negate() else it }
                val denominator = randomInteger(random, 200).add(BigInteger.ONE)
                assertEquals(reference(numerator, denominator), nearestDouble(numerator, denominator), "$numerator/$denominator")
            }
        }

        @Test
        fun `ties go to even, the subnormals and the edges of the range round, and past it is infinity`() {
            val twoTo53 = BigInteger.TWO.pow(53)
            assertEquals(twoTo53.toDouble(), nearestDouble(twoTo53 + BigInteger.ONE, BigInteger.ONE))
            assertEquals((twoTo53 + BigInteger.valueOf(4)).toDouble(), nearestDouble(twoTo53 + BigInteger.valueOf(3), BigInteger.ONE))
            assertEquals(Double.MIN_VALUE, nearestDouble(BigInteger.ONE, BigInteger.TWO.pow(1074)))
            assertEquals(0.0, nearestDouble(BigInteger.ONE, BigInteger.TWO.pow(1075)), "a tie with zero goes to the even zero")
            assertEquals(Double.MIN_VALUE, nearestDouble(BigInteger.valueOf(3), BigInteger.TWO.pow(1076)))
            assertEquals(Double.POSITIVE_INFINITY, nearestDouble(BigInteger.TEN.pow(309), BigInteger.ONE))
            assertEquals(Double.MAX_VALUE, nearestDouble(BigDecimal(Double.MAX_VALUE).toBigIntegerExact(), BigInteger.ONE))
        }

        @Test
        fun `a double is exactly a ratio, and comes back from it`() {
            val random = Random(42)
            val doubles = List(5000) { Double.fromBits(random.nextLong()) }.filter { it.isFinite() } +
                listOf(0.1, 1.3, -2.5, Double.MIN_VALUE, Double.MAX_VALUE, 1e-310)
            for (value in doubles) {
                val ratio = exactRatioOf(value)
                assertEquals(0, BigDecimal(value).compareTo(BigDecimal(ratio.numerator).divide(BigDecimal(ratio.denominator))), "$value")
                assertEquals(value, nearestDouble(ratio))
            }
        }

        @Test
        fun `an integer's double is its nearest, however many bits it has`() {
            val random = Random(7)
            repeat(2000) {
                val value = randomInteger(random, 1100).let { if (random.nextBoolean()) it.negate() else it }
                assertEquals(nearestDouble(value, BigInteger.ONE), NumberValue.integer(value).value, "$value")
            }
        }
    }

    @Nested
    inner class Values {
        @Test
        fun `a ratio is in lowest terms, its sign on the numerator`() {
            val ratio = Ratio.of(BigInteger.valueOf(6), BigInteger.valueOf(-4))
            assertEquals(BigInteger.valueOf(-3), ratio.numerator)
            assertEquals(BigInteger.TWO, ratio.denominator)
            assertEquals(Ratio.ZERO, Ratio.of(BigInteger.ZERO, BigInteger.valueOf(-7)))
        }

        @Test
        fun `a ratio has no zero denominator`() {
            assertFailsWith<IllegalArgumentException> { Ratio.of(BigInteger.ONE, BigInteger.ZERO) }
        }

        @Test
        fun `no float is an infinity or a NaN`() {
            assertFailsWith<IllegalArgumentException> { float(Double.POSITIVE_INFINITY) }
            assertFailsWith<IllegalArgumentException> { float(Double.NaN) }
        }

        @Test
        fun `a float has no negative zero`() {
            assertEquals(0.0.toRawBits(), float(-0.0).value.toRawBits())
            assertEquals(0.0.toRawBits(), (-float(0.0)).value.toRawBits())
        }

        @Test
        fun `an exact number past a double keeps its ratio, its double an infinity`() {
            val huge = NumberValue.integer(BigInteger.TWO.pow(2000))
            assertTrue(huge.isExact)
            assertEquals(Double.POSITIVE_INFINITY, huge.value)
        }
    }

    @Nested
    inner class Arithmetic {
        @Test
        fun `two exact operands stay exact, and a float makes a float`() {
            assertEquals(Ratio.of(BigInteger.valueOf(3), BigInteger.TWO), integer(1).plus(rational(1, 2)).ok().exact)
            val mixed = integer(1).plus(float(0.5)).ok()
            assertNull(mixed.exact)
            assertEquals(1.5, mixed.value)
        }

        @Test
        fun `a float result past a double is refused rather than made an infinity`() {
            assertEquals(PAST_A_DOUBLE, float(1e308).times(float(10.0)))
            assertEquals(PAST_A_DOUBLE, float(1.0).divide(float(Double.MIN_VALUE)))
        }

        @Test
        fun `division by zero is refused, exact or float`() {
            assertEquals(DIVISION_BY_ZERO, integer(1).divide(integer(0)))
            assertEquals(DIVISION_BY_ZERO, float(1.0).divide(float(0.0)))
            assertEquals(DIVISION_BY_ZERO, integer(1).remainder(rational(0, 3)))
        }

        @Test
        fun `a remainder takes the sign of the left operand`() {
            assertEquals(integer(-1), integer(-7).remainder(integer(2)).ok())
            assertEquals(integer(1), integer(7).remainder(integer(-2)).ok())
            assertEquals(rational(-1, 6), rational(-1, 2).remainder(rational(1, 3)).ok())
            assertEquals(-1.5, float(-7.5).remainder(float(2.0)).ok().value)
        }

        @Test
        fun `a whole power of an exact base is exact, and any other power is fdlibm's float`() {
            assertEquals(rational(1, 4), integer(2).power(integer(-2), Budget()).ok())
            assertEquals(StrictMath.pow(2.0, 0.5), integer(2).power(rational(1, 2), Budget()).ok().value)
        }

        @Test
        fun `a power past the number budget is refused before it is built`() {
            val budget = Budget(Budgets.DEFAULT.withNumberBits(64))
            val refused = assertIs<Outcome.Refused>(integer(3).power(integer(1_000_000_000), budget))
            assertEquals(ErrorCode.BUDGET_NUMBER_BITS, refused.code)
            assertTrue(budget.isExhausted)
        }

        @Test
        fun `numbers compare across the tower, exact ones without rounding`() {
            val pastTwoTo53 = NumberValue.integer(BigInteger.TWO.pow(53) + BigInteger.ONE)
            assertTrue(pastTwoTo53 > NumberValue.integer(BigInteger.TWO.pow(53)))
            assertTrue(numbersEqual(integer(1), float(1.0)))
            assertTrue(numbersEqual(rational(1, 2), float(0.5)))
        }

        @Test
        fun `an exact number too small for a double is zero beside a float, never below it`() {
            val tiny = NumberValue.exactly(-Ratio.of(BigInteger.ONE, BigInteger.TWO.pow(1080)))
            assertEquals(0.0.toRawBits(), tiny.value.toRawBits())
            assertEquals(0, tiny.compareTo(float(0.0)))
            assertEquals(0, float(0.0).compareTo(tiny))
        }
    }

    @Nested
    inner class ExactNumbers {
        @Test
        fun `a float that goes into an exact computation makes its answer a float`() {
            val third = ExactNumber(Ratio.of(BigInteger.ONE, BigInteger.valueOf(3)), fromFloat = false)
            val product = third * float(3.0).toExact()
            assertTrue(product.fromFloat)
            assertEquals(1.0, product.toNumber().ok().value)
            assertEquals(rational(1, 1), (third * integer(3).toExact()).toNumber().ok())
        }

        @Test
        fun `only a float's answer past a double is refused when it is rounded`() {
            val past = Ratio.of(BigInteger.TEN.pow(400))
            assertEquals(PAST_A_DOUBLE, ExactNumber(past, fromFloat = true).toNumber())
            assertEquals(Double.POSITIVE_INFINITY, ExactNumber(past, fromFloat = false).toNumber().ok().value)
        }
    }

    @Nested
    inner class Spelling {
        @Test
        fun `a float's canonical spelling is its shortest digits laid out plainly, always with its point`() {
            assertEquals("10000000000000000000000.0", canonicalText(float(1e22)))
            assertEquals("100000000000000000000000.0", canonicalText(float(1e23)))
            assertEquals("282879384806159000.0", canonicalText(float(2.82879384806159E17)))
            assertEquals("0.30000000000000004", canonicalText(float(0.1 + 0.2)))
            assertEquals("0.0", canonicalText(float(-0.0)))
            assertEquals("0.000001", canonicalText(float(1e-6)))
            assertEquals("0.${"0".repeat(323)}5", canonicalText(float(Double.MIN_VALUE)), "one digit where one reads back")
            assertEquals("0.${"0".repeat(322)}1", canonicalText(float(2 * Double.MIN_VALUE)))
        }

        @Test
        fun `an exact number's canonical spelling is its integer or its lowest terms`() {
            assertEquals("9223372036854775808", canonicalText(NumberValue.integer(BigInteger.valueOf(Long.MAX_VALUE) + BigInteger.ONE)))
            assertEquals("5/2", canonicalText(rational(10, 4)))
            assertEquals("-1/3", canonicalText(rational(1, -3)))
        }

        @Test
        fun `interpolation writes a whole float without its point`() {
            assertEquals("1405", readerText(float(1405.0)))
            assertEquals("0.5", readerText(float(0.5)))
            assertEquals("7/2", readerText(rational(7, 2)))
        }
    }
}
