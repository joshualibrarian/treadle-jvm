package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.number.Fdlibm
import dev.everydaythings.treadle.number.exactRatioOf
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.BuiltIn
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.refused
import dev.everydaythings.treadle.value.valueText

/** A built-in member of the standard library's `math` struct (SPEC §5.3, §5.4, §7.5, §12.5), which a document calls as any function. */
internal sealed interface MathBuiltIn {
    val label: String
    val parameters: List<String>
    val doc: String

    /** A built-in applied to one argument, as it is: `math.exact` and the primitives. */
    sealed interface OfOne : MathBuiltIn

    /** `ln`, `log10` and `exp` (SPEC §5.4): fdlibm's doubles, of a number's nearest double. */
    enum class Primitive(
        override val label: String,
        override val doc: String,
        private val logarithm: Boolean,
        private val compute: (Double) -> Double,
    ) : OfOne {
        LN("ln", "The natural logarithm of x: a float, fdlibm's (SPEC §5.4).", logarithm = true, Fdlibm::ln),
        LOG10("log10", "The logarithm of x in base ten: a float, fdlibm's (SPEC §5.4).", logarithm = true, Fdlibm::log10),
        EXP("exp", "e raised to the power x: a float, fdlibm's (SPEC §5.4).", logarithm = false, Fdlibm::exp),
        ;

        override val parameters: List<String> get() = listOf("x")

        /** Of [argument]; a quantity is refused, since its ratio to a unit is the number. */
        fun apply(argument: Value): Outcome<NumberValue> {
            val name = quoted("math.$label")
            if (argument is QuantityValue) {
                val ratio = "math.$label(${valueText(argument)} / 1${argument.unit})"
                return Outcome.Refused(
                    ErrorCode.TYPE_MISMATCH,
                    "$name takes a number, and ${valueText(argument)} is a quantity — " +
                        "take its ratio to a unit, as in ${quoted(ratio)}",
                )
            }
            if (argument !is NumberValue) {
                return Outcome.Refused(
                    ErrorCode.TYPE_MISMATCH,
                    "$name takes a number, not ${valueText(argument)}",
                )
            }
            val written = quoted("math.$label(${valueText(argument)})")
            // An exact number past a double reads as infinity, and a non-finite result is no value (SPEC §5.3).
            if (!argument.value.isFinite()) {
                return Outcome.Refused(ErrorCode.OUT_OF_RANGE, "$written: its argument is past what a double holds")
            }
            if (logarithm && !(argument.value > 0)) {
                // A positive exact number too small for a double converts to 0.0 (SPEC §5.4).
                val converts = (argument.exact?.signum ?: 0) > 0
                val why = if (converts) "and ${valueText(argument)} converts to 0.0" else "not ${valueText(argument)}"
                return Outcome.Refused(ErrorCode.OUT_OF_RANGE, "$name takes a positive number, $why")
            }
            val result = compute(argument.value)
            if (!result.isFinite()) return Outcome.Refused(ErrorCode.OUT_OF_RANGE, "$written is past what a double holds")
            return Outcome.Ok(NumberValue.float(result))
        }
    }

    /** `math.exact` (SPEC §5.3): a float as the exact number it is, which every finite double is; an exact number as it is. */
    data object Exact : OfOne {
        override val label: String = "exact"
        override val parameters: List<String> = listOf("x")
        override val doc: String =
            "x as the exact number it is: a float to the ratio it holds, an exact number itself, a quantity in its unit (SPEC §5.3)."

        /** Of [argument], at [span] in [role]; a ratio past `numberBits` exhausts [budget] (SPEC §11). */
        fun apply(argument: Value, budget: Budget, span: Span, role: Role): Outcome<Value> {
            val number = (argument as? QuantityValue)?.number ?: argument as? NumberValue
                ?: return Outcome.Refused(
                    ErrorCode.TYPE_MISMATCH,
                    "${quoted("math.$label")} takes a number or a quantity, not ${valueText(argument)}",
                )
            val ratio = number.exact ?: exactRatioOf(number.value)
            if (!budget.number(ratio.bitLength)) return budget.refused()
            val exact = NumberValue.exactly(ratio, span, role)
            return Outcome.Ok(if (argument is QuantityValue) argument.copy(number = exact, span = span, role = role) else exact)
        }
    }

    /** `math.sum` and `math.fold` (SPEC §7.5): built in, since no function a document writes reads a list of any length. */
    enum class Iterating(override val label: String, override val parameters: List<String>, override val doc: String) : MathBuiltIn {
        SUM("sum", listOf("elements"), "The elements added left to right, from the first; 0 for none (SPEC §7.5)."),
        FOLD(
            "fold",
            listOf("elements", "start", "step"),
            "start carried through step(carried, element) for each element in order (SPEC §7.5).",
        ),
    }

    companion object {
        val ALL: List<MathBuiltIn> = Primitive.entries + Exact + Iterating.entries

        /** The built-in a [BuiltIn] body names. */
        fun named(label: String): MathBuiltIn = ALL.first { it.label == label }
    }
}

/** [document], the standard library's `math` fragment, with the built-ins in its `math` struct, written where it opens. */
internal fun withMathBuiltIns(document: Document): Document = document.copy(
    entries = document.entries.map { entry ->
        val struct = (entry as? Field)?.value as? StructLiteral
        val key = (entry as? Field)?.key as? NameKey
        if (struct == null || key == null || key.name != "math" || key.isDefinition) {
            entry
        } else {
            entry.copy(
                value = struct.copy(
                    // Declared by the `math` struct as a whole, which writes no text of their own.
                    entries = struct.entries + MathBuiltIn.ALL.map { builtIn(it, struct.span) },
                ),
            )
        }
    },
)

private fun builtIn(builtIn: MathBuiltIn, declared: Span): Field {
    val parameters = builtIn.parameters.map { FunctionLiteral.Parameter(it, declared) }
    return Field(
        key = NameKey(builtIn.label, isDefinition = false, span = declared),
        value = FunctionLiteral(builtIn.label, parameters, BuiltIn(builtIn.label, declared), declared),
        isAnnotation = false,
        optionalSpan = null,
        isEdit = false,
        docs = listOf(builtIn.doc),
        span = declared,
    )
}
