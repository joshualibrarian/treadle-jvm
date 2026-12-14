package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.loadedClean
import dev.everydaythings.treadle.ok
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.Value
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** `ln`, `log10` and `exp` (SPEC §5.4): fdlibm's doubles, whatever the JDK's `Math` would give. */
class MathTest {
    private fun result(primitive: MathBuiltIn.Primitive, argument: Value): Double = primitive.apply(argument).ok().value

    private fun refusal(primitive: MathBuiltIn.Primitive, argument: Value): Outcome.Refused =
        assertIs<Outcome.Refused>(primitive.apply(argument))

    @Test
    fun `each answers fdlibm's double, to the last bit`() {
        assertEquals(2.7182818284590455, result(MathBuiltIn.Primitive.EXP, NumberValue.integer(1)), "one ulp above the double nearest e")
        assertEquals(0.6931471805599453, result(MathBuiltIn.Primitive.LN, NumberValue.integer(2)))
        assertEquals(0.0007101743888425491, result(MathBuiltIn.Primitive.EXP, NumberValue.float(-7.25)))
        assertEquals(18.63140176616802, result(MathBuiltIn.Primitive.LN, NumberValue.integer(123456789)))
        assertEquals(-0.4771212547196625, result(MathBuiltIn.Primitive.LOG10, NumberValue.rational(BigInteger.ONE, BigInteger.valueOf(3))))
        assertEquals(0.0, result(MathBuiltIn.Primitive.EXP, NumberValue.integer(-1000)))
        assertEquals(3.0, result(MathBuiltIn.Primitive.LOG10, NumberValue.integer(1000)))
    }

    @Test
    fun `what has no double is refused, as is a logarithm of what is not positive`() {
        assertEquals(
            Outcome.Refused(ErrorCode.OUT_OF_RANGE, "`math.exp(1000)` is past what a double holds"),
            refusal(MathBuiltIn.Primitive.EXP, NumberValue.integer(1000)),
        )
        assertEquals(
            Outcome.Refused(ErrorCode.OUT_OF_RANGE, "`math.ln` takes a positive number, not 0"),
            refusal(MathBuiltIn.Primitive.LN, NumberValue.integer(0)),
        )
        assertEquals(
            Outcome.Refused(ErrorCode.OUT_OF_RANGE, "`math.log10` takes a positive number, not -1.0"),
            refusal(MathBuiltIn.Primitive.LOG10, NumberValue.float(-1.0)),
        )
        assertEquals(
            Outcome.Refused(
                ErrorCode.TYPE_MISMATCH,
                "`math.ln` takes a number, and 1.0W is a quantity — take its ratio to a unit, as in `math.ln(1.0W / 1W)`",
            ),
            refusal(MathBuiltIn.Primitive.LN, loadedClean("x: 1.0W").field("x")),
        )
    }

    @Test
    fun `the built-ins of one argument are ln, log10, exp and exact, in that order`() {
        assertEquals(listOf("ln", "log10", "exp", "exact"), MathBuiltIn.ALL.filterIsInstance<MathBuiltIn.OfOne>().map { it.label })
    }
}
