package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.identitySet
import java.util.BitSet
import java.util.IdentityHashMap

/** A longer string argument keys a call by its identity. */
private const val LONGEST_STRING_KEY = 64

/** The most values one run keeps, and the most the runs of a load keep in common, at once. */
private const val MOST_KEPT_BY_A_RUN = 1 shl 16
private const val MOST_KEPT_BY_A_LOAD = 1 shl 14

/** The steps a value must have cost to be worth keeping. */
private const val WORTH_KEEPING = 16L

/** What may be kept: a scalar, which holds nothing still to be computed. */
private val Value.isKept: Boolean
    get() = this is NumberValue || this is QuantityValue || this is StringValue || this is BooleanValue ||
        this is NullValue || this is InstantValue || this is TaggedValue || this is AxisKeyValue

private val Value.isScalarKey: Boolean get() = isKept && (this !is StringValue || value.length <= LONGEST_STRING_KEY)

/** A value kept, with the function bodies computing it [entered], and the steps it [cost], those of what it read included. */
internal class Kept(val value: Value, val entered: BitSet, val readsTheRun: Boolean, val cost: Long)

/** Values kept by what computed them and a key, at most [most] at once: past it, the cheaper half is forgotten, the costliest kept longest. */
private class KeptValues(private val most: Int) {
    private val kept = IdentityHashMap<Value, HashMap<String, Kept>>()

    /** Each value kept, in the order it was kept, and what it cost. */
    private var keptInOrder = arrayListOf<KeptAt>()

    private class KeptAt(val what: Value, val key: String, val cost: Long)

    fun keptOf(what: Value): Map<String, Kept>? = kept[what]

    fun keep(what: Value, key: String, value: Kept): MutableMap<String, Kept> {
        if (keptInOrder.size >= most) forgetTheCheaperHalf()
        val into = kept.getOrPut(what) { hashMapOf() }
        if (key !in into) keptInOrder += KeptAt(what, key, value.cost)
        into[key] = value
        return into
    }

    /** The earlier kept goes first between two that cost the same. */
    private fun forgetTheCheaperHalf() {
        val forgotten = keptInOrder.sortedBy { it.cost }.take(keptInOrder.size / 2).toCollection(identitySet())
        for (entry in forgotten) kept[entry.what]?.remove(entry.key)
        keptInOrder = keptInOrder.filterTo(arrayListOf()) { it !in forgotten }
    }
}

/** What the runs of one load keep in common: each call that read nothing of its run, and the bit of each function body. */
internal class LoadMemory {
    private val bits = IdentityHashMap<Any, Int>()
    private val kept = KeptValues(MOST_KEPT_BY_A_LOAD)

    /** The bit of [body], a function's body: what computing it again would re-enter. */
    fun bitOf(body: Any): Int = bits.getOrPut(body) { bits.size }

    fun keptOf(what: Value): Map<String, Kept>? = kept.keptOf(what)

    fun keep(what: Value, key: String, value: Kept): MutableMap<String, Kept> = kept.keep(what, key, value)
}

/** A function or formula being computed, and what its computation has done so far. */
private class Computing {
    lateinit var what: Value
    var arguments: List<Value> = emptyList()
    var vocabulary = false
    var key: String? = null

    /** Its body's bit, cleared at its end; -1 for a formula, or where an outer computation of it holds the bit. */
    var bit = -1
    val entered = BitSet()
    var readsTheRun = false
    var local = false
    var stepsBefore = 0L
    var saved = 0L
    var saidBefore = 0
}

/** What one run keeps of what it computes: a formula's value, and a call's by its arguments (SPEC §11). */
internal class RunMemory(
    private val load: LoadMemory,
    private val budget: Budget,
    private val errors: Errors,
    /** The run's answers, as its scopes bind them. */
    answers: Collection<Thunk>,
) {
    private val answers: Set<Thunk> = identitySet<Thunk>().apply { addAll(answers) }
    private val kept = KeptValues(MOST_KEPT_BY_A_RUN)
    private val madeHere = identitySet<FunctionValue>()
    private val computing = arrayListOf<Computing>()
    private var depth = 0
    private val identities = IdentityHashMap<Value, Int>()

    /** The bits of what is being computed. */
    private val active = BitSet()

    /** Each value kept, by the map and key it is kept under, so an attempt cut short keeps nothing (SPEC §11). */
    private val journal = arrayListOf<Pair<MutableMap<String, Kept>, String>>()

    /** What was kept of [what] for [arguments], else null, the function [body] entered until [end]; a formula enters none (SPEC §10.4). */
    fun begin(what: Value, body: Any? = null, arguments: List<Value> = emptyList(), role: Role = Role.CLAIM): Value? {
        val local = what in madeHere
        val shared = if (local) null else load.keptOf(what)
        val own = kept.keptOf(what)
        var key: String? = null
        if (shared != null || own != null) {
            key = keyOf(arguments, role == Role.VOCABULARY)
            val found = shared?.get(key) ?: own?.get(key)
            if (found != null && !found.entered.intersects(active)) {
                if (depth > 0) {
                    val outer = computing[depth - 1]
                    outer.entered.or(found.entered)
                    outer.saved += found.cost
                    if (found.readsTheRun) outer.readsTheRun = true
                }
                return found.value
            }
        }
        val bit = body?.let(load::bitOf) ?: -1
        val nested = bit >= 0 && active[bit]
        if (bit >= 0) active.set(bit)
        val frame = computing.getOrNull(depth) ?: Computing().also(computing::add)
        depth++
        frame.what = what
        frame.arguments = arguments
        frame.vocabulary = role == Role.VOCABULARY
        frame.key = key
        frame.bit = if (nested) -1 else bit
        frame.entered.clear()
        if (bit >= 0) frame.entered.set(bit)
        frame.readsTheRun = what is FormulaValue
        frame.local = local
        frame.stepsBefore = budget.stepsTaken
        frame.saved = 0
        frame.saidBefore = errors.said
        return null
    }

    /** Ends what [begin] began: [value] kept where a scalar computed saying nothing and applying nothing the run made, and no argument. */
    fun end(value: Value?) {
        val done = computing[--depth]
        if (done.bit >= 0) active.clear(done.bit)
        val cost = budget.stepsTaken - done.stepsBefore + done.saved
        if (depth > 0) {
            val outer = computing[depth - 1]
            outer.entered.or(done.entered)
            outer.saved += done.saved
            if (done.readsTheRun) outer.readsTheRun = true
            if (done.local) outer.local = true
        }
        if (value == null || done.local || cost < WORTH_KEEPING || !value.isKept) return
        if (errors.said != done.saidBefore || budget.isExhausted) return
        var shared = !done.readsTheRun
        for (argument in done.arguments) {
            if (argument === value || (argument.span.isWritten && argument.span == value.span)) return
            if (!argument.isScalarKey) shared = false
        }
        val keeping = Kept(value, done.entered.clone() as BitSet, done.readsTheRun, cost)
        val key = done.key ?: keyOf(done.arguments, done.vocabulary)
        val into = if (shared) load.keep(done.what, key, keeping) else kept.keep(done.what, key, keeping)
        journal += into to key
    }

    /** What is being computed reads [thunk], which may be one of the run's answers. */
    fun reads(thunk: Thunk) {
        if (thunk in answers) readsTheRun()
    }

    /** What is being computed reads an oracle, answered or not. */
    fun readsTheRun() {
        if (depth > 0) computing[depth - 1].readsTheRun = true
    }

    /** A function this run made, which only this run can apply, so nothing that applies it is kept. */
    fun madeAtRun(function: FunctionValue) {
        madeHere += function
    }

    /** How much this run has kept, to come back to with [rollback]. */
    fun mark(): Int = journal.size

    /** Forgets all kept since [mark], and all being computed: an attempt cut short by the host's stack keeps nothing. */
    fun rollback(mark: Int) {
        while (journal.size > mark) {
            val (map, key) = journal.removeAt(journal.size - 1)
            map.remove(key)
        }
        depth = 0
        active.clear()
    }

    /** Each argument a scalar by its value, anything else by its identity, and whether the call is in a shape. */
    private fun keyOf(arguments: List<Value>, vocabulary: Boolean): String = buildString {
        if (vocabulary) append('s')
        for (argument in arguments) append(argumentKey(argument))
    }

    private fun argumentKey(argument: Value): String {
        val role = if (argument.role == Role.VOCABULARY) "v" else ""
        return when (argument) {
            is NumberValue -> "${role}n${numberKey(argument)};"
            is QuantityValue -> "${role}q${numberKey(argument.number)}|${argument.unit};"
            is StringValue -> if (argument.value.length <= LONGEST_STRING_KEY) {
                "${role}s${argument.value.length}:${argument.value}"
            } else {
                null
            }
            is BooleanValue -> "$role${if (argument.value) "t" else "f"};"
            is NullValue -> "${role}z;"
            is InstantValue -> "${role}i${argument.epochMillis};"
            is TaggedValue -> if (argument.text.length <= LONGEST_STRING_KEY) {
                "${role}c${argument.tag}.${argument.text.length}:${argument.text};"
            } else {
                null
            }
            is AxisKeyValue -> argument.dimension?.let { "${role}u${argument.key.length}:${argument.key};" }
                ?: "${role}k${argument.axis}.${argument.key.length}:${argument.key};"
            else -> null
        } ?: "#${identities.getOrPut(argument) { identities.size }};"
    }

    private fun numberKey(number: NumberValue): String = number.exact?.let { "${it.numerator}/${it.denominator}" } ?: "f${number.value}"
}
