package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.MOST_ARMS
import dev.everydaythings.treadle.clipped
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.patternText
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.taggedText
import dev.everydaythings.treadle.withinHostStack
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs

/** [value] as a message writes it, as treadle writes it; a container described, by its keys where [byKeys]. */
internal fun valueText(value: Value, byKeys: Boolean = false): String = when (value) {
    is NumberValue -> clipped(canonicalText(value))
    is QuantityValue -> clipped(canonicalText(value.number) + value.unit)
    is StringValue -> stringText(value.value)
    is BooleanValue -> value.value.toString()
    is NullValue -> "null"
    is InstantValue -> instantText(value.epochMillis)
    is TaggedValue -> taggedText(value.tag, value.text)
    is TypeValue -> value.type.spelled
    is TagTypeValue -> "#${value.tag}"
    is PatternValue -> patternText(value.pattern.source)
    is MeasureValue -> quoted("~${value.name}")
    is AxisKeyValue -> quoted("~${value.axis}.${keyText(value.key)}")
    is AxisKeysValue -> quoted("~${value.axis}._")
    is Top, is Awaiting -> "_"
    is RangeValue -> "${value.low?.let(::valueText).orEmpty()}..${value.high?.let(::valueText).orEmpty()}"
    is ConjunctionValue -> partsText(value, value.parts, " & ") { valueText(it, byKeys) }
    is DisjunctionValue -> armsText(value, ::readArm) { valueText(it, byKeys) }
    is StructValue -> if (byKeys) keysText(value, "{", "}") else "a struct"
    is SequenceValue -> if (byKeys) keysText(value, "[", "]") else "a sequence"
    is ListValue -> listText(value)
    is FunctionValue -> "a function"
    is FormulaValue -> "a formula"
    is Bottom -> value.toString()
}

/** A list by its fixed items, then its tail: `an empty list`, `a list of 2`, `a list of #string`, `a list of 1, then #int`. */
private fun listText(list: ListValue): String {
    val items = list.itemThunks.size
    val tail = list.tailThunk ?: return if (items == 0) "an empty list" else "a list of ${grouped(items)}"
    // A tail is written as a demand writes it standing alone, and once, whichever copy of its list holds it: where it recurs, `…`.
    return writtenOnce(tail) {
        val value = tail.takeUnless { it.isForcing }?.force()
        val written = value?.takeUnless { it is Bottom }?.let { valueText(it, byKeys = true) } ?: "…"
        when {
            items > 0 -> "a list of ${grouped(items)}, then $written"
            // A tail that admits anything adds nothing to what the list is.
            value is Top -> "a list"
            else -> "a list of $written"
        }
    }
}

/** A conjunction's or a disjunction's [parts], `1 | *2`, each as [written] writes it: at most [MOST_ARMS], then `…`. */
internal fun <T> partsText(value: Value, parts: List<T>, separator: String, written: (T) -> String): String =
    writtenOnce(value) { listed(parts.take(MOST_ARMS + 1).map(written), MOST_ARMS, separator) }

/** An arm's value where it was read, which a message forces never. */
private fun readArm(arm: DisjunctionValue.Arm): Value? = arm.thunk.takeIf { it.isForced }?.force()

/** A disjunction's arms, `1 | *2`, each [read] as [written] writes it, `…` where it is not, containers written alike told apart. */
internal fun armsText(disjunction: DisjunctionValue, read: (DisjunctionValue.Arm) -> Value?, written: (Value) -> String): String =
    armsTexts(listOf(disjunction), read, written).single()

/** Each of [disjunctions]' arms as [armsText] writes them, containers written alike told apart across all of them. */
internal fun armsTexts(
    disjunctions: List<DisjunctionValue>,
    read: (DisjunctionValue.Arm) -> Value?,
    written: (Value) -> String,
): List<String> = writtenOnce(disjunctions.first(), disjunctions.map { "…" }) {
    val shown = disjunctions.map { it.arms.take(MOST_ARMS + 1) }
    val told = toldApart(shown.flatten().map(read), written).iterator()
    disjunctions.mapIndexed { index, disjunction ->
        val texts = shown[index].map { told.next() }
        numberTypeText(disjunction, read, written)
            ?: listed(shown[index].mapIndexed { at, arm -> if (arm.isDefault) "*${texts[at]}" else texts[at] }, MOST_ARMS, " | ")
    }
}

/** Each of [values] as [written] writes it, `…` for none, but containers written alike told apart by the scalars they differ in. */
private fun toldApart(values: List<Value?>, written: (Value) -> String): List<String> {
    val texts = values.map { it?.let(written) ?: "…" }
    return values.mapIndexed { index, value ->
        val alike = values.filterIndexed { at, other -> other is KeyedValue && texts[at] == texts[index] }.filterIsInstance<KeyedValue>()
        if (value !is KeyedValue || alike.size < 2) return@mapIndexed texts[index]
        val telling = knownOf(value.fields).keys.mapNotNull { key ->
            val scalars = alike.map { scalarAt(it, key) ?: return@mapNotNull null }
            val own = scalarAt(value, key) ?: return@mapNotNull null
            (key to own).takeIf { scalars.mapTo(hashSetOf(), ::valueText).size > 1 }
        }
        if (telling.isEmpty()) return@mapIndexed texts[index]
        val told = telling.joinToString(", ") { (key, scalar) -> "${keyText(key)}: ${valueText(scalar)}" }
        val more = if (shownKeyCount(value) > telling.size) ", …" else ""
        val (open, close) = if (value is SequenceValue) "[" to "]" else "{" to "}"
        "$open $told$more $close"
    }
}

/** The scalar [container]'s field [key] holds, where it was read. */
private fun scalarAt(container: KeyedValue, key: String): ScalarValue? =
    knownOf(container.fields)[key]?.thunk?.takeIf { it.isForced }?.force() as? ScalarValue

private val NUMBER_TYPES = setOf(PrimitiveType.INT, PrimitiveType.RATIONAL, PrimitiveType.FLOAT)

/** `#int | #rational | #float`, any order, no arm a default, as `#number`; each met with the same parts, `#number & 0..1` (SPEC §5.1). */
private fun numberTypeText(disjunction: DisjunctionValue, read: (DisjunctionValue.Arm) -> Value?, written: (Value) -> String): String? {
    if (disjunction.arms.size != NUMBER_TYPES.size || disjunction.arms.any { it.isDefault }) return null
    val named = hashSetOf<PrimitiveType>()
    val texts = disjunction.arms.mapTo(hashSetOf()) { arm ->
        val value = read(arm) ?: return null
        val parts = (value as? ConjunctionValue)?.parts ?: listOf(value)
        val type = parts.filterIsInstance<TypeValue>().firstOrNull { it.type in NUMBER_TYPES }
        type?.let { named += it.type }
        parts.joinToString(" & ") { if (it === type) "#number" else written(it) }
    }
    return texts.singleOrNull()?.takeIf { named == NUMBER_TYPES }
}

/** A struct or a sequence by its keys, `{ kind, size }`: at most six, then `…`, which stands for its key rules too; no annotations. */
private fun keysText(container: KeyedValue, open: String, close: String): String {
    val shown = shownKeys(container)
    return if (shown.isEmpty()) "$open$close" else "$open $shown $close"
}

/** Whether a struct or a sequence written by its keys names anything: a field, or a key rule. */
internal val KeyedValue.namesKeys: Boolean get() = shownKeys(this).isNotEmpty()

private fun shownKeys(container: KeyedValue): String =
    listed(shownKeyList(container).map(::keyText), more = container.keyRules.isNotEmpty())

/** The keys a message shows of a container: its fields but those only annotations or malformed entries write. */
private fun shownKeyList(container: KeyedValue): List<String> =
    knownOf(container.fields).filterValues { !it.annotationsOnly && !it.isWrittenOnlyByMalformedEntries }.keys.toList()

private fun shownKeyCount(container: KeyedValue): Int = shownKeyList(container).size + if (container.keyRules.isNotEmpty()) 1 else 0

/** An instant as SPEC §8.3 writes one, in UTC: its fraction only where it has one, a year past 9999 or before 0 signed, of six digits. */
private fun instantText(epochMillis: Long): String {
    val time = Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)
    val year = time.year
    val yearText = if (year in 0..9999) padded(year, 4) else (if (year < 0) "-" else "+") + padded(abs(year), 6)
    val millis = time.nano / 1_000_000
    val fraction = if (millis == 0) "" else "." + padded(millis, 3)
    val date = "${padded(time.monthValue, 2)}-${padded(time.dayOfMonth, 2)}"
    val clock = "${padded(time.hour, 2)}:${padded(time.minute, 2)}:${padded(time.second, 2)}"
    return "instant`$yearText-${date}T$clock${fraction}Z`"
}

/** [number] in ASCII digits, zero-padded to [width]: the same on every host, whatever its locale. */
private fun padded(number: Int, width: Int): String = number.toString().padStart(width, '0')

/** [value] as a message writes it, `…` where it recurs inside itself; nested past this thread's stack, on a wider one (SPEC §11). */
internal fun writtenOnce(value: Any, write: () -> String): String = writtenOnce(value, "…", write)

/** What [write] makes of [value], [reentered] where it recurs inside itself; nested past this thread's stack, on a wider one (SPEC §11). */
private fun <T> writtenOnce(value: Any, reentered: T, write: () -> T): T = if (Walk.here().writing.isEmpty()) {
    withinHostStack({ writtenOnceHere(value, reentered, write) }, overflowed = { reentered })
} else {
    writtenOnceHere(value, reentered, write)
}

/** What [write] makes of [value] on this thread, [reentered] where this thread is writing [value] already. */
private inline fun <T> writtenOnceHere(value: Any, reentered: T, write: () -> T): T {
    val writing = Walk.here().writing
    if (writing.putIfAbsent(value, writing.size) != null) return reentered
    try {
        return write()
    } finally {
        writing.remove(value)
    }
}

/** A number as a document spells it (SPEC §5.2): `n/d` in lowest terms, `n` for an integer, a float with its point. */
internal fun canonicalText(number: NumberValue): String {
    val ratio = number.exact ?: return floatText(number.value)
    return if (ratio.isInteger) ratio.numerator.toString() else "${ratio.numerator}/${ratio.denominator}"
}

/** A number as interpolation writes it: text is not a literal, so a whole float reads `1405`, not `1405.0`. */
internal fun readerText(number: NumberValue): String =
    if (number.isExact) canonicalText(number) else floatText(number.value).removeSuffix(".0")

/** The shortest digits that read back as [value], laid out plainly: treadle has no exponent notation. */
private fun floatText(value: Double): String {
    val plain = shortestDecimal(value).toPlainString()
    return if ('.' in plain) plain else "$plain.0"
}

/** `Double.toString`'s digits, which write at least two where one would do, as `4.9E-324` for `5E-324`; then the one digit that does. */
private fun shortestDecimal(value: Double): BigDecimal {
    val written = BigDecimal(value.toString()).stripTrailingZeros()
    if (written.precision() != 2) return written
    return listOf(RoundingMode.DOWN, RoundingMode.UP)
        .map { written.round(MathContext(1, it)) }
        .filter { it.toDouble() == value }
        .minByOrNull { (it - written).abs() }
        ?: written
}
