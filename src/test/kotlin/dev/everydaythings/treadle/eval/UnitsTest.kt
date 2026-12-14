package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.exportedQuantity
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Value
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Measures and quantities as a host reads them (SPEC §6.2): a quantity's dimension, a derived measure, and a quantity the host makes. */
class UnitsTest {
    @Test
    fun `a derived measure names a dimension, and its units share it`() {
        val evaluation = loadOne("~length: { m: 1, cm: 1/100 }\n~volume: { ml: 1cm³, l: 1000ml }\nv: 2l").assertClean()
        assertEquals(mapOf("length" to 3), assertIs<QuantityValue>(evaluation.field("v")).dimension)
        assertTrue(assertIs<Axis.Measure>(evaluation.declarations["volume"]).isDerived)
    }

    @Test
    fun `quantity and inBaseUnits work on budgets of their own, so a spent load still answers them`() {
        val evaluation = loadOne("big: { for i in 0..50000000 { (\"k\${i}\"): i } }", standardLibrary = true)
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.codes())
        val ninetySeconds = assertIs<QuantityValue>(evaluation.quantity(90L, "s"))
        assertEquals("90000", evaluation.inBaseUnits(ninetySeconds).toString())
    }

    @Test
    fun `a host converts a quantity into a unit of its dimension the load declares, exactly where its number and the sizes are`() {
        val evaluation = loadOne("~rhythm: { whole: 4, quarter: 1 }", standardLibrary = true).assertClean()
        fun into(value: Value, unit: String) = evaluation.inUnit(assertIs<QuantityValue>(value), unit)?.toHost()
        assertEquals(exportedQuantity("3/2", "h"), into(evaluation.quantity(90L, "min"), "h"))
        assertEquals(exportedQuantity("79993432449/5000000000", "kPa"), into(evaluation.quantity(120L, "mmHg"), "kPa"))
        assertEquals(exportedQuantity(68L, "°F"), into(evaluation.quantity(20L, "°C"), "°F"))
        assertEquals(exportedQuantity(0.4166666666666667, "m/s"), into(evaluation.quantity(1.5, "km/h"), "m/s"))
        assertEquals(exportedQuantity(12L, "quarter"), into(evaluation.quantity(3L, "whole"), "quarter"))
        for (unit in listOf("m", "parsec", "km / h")) assertEquals(null, into(evaluation.quantity(1L, "s"), unit), unit)
    }

    @Test
    fun `a host's quantity is exact or a float as its number is, its unit's spelling the whole text, and it meets as a written one does`() {
        val evaluation = loadOne("x: 1", standardLibrary = true)
        assertEquals(exportedQuantity(90L, "km/h"), evaluation.quantity(90L, "km/h").toHost())
        assertEquals(exportedQuantity(BigInteger.TEN.pow(20), "m"), evaluation.quantity(BigInteger.TEN.pow(20), "m").toHost())
        assertEquals(exportedQuantity("1/4", "h"), evaluation.quantity(BigDecimal("0.25"), "h").toHost())
        assertTrue(assertIs<QuantityValue>(evaluation.quantity(1.5, "s")).number.isFloat)
        assertEquals(ErrorCode.UNKNOWN_UNIT, assertIs<Bottom>(evaluation.quantity(1L, "parsecs")).error.code)
        assertEquals(ErrorCode.TYPE_MISMATCH, assertIs<Bottom>(evaluation.quantity(Double.NaN, "s")).error.code)
        for (unit in listOf("s // a comment", "s\n", "km/h//", "s ", "km / h")) {
            val refused = assertIs<Bottom>(evaluation.quantity(1L, unit))
            assertEquals(ErrorCode.UNKNOWN_UNIT, refused.error.code, "a unit's spelling is the whole text: '$unit'")
        }
        fun answered(speed: Value) = loadOne(
            "\$s: { v: ~speed }\nx: \$s.v & 90km/h\ny: \$s.v & 90.5km/h",
            standardLibrary = true,
            options = LoadOptions(constants = mapOf("s" to mapOf("v" to speed))),
        )
        assertEquals(listOf("y: 90.5km/h and 90km/h are different values"), answered(evaluation.quantity(90L, "km/h")).messages())
        assertEquals(listOf("x: 90km/h and 90.5km/h are different values"), answered(evaluation.quantity(90.5, "km/h")).messages())
        val met = evaluation.meet(evaluation.quantity(90L, "km/h"), evaluation.quantity(25L, "m/s"))
        assertEquals(emptyList(), met.errors)
        assertEquals(exportedQuantity(90L, "km/h"), met.value.toHost(), "the left unit is kept")
    }

    @Test
    fun `a quantity in a unit whose size is refused is ⊥ holding the axis's error`() {
        val evaluation = loadOne("~length: { m: 1, bad: \"far\" }\nx: 3bad\ny: 4bad")
        val refused = evaluation.verify().single()
        assertEquals(ErrorCode.BAD_AXIS, refused.code)
        for (name in listOf("x", "y")) assertEquals(refused, assertIs<Bottom>(evaluation.field(name)).error, name)
    }

    @Test
    fun `a host's exact number is held to the number budget of the load that reads it`() {
        val tiny = BigDecimal("1E-2000")
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(loadOne("x: 1", standardLibrary = true).quantity(tiny, "s")).error.code)
        val generous = loadOne("x: 1", standardLibrary = true, options = LoadOptions(budgets = Budgets.GENEROUS))
        assertIs<QuantityValue>(generous.quantity(tiny, "s"))
    }
}
