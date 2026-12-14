package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.ok
import dev.everydaythings.treadle.value.Decade
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitPart
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Unit conversion (SPEC §6.2): exact within a dimension, rounded once, and a float anywhere makes a float. */
class ConversionTest {
    private val metre = UnitDeclaration("m", "length", mapOf("length" to 1), NumberValue.integer(1))
    private val kilometre = UnitDeclaration("km", "length", mapOf("length" to 1), NumberValue.integer(1000))
    private val foot = UnitDeclaration("ft", "length", mapOf("length" to 1), NumberValue.float(0.3048))
    private val kelvin = UnitDeclaration("K", "temperature", mapOf("temperature" to 1), NumberValue.integer(1))
    private val celsius =
        UnitDeclaration("°C", "temperature", mapOf("temperature" to 1), NumberValue.integer(1), zero = rational(27315, 100))
    private val watt = UnitDeclaration("W", "power", mapOf("power" to 1), NumberValue.integer(1))
    private val decibel = UnitDeclaration("dB", "gain", mapOf("gain" to 1), NumberValue.integer(1))
    private val decibelWatt = UnitDeclaration(
        "dBW",
        "power",
        mapOf("power" to 1),
        NumberValue.integer(1),
        decade = Decade(NumberValue.integer(10), listOf(UnitPart(decibel, 1))),
    )

    private fun rational(numerator: Long, denominator: Long = 1) =
        NumberValue.rational(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator))

    private fun quantity(number: NumberValue, unit: UnitDeclaration) = QuantityValue(number, listOf(UnitPart(unit, 1)))

    private fun quantity(number: Long, unit: UnitDeclaration) = quantity(NumberValue.integer(number), unit)

    private fun exactNumber(numerator: Long, denominator: Long = 1) =
        ExactNumber(Ratio.of(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator)), fromFloat = false)

    private fun converted(quantity: QuantityValue, into: UnitDeclaration, budget: Budget = Budget()): ExactNumber =
        convert(quantity, listOf(UnitPart(into, 1)), budget).ok()

    @Test
    fun `a conversion is exact while every number in it is`() {
        assertEquals(exactNumber(5000), converted(quantity(5, kilometre), metre))
        assertEquals(exactNumber(1, 2), converted(quantity(500, metre), kilometre))
    }

    @Test
    fun `a float anywhere in a conversion makes its answer a float, rounded once`() {
        val inKilometres = converted(quantity(1000, foot), kilometre)
        assertTrue(inKilometres.fromFloat)
        assertEquals(0.3048, inKilometres.toNumber().ok().value)
    }

    @Test
    fun `a point converts from its zero`() {
        assertEquals(exactNumber(29315, 100), converted(quantity(20, celsius), kelvin))
        assertEquals(exactNumber(29315, 100), magnitude(quantity(20, celsius), Budget()))
        assertEquals(exactNumber(5), difference(quantity(25, celsius), quantity(20, celsius), Budget()).ok())
    }

    @Test
    fun `a level is its reference times ten to the power of its decades`() {
        assertEquals(exactNumber(0), converted(quantity(1, watt), decibelWatt))
        assertTrue(sameQuantity(quantity(10, decibelWatt), quantity(10, watt), Budget()).ok())
    }

    @Test
    fun `a quantity that is not positive lies no number of tenfolds above a reference`() {
        val refused = assertIs<Outcome.Refused>(convert(quantity(0, watt), listOf(UnitPart(decibelWatt, 1)), Budget()))
        assertEquals(ErrorCode.OUT_OF_RANGE, refused.code)
        assertTrue("tenfolds" in refused.message)
    }

    @Test
    fun `quantities compare in the base, whatever unit each is in`() {
        assertTrue(compareQuantities(quantity(1, kilometre), quantity(999, metre), Budget()).ok() > 0)
        assertEquals(0, compareQuantities(quantity(1, kilometre), quantity(NumberValue.float(1000.0), metre), Budget()).ok())
    }

    @Test
    fun `quantities meet only alike in exactness and equal in the base`() {
        assertTrue(sameQuantity(quantity(1, kilometre), quantity(1000, metre), Budget()).ok())
        assertFalse(sameQuantity(quantity(1, kilometre), quantity(NumberValue.float(1000.0), metre), Budget()).ok())
    }

    @Test
    fun `an exact answer past the number budget is refused`() {
        val budget = Budget(Budgets.DEFAULT.withNumberBits(16))
        val refused = assertIs<Outcome.Refused>(convert(quantity(1_000_000, kilometre), listOf(UnitPart(metre, 1)), budget))
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, refused.code)
    }

    @Test
    fun `a product of units puts the right operand's number in the left's units`() {
        val product = multiplyUnits(listOf(UnitPart(kilometre, 1)), listOf(UnitPart(metre, 1)), Budget()).ok()
        assertEquals(listOf(UnitPart(kilometre, 2)), product.units)
        assertEquals(exactNumber(1, 2), NumberValue.integer(500).rescaled(product.factor))
    }

    @Test
    fun `a unit's size to a power is refused before it is built where it is past the budget`() {
        // 3^2500 to the 4000th would be 15.8 million bits.
        val huge = UnitDeclaration("vv", "length", mapOf("length" to 1), NumberValue.integer(BigInteger.valueOf(3).pow(2500)))
        val raised = listOf(UnitPart(huge, 4000))
        for (outcome in listOf(scaleOf(raised, Budget()), multiplyUnits(listOf(UnitPart(metre, 4000)), raised, Budget()))) {
            assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Outcome.Refused>(outcome).code)
        }
        val compared =
            compareQuantities(
                QuantityValue(NumberValue.integer(1), raised),
                QuantityValue(NumberValue.integer(1), listOf(UnitPart(metre, 4000))),
                Budget(),
            )
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Outcome.Refused>(compared).code)
    }

    @Test
    fun `a whole power of ten within the budget is built exactly`() {
        // 10^1233 has 4,096 bits: the budget's last.
        assertEquals(1, compareQuantities(quantity(12330, decibelWatt), quantity(1, watt), Budget()).ok())
    }

    @Test
    fun `a float size of exactly one makes the number a float`() {
        val oneFloat = UnitDeclaration("b", "length", mapOf("length" to 1), NumberValue.float(1.0))
        val product = multiplyUnits(listOf(UnitPart(metre, 1)), listOf(UnitPart(oneFloat, 1)), Budget()).ok()
        assertTrue(NumberValue.integer(3).rescaled(product.factor).fromFloat)
        assertFalse(NumberValue.integer(3).rescaled(ExactNumber.ONE).fromFloat)
    }
}
