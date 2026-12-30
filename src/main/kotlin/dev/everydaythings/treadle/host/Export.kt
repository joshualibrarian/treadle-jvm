package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ExportOptions
import dev.everydaythings.treadle.FormulaAt
import dev.everydaythings.treadle.onHostThread
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.Containment
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.Judgements
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.alreadySaid
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.armedFields
import dev.everydaythings.treadle.value.canonicalText
import dev.everydaythings.treadle.value.chosen
import dev.everydaythings.treadle.value.givesItself
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.orderRefusal
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.resolveDefault
import java.time.Instant
import java.util.AbstractMap.SimpleImmutableEntry
import java.util.IdentityHashMap

/** What a host's export functions answered, in order, so an export retried on a wide stack asks each once, on the host's thread. */
internal class HostAnswers {
    private val answers = arrayListOf<Any?>()
    private var next = 0

    fun rewind() {
        next = 0
    }

    fun <T> answer(ask: () -> T): T {
        @Suppress("UNCHECKED_CAST")
        if (next < answers.size) return answers[next++] as T
        return onHostThread(ask).also {
            answers.add(it)
            next++
        }
    }
}

/** [value] as plain JVM data, host functions answered through [answers], [ExportOptions.OMIT] past [most] values (SPEC §12.1). */
internal fun exported(
    value: Value,
    options: ExportOptions,
    answers: HostAnswers = HostAnswers(),
    read: ((FormulaValue) -> Value)? = null,
    most: Long = Long.MAX_VALUE,
): Any? {
    answers.rewind()
    val exported = ExportWalk(DataSink(options, answers), read).export(value)
    return if (exported.size > most) ExportOptions.OMIT else exported.data
}

/** [value] as a host function's argument: as exported, but an instant as the JVM's own, charged to [budget] (SPEC §11, §12.6). */
internal fun asArgument(value: Value, budget: Budget, read: (FormulaValue) -> Value): Crossing? {
    val exported = ExportWalk(DataSink(ExportOptions(), HostAnswers(), instantsAsJava = true), read).export(value, fixed = true)
    return if (budget.step(exported.size)) Crossing(exported.data) else null
}

/** Whether [value] crosses to a host as data, a formula in it read at the run (SPEC §10.2, §12.6). */
internal fun crosses(value: Value): Boolean = ExportWalk(SizeSink(), read = null).export(value, fixed = true).size > 0

/** [value] as plain data, and how many values it holds, each once for every path that reaches it; null where nothing crosses. */
internal fun exportedSized(value: Value): Pair<Any?, Long>? =
    ExportWalk(DataSink(ExportOptions(), HostAnswers()), read = null).export(value).takeUnless { it.data === ExportOptions.OMIT }
        ?.let { it.data to it.size }

/** Every formula export reaches in [value], each once, at the first path in field order that reaches it: what a host runs (SPEC §10.4). */
internal fun formulasIn(value: Value): List<FormulaAt> {
    val sink = FormulaSink()
    ExportWalk(sink, read = null, readsUnread = false).export(value)
    return sink.found
}

/** Charges [budget] what exporting [value] costs, annotations included, each scalar and container once per path (SPEC §11). */
internal fun chargeExport(value: Value, budget: Budget) {
    if (budget.isExhausted) return
    budget.step(ExportWalk(SizeSink(annotationsUnder = "@"), read = null, readsUnread = false).export(value).size)
}

/** What a container exported to, and how many scalars and containers that holds, each once per path reaching it. */
private class Exported(val data: Any?, val size: Long)

private val NOTHING = Exported(ExportOptions.OMIT, 0)

/** What an export makes of the values that cross: the host's data, or only how many there are. */
private interface ExportSink {
    /** The key a container's annotations cross under, where the host asks for them. */
    val annotationsUnder: String?

    fun number(value: NumberValue): Any?

    fun quantity(value: QuantityValue): Any?

    fun instant(value: InstantValue): Any?

    /** [value], reached at the path [at] gives. */
    fun formula(value: FormulaValue, at: () -> List<Any>): Any?

    fun keyed(container: KeyedValue, entries: List<Map.Entry<String, Any?>>): Any?

    fun list(items: List<Any?>): Any?
}

/** The host's data, written through the host's functions in [options] where it gave them. */
private class DataSink(
    private val options: ExportOptions,
    private val answers: HostAnswers,
    /** An instant crosses as a host's `Instant`, as a host's function takes one. */
    private val instantsAsJava: Boolean = false,
) : ExportSink {
    override val annotationsUnder: String? get() = options.annotationsUnder

    /** Through the host's [ExportOptions.exact] where it gave one, otherwise exact at the boundary, never wrapped. */
    override fun number(value: NumberValue): Any? {
        val asExact = options.exact
        val ratio = value.exact
        if (asExact == null || ratio == null) return value.exportNumber()
        return answers.answer { asExact.export(ratio.numerator, ratio.denominator) }
    }

    override fun quantity(value: QuantityValue): Any? {
        val asQuantity = options.quantity ?: return mapOf("value" to number(value.number), "unit" to value.unit)
        return answers.answer { asQuantity.export(value, value.powers) }
    }

    override fun instant(value: InstantValue): Any? {
        if (instantsAsJava) return Instant.ofEpochMilli(value.epochMillis)
        val asInstant = options.instant ?: return value.epochMillis
        return answers.answer { asInstant.export(value.epochMillis) }
    }

    override fun formula(value: FormulaValue, at: () -> List<Any>): Any? {
        val asFormula = options.formula ?: return ExportOptions.OMIT
        return answers.answer { asFormula.export(value) }
    }

    override fun keyed(container: KeyedValue, entries: List<Map.Entry<String, Any?>>): Any? {
        val asSequence = options.sequence
        if (container is SequenceValue && asSequence != null) return answers.answer { asSequence.export(entries) }
        return entries.associateTo(LinkedHashMap(entries.size)) { it.key to it.value }
    }

    override fun list(items: List<Any?>): Any? = items
}

/** Only how much crosses, annotations too where [annotationsUnder] asks: a formula counts as the host's function would write it. */
private open class SizeSink(override val annotationsUnder: String? = null) : ExportSink {
    override fun number(value: NumberValue): Any? = Unit

    override fun quantity(value: QuantityValue): Any? = Unit

    override fun instant(value: InstantValue): Any? = Unit

    override fun formula(value: FormulaValue, at: () -> List<Any>): Any? = Unit

    override fun keyed(container: KeyedValue, entries: List<Map.Entry<String, Any?>>): Any? = Unit

    override fun list(items: List<Any?>): Any? = Unit
}

/** The formulas that cross, each once, at the first path that reaches it. */
private class FormulaSink : SizeSink() {
    private val seen: MutableSet<FormulaValue> = identitySet()
    val found = arrayListOf<FormulaAt>()

    override fun formula(value: FormulaValue, at: () -> List<Any>): Any? {
        if (seen.add(value)) found += FormulaAt(at(), value)
        return super.formula(value, at)
    }
}

/** What crosses, each container walked once for each way it is reached, however many paths share it; a worklist (SPEC §11). */
private class ExportWalk(
    private val sink: ExportSink,
    private val read: ((FormulaValue) -> Value)?,
    /** Whether a field or an item not read yet is read to cross: a charge counts what is read, a host's lazy data unread (SPEC §10.3). */
    private val readsUnread: Boolean = true,
) {
    /** What each container exported to, by how it was reached, where nothing below it was cut short by a value holding itself. */
    private val done = hashMapOf<Reached, Exported>()

    /** The containers on the walk's path, which a value that holds itself meets again. */
    private val onPath: MutableSet<Value> = identitySet()

    /** Whether the walk met a container on its own path below the one it is in, which makes what that one exports depend on the path. */
    private var cut = false

    /** A claim on a containment ring is ⊥, the whole ring, and crosses as nothing (SPEC §3.2). */
    private val containment = Containment { true }

    private val giving = Judgements<Unit>(onCycle = true)

    /** What [root] crosses as; [fixed], read as a claim reads what its shape fixes, which crosses as the claim's own (SPEC §12.1). */
    fun export(root: Value, fixed: Boolean = false): Exported {
        val open = ArrayDeque<Opened>()
        var exported = start(Next(root, kept = true, fixed = fixed), open)
        while (true) {
            val container = open.lastOrNull() ?: return checkNotNull(exported)
            exported?.let(container::take)
            val next = container.next()
            if (next != null) {
                exported = start(next, open)
                continue
            }
            open.removeLast()
            exported = container.finish()
            onPath.remove(container.reached.value)
            if (!cut) done[container.reached] = exported
            cut = cut || container.outer
        }
    }

    /** What [next] exports to where that is known now; null where it opened a container, whose contents the walk crosses next. */
    private fun start(next: Next, open: ArrayDeque<Opened>): Exported? {
        var value = next.value
        while (true) {
            value = when (value) {
                // What a formula or a disjunction comes to is what crosses.
                is FormulaValue -> read?.invoke(value) ?: return crossed(sink.formula(value) { open.map { it.step } })
                is DisjunctionValue -> value.takeIf { containment.ringOf(it) == null }?.chosen ?: return NOTHING
                else -> break
            }
        }
        return when (value) {
            is NumberValue -> crossed(sink.number(value))
            is StringValue -> crossed(value.value)
            is BooleanValue -> crossed(value.value)
            is NullValue -> crossed(null)
            is InstantValue -> crossed(sink.instant(value))
            is TaggedValue -> crossed(value.text)
            is QuantityValue -> crossed(sink.quantity(value))
            is PatternValue -> if (value.isDatum) crossed(value.pattern.source) else NOTHING
            is AxisKeyValue -> crossed(value.key)
            is ListValue -> opened(Reached(value, next.kept, next.fixed), open) { reached, outer -> OpenedList(reached, outer, value) }
            is KeyedValue -> opened(Reached(value, next.kept, next.fixed), open) { reached, outer -> OpenedKeyed(reached, outer, value) }
            is Top, is Awaiting, is Bottom, is TypeValue, is TagTypeValue, is RangeValue, is MeasureValue, is AxisKeysValue,
            is ConjunctionValue, is FunctionValue, is FormulaValue, is DisjunctionValue,
            -> NOTHING
        }
    }

    private fun crossed(data: Any?): Exported = if (data === ExportOptions.OMIT) NOTHING else Exported(data, 1)

    /** [reached]'s container as it crossed before, as nothing where it holds itself; else opened on [open] as [opening] makes it. */
    private inline fun opened(reached: Reached, open: ArrayDeque<Opened>, opening: (Reached, outer: Boolean) -> Opened): Exported? {
        val container = reached.value
        done[reached]?.let { return it }
        // A shape's container crosses only as data fixed for a claim (SPEC §12.1); a sequence its order refuses is ⊥ (SPEC §3.3).
        if (container.role == Role.VOCABULARY && !reached.fixed || (container as? SequenceValue)?.orderRefusal != null) return NOTHING
        if (containment.ringOf(container) != null) return NOTHING
        if (container in onPath) {
            cut = true
            return NOTHING
        }
        val outer = cut
        cut = false
        onPath += container
        open.addLast(opening(reached, outer))
        return null
    }

    /** A value to cross: [kept], the root or a list's item, which emptiness does not leave out; [fixed], in a container a shape fixed. */
    private class Next(val value: Value, val kept: Boolean, val fixed: Boolean)

    /** A value as export reached it: [kept] and [fixed] as [Next] has them, the value by identity. */
    private class Reached(val value: Value, val kept: Boolean, val fixed: Boolean) {
        override fun equals(other: Any?): Boolean = other is Reached && other.value === value && other.kept == kept && other.fixed == fixed

        override fun hashCode(): Int = (System.identityHashCode(value) * 31 + kept.hashCode()) * 31 + fixed.hashCode()
    }

    /** A container being crossed: what it holds still to cross, and what it crosses as once all of it has. */
    private abstract class Opened(val reached: Reached, val outer: Boolean) {
        protected var size = 1L

        /** The key or index of what it holds that crosses now. */
        var step: Any = ""
            protected set

        abstract fun next(): Next?

        abstract fun take(exported: Exported)

        abstract fun finish(): Exported

        protected fun counted(exported: Exported) {
            size = if (size > MOST_SIZE - exported.size) MOST_SIZE else size + exported.size
        }
    }

    /** A list one of whose items cannot cross is left out whole, a hole would shift the rest; each item is read (SPEC §7.2, §12.1). */
    private inner class OpenedList(reached: Reached, outer: Boolean, list: ListValue) : Opened(reached, outer) {
        private val items = list.itemThunks.withIndex().filter { readsUnread || it.value.isForced }.iterator()
        private val crossed = arrayListOf<Any?>()
        private var leftOut = false

        override fun next(): Next? {
            if (!items.hasNext()) return null
            val (index, item) = items.next()
            step = index
            return Next(item.force(), kept = true, fixed = reached.fixed)
        }

        override fun take(exported: Exported) {
            if (exported.data === ExportOptions.OMIT) leftOut = true
            crossed += exported.data
            counted(exported)
        }

        override fun finish(): Exported = if (leftOut) NOTHING else Exported(sink.list(crossed), size)
    }

    /** A struct's or a sequence's crossing fields in order, then its annotations where the host asks for them; nothing where none cross. */
    private inner class OpenedKeyed(reached: Reached, outer: Boolean, private val container: KeyedValue) : Opened(reached, outer) {
        private val fields = container.fields.entries.iterator()
        private val crossed = ArrayList<Map.Entry<String, Any?>>(container.fields.size)
        private val annotations = LinkedHashMap<String, Any?>()
        private var key = ""
        private var unfilled = false
        private var leftOut = false
        private var annotating: Iterator<Map.Entry<String, Binding>>? = null
        private var empty = false
        private val armed by lazy { container.armedFields }

        override fun next(): Next? {
            annotating?.let { return nextAnnotation(it) }
            for ((name, field) in fields) {
                if (!readsUnread && !field.thunk.isForced) continue
                val fixedHere = container.role == Role.VOCABULARY || reached.fixed
                // A field a shape leaves ⊥ or unanswered leaves out the container it fixes, which is no datum (SPEC §12.1).
                if (fixedHere && (field.isRequired || name in armed) && field.thunk.force().let { it.alreadySaid || !it.answers }) {
                    empty = true
                    return null
                }
                // In a shape's container, a field holding no answer is what the shape describes, and stays behind (SPEC §12.1).
                if (fixedHere && !field.thunk.force().answers) continue
                if ((reached.fixed || field.isUnfilled) && givesItself(field.thunk.force(), giving)) continue
                // A field no shape admits is ⊥ (SPEC §4.2, §12.1).
                if (container.role == Role.CLAIM && field.refusal != null) {
                    if (!field.isUnfilled) leftOut = true
                    continue
                }
                key = name
                step = name
                unfilled = field.isUnfilled
                return fieldToCross(field)
            }
            if (!reached.kept && leftOut && crossed.isEmpty()) {
                empty = true
                return null
            }
            if (sink.annotationsUnder == null) return null
            return nextAnnotation(container.annotations.entries.iterator().also { annotating = it })
        }

        /** A container a shape gave a claim crosses as the claim's own, its default taken, though key rules judged it (SPEC §3.4, §4.3). */
        private fun fieldToCross(field: Binding): Next {
            val value = field.thunk.force()
            val given = (value as? DisjunctionValue)?.chosen ?: value
            val judged = given is KeyedValue && given.role == Role.CLAIM
            val shapeGave = !reached.fixed && field.isUnfilled &&
                (judged || given.role == Role.VOCABULARY && given.answers && (given is KeyedValue || given is ListValue))
            return Next(value, kept = false, fixed = reached.fixed || shapeGave)
        }

        private fun nextAnnotation(remaining: Iterator<Map.Entry<String, Binding>>): Next? {
            if (!remaining.hasNext()) return null
            val (name, annotation) = remaining.next()
            key = name
            return Next(annotation.thunk.force(), kept = false, fixed = false)
        }

        override fun take(exported: Exported) {
            counted(exported)
            when {
                annotating != null -> if (exported.data !== ExportOptions.OMIT) annotations[key] = exported.data
                exported.data !== ExportOptions.OMIT -> crossed += SimpleImmutableEntry(key, exported.data)
                !unfilled -> leftOut = true
            }
        }

        override fun finish(): Exported {
            if (empty) return NOTHING
            val under = sink.annotationsUnder
            if (under == null || annotations.isEmpty()) return Exported(sink.keyed(container, crossed), size)
            // The annotations take the place of a field of their key, a struct's or a sequence's alike.
            val annotated = SimpleImmutableEntry<String, Any?>(under, annotations)
            val at = crossed.indexOfFirst { it.key == under }
            val entries = if (at < 0) crossed + annotated else crossed.toMutableList().also { it[at] = annotated }
            return Exported(sink.keyed(container, entries), size)
        }
    }
}

/** A size past any budget, where counting stops. */
private const val MOST_SIZE = Long.MAX_VALUE / 2

/** The host's view (SPEC §12.1): an integer as a `Long` or a `BigInteger`, never wrapped; a rational as `n/d`; a float. */
internal fun NumberValue.exportNumber(): Any {
    val ratio = exact ?: return value
    if (!ratio.isInteger) return canonicalText(this)
    return ratio.numerator.let { if (it.bitLength() < 64) it.toLong() else it }
}

/** [value] with every default taken (SPEC §3.4), at every depth of what has been read; a container met again inside itself, as it is. */
internal fun defaultsTaken(value: Value): Value = DefaultsTaken().of(value)

/** Each container's defaults taken once, however many paths reach it (SPEC §11). */
private class DefaultsTaken {
    /** What each container came to, where nothing below it was met again inside itself. */
    private val done = IdentityHashMap<Value, Value>()
    private val onPath: MutableSet<Value> = identitySet()

    /** Whether a container below the one being taken was met on its own path, which makes what that one comes to depend on the path. */
    private var cut = false

    fun of(value: Value): Value {
        val taken = resolveDefault(value)
        if (taken !is KeyedValue && taken !is ListValue) return taken
        done[taken]?.let { return it }
        if (!onPath.add(taken)) {
            cut = true
            return taken
        }
        val outer = cut
        cut = false
        val result = try {
            when (taken) {
                is StructValue -> fieldsTaken(taken.fields)?.let { taken.copy(fields = it) } ?: taken
                is SequenceValue -> fieldsTaken(taken.fields)?.let { taken.copy(fields = it) } ?: taken
                is ListValue -> taken.itemThunks.map(::takenIn).takeIf { it != taken.itemThunks }?.let { taken.copy(itemThunks = it) }
                    ?: taken
                else -> taken
            }
        } finally {
            onPath.remove(taken)
        }
        if (!cut) done[taken] = result
        cut = cut || outer
        return result
    }

    /** What [thunk] holds with its defaults taken, where it has been read; [thunk] itself where that changes nothing. */
    private fun takenIn(thunk: Thunk): Thunk {
        if (!thunk.isForced) return thunk
        val held = thunk.force()
        return of(held).let { if (it === held) thunk else Thunk.of(it) }
    }

    /** [fields] with their defaults taken; null where that changes none. */
    private fun fieldsTaken(fields: Map<String, Binding>): Map<String, Binding>? {
        val read = fields.mapValuesTo(LinkedHashMap(fields.size)) { (_, field) ->
            takenIn(field.thunk).let { if (it === field.thunk) field else field.copy(thunk = it) }
        }
        return read.takeIf { read.any { (key, field) -> field !== fields[key] } }
    }
}
