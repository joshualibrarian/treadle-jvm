package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.HostFunction
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.clipped
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.mostDigits
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.syntax.BuiltIn
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.Hosted
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.withArticle
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.util.IdentityHashMap
import java.util.function.Supplier
import kotlin.math.abs

/** Plain JVM data as a treadle value; data with no meaning, that holds itself or a host's ⊥ is ⊥, named by its path (SPEC §12.6). */
internal class Importer(
    private val host: HostCalls = HostCalls(),
    private val budgets: Budgets = Budgets.DEFAULT,
    /** Where the datum is, `$site` for a constant: a field or an item refused in it is named by its path from here. */
    private val path: String = "",
) {
    /** The host objects on the path being converted. */
    private val within: MutableSet<Any> = identitySet()

    /** Each host container and value converted, once however many paths reach it (SPEC §11, §12.6). */
    private val converted = IdentityHashMap<Any, Value>()

    /** A level of `depth` for each container entered: data nested past it is the depth budget's ⊥ (SPEC §11). */
    private val levels = Budget(budgets)

    /** [value] as a treadle value: ⊥ as a whole where it nests past the depth budget or holds a number past the number budget. */
    fun convert(value: Any?): Value = convert(value) { path }.let { converted -> if (levels.isExhausted) levels.bottom() else converted }

    /** [value], at the path [at] writes, written only where something in it is refused. */
    private fun convert(value: Any?, at: () -> String): Value = when (value) {
        null -> NullValue(Span.SYNTHETIC)
        is Value -> held(value, at)
        is Boolean -> BooleanValue(value)
        is CharSequence -> value.toString().let { text ->
            // A string treadle cannot write is no treadle string (SPEC §2.5, §12.6).
            if (text.hasLoneSurrogate()) {
                refuse(
                    at,
                    "the host's string holds a lone surrogate, which no treadle text can write",
                )
            } else {
                StringValue(text)
            }
        }
        is Byte, is Short, is Int, is Long -> sized(NumberValue.integer((value as Number).toLong()))
        is BigInteger -> sized(NumberValue.integer(value))
        is BigDecimal -> exact(value)
        is Ratio -> sized(NumberValue.exactly(value))
        // No value is ever an infinity or a NaN (SPEC §5.3).
        is Double, is Float -> (value as Number).toDouble().let {
            if (it.isFinite()) {
                NumberValue.float(it)
            } else {
                refuse(at, "the host's answer $value is not finite, and treadle has no infinity or NaN")
            }
        }
        is Instant -> instant(value, at)
        is Lazy<*> -> convert(host.read(value) { value.value }, at)
        is Supplier<*> -> convert(host.read(value) { value.get() }, at)
        // Any arguments until a contract says how many (SPEC §10.3).
        is HostFunction -> FunctionValue(
            emptyList(),
            body = BuiltIn("host", Span.SYNTHETIC),
            scope = Scope.EMPTY,
            host = Hosted(value, { arguments -> host.ask(value, arguments) }),
        )
        is Map<*, *> -> nested(value, at) { struct(value, at) }
        // A list's positions are its meaning, so only an ordered sequence is one: a `List`, or an array of any kind (SPEC §2.4, §12.6).
        is List<*> -> list(value, value, at)
        is Array<*> -> list(value, value.asList(), at)
        is IntArray -> list(value, value.asList(), at)
        is LongArray -> list(value, value.asList(), at)
        is DoubleArray -> list(value, value.asList(), at)
        is FloatArray -> list(value, value.asList(), at)
        is ShortArray -> list(value, value.asList(), at)
        is ByteArray -> list(value, value.asList(), at)
        is BooleanArray -> list(value, value.asList(), at)
        is CharArray -> list(value, value.asList(), at)
        else -> refuse(at, "the host's answer, ${hostKind(value)}, has no treadle meaning")
    }

    /** A host value that has no treadle meaning, as a message names it: a set by its kind, anything else by its class. */
    private fun hostKind(value: Any): String =
        if (value is Set<*>) "a set" else withArticle(value.javaClass.simpleName.ifEmpty { "object" })

    /** The [items] of [container], a list or an array, as a list. */
    private fun list(container: Any, items: List<*>, at: () -> String): Value =
        nested(container, at) { ListValue(items.mapIndexed { index, item -> field(item) { itemPath(at(), index) } }) }

    /** A treadle value the host built or another load gave, as this reading holds it: a ⊥ the host made, named by its path from here. */
    private fun held(value: Value, at: () -> String): Value = when {
        value is Bottom -> heldBottom(value, at)
        // Another load's value, whose ⊥s it said (SPEC §12.6).
        value.span.isWritten -> value
        value is StructValue -> nested(value, at) {
            value.copy(fields = value.fields.mapValues { (key, field) -> field.copy(thunk = held(field.thunk) { pathJoin(at(), key) }) })
        }
        value is ListValue -> nested(value, at) {
            value.copy(itemThunks = value.itemThunks.mapIndexed { index, item -> held(item) { itemPath(at(), index) } })
        }
        else -> value
    }

    /** [thunk]'s value as [held] holds it: now where it is read already, else when it is read. */
    private fun held(thunk: Thunk, at: () -> String): Thunk = if (thunk.isForced) {
        Thunk.of(held(thunk.force(), at))
    } else {
        Thunk.lazy { Importer(host, budgets, at()).convert(thunk.force()) }
    }

    /** A ⊥ in what the host hands over: one the host made said where read, led by its path; one a load's text writes, as it is. */
    private fun heldBottom(bottom: Bottom, at: () -> String): Value {
        val error = bottom.error
        // A number past the number budget stops the load or run that reads it, as one its text writes does (SPEC §11, §12.6).
        if (error.code.isBudget) {
            levels.exhaust(error.code, error.message)
            return levels.bottom()
        }
        if (bottom.span.isWritten) return bottom
        return refuse(at, bottom.reason ?: error.message, error.code)
    }

    /** A map's entries as fields; a key that is no string has no treadle meaning (SPEC §12.6). */
    private fun struct(map: Map<*, *>, at: () -> String): Value {
        val fields = LinkedHashMap<String, Binding>(map.size)
        for ((key, item) in map) {
            if (key !is String) return refuse(at, "the host's answer, a Map, holds a key that is not a string")
            fields[key] = Binding(field(item) { pathJoin(at(), key) })
        }
        return StructValue(fields)
    }

    /** A field or an item at [at]: converted now, or, for a [Lazy] or a [Supplier], when it is read. */
    private fun field(value: Any?, at: () -> String): Thunk = when (value) {
        is Lazy<*>, is Supplier<*> -> Thunk.lazy { Importer(host, budgets, at()).convert(value) }
        else -> Thunk.of(convert(value, at))
    }

    /** [container] built once however many paths reach it; one on its own path holds itself (SPEC §11, §12.6). */
    private fun nested(container: Any, at: () -> String, build: () -> Value): Value {
        converted[container]?.let { return it }
        if (!within.add(container)) return refuse(at, "the host's answer contains itself")
        try {
            return (if (levels.enterDepth()) build() else levels.bottom()).also { converted[container] = it }
        } finally {
            levels.exitDepth()
            within.remove(container)
        }
    }

    /** Sized by its digits before it is built, then by its bits, against the number budget of the load or run that reads it. */
    private fun exact(decimal: BigDecimal): Value {
        val digits = decimal.precision().toLong() + abs(decimal.scale().toLong())
        if (digits > budgets.mostDigits) return pastNumberBits(clipped(decimal.toString()))
        val number = if (decimal.scale() <= 0) {
            NumberValue.integer(decimal.toBigIntegerExact())
        } else {
            NumberValue.rational(decimal.unscaledValue(), BigInteger.TEN.pow(decimal.scale()))
        }
        return sized(number)
    }

    /** An exact [number] held to the number budget, as one a document writes is (SPEC §11, §12.6). */
    private fun sized(number: NumberValue): Value {
        val exact = number.exact ?: return number
        val most = budgets.numberBits
        return if (exact.numerator.bitLength() <= most &&
            exact.denominator.bitLength() <= most
        ) {
            number
        } else {
            pastNumberBits(valueText(number))
        }
    }

    /** A number past the number budget, which stops the load or run that reads it (SPEC §11, §12.6). */
    private fun pastNumberBits(number: String): Value {
        levels.exhaust(
            ErrorCode.BUDGET_NUMBER_BITS,
            "the host's number $number is past the number budget of ${grouped(budgets.numberBits)} bits",
        )
        return levels.bottom()
    }

    /** Whole milliseconds, as treadle counts an instant (SPEC §8.3). */
    private fun instant(instant: Instant, at: () -> String): Value {
        if (instant.nano % NANOS_PER_MILLI != 0) {
            val millis = BigDecimal.valueOf(instant.epochSecond).scaleByPowerOfTen(3) + BigDecimal.valueOf(instant.nano.toLong(), 6)
            return refuse(
                at,
                "the host's instant, ${millis.stripTrailingZeros().toPlainString()} ms, is not a whole number of milliseconds",
            )
        }
        val epochMillis = try {
            instant.toEpochMilli()
        } catch (_: ArithmeticException) {
            null
        }
        val written = epochMillis?.let { "$it ms" } ?: instant
        return when (val made = InstantValue.of(epochMillis, Span.SYNTHETIC, "the host's instant, $written,")) {
            is Bottom -> refuse(at, made.error.message, made.error.code)
            else -> made
        }
    }

    /** ⊥ saying [why] the datum at [at] has no value, of it and led by its path, which a reading of it from elsewhere leads with its own. */
    private fun refuse(at: () -> String, why: String, code: ErrorCode = ErrorCode.TYPE_MISMATCH): Value =
        Bottom(TreadleError(code, why, Span.SYNTHETIC).of(at()), reason = why)
}

private const val NANOS_PER_MILLI = 1_000_000

/** Whether it holds a surrogate unpaired, which no treadle string holds. */
private fun String.hasLoneSurrogate(): Boolean {
    var index = 0
    while (index < length) {
        val char = this[index]
        when {
            char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate() -> index += 2
            char.isSurrogate() -> return true
            else -> index++
        }
    }
    return false
}
