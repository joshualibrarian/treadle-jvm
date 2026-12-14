package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.HostFunction
import dev.everydaythings.treadle.ImportResolver
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.onHostThread
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import java.util.IdentityHashMap

/** The load, or one formula at a run, as the host boundary sees it: where it asks its host, keeps answers, meets and says (SPEC §11). */
internal interface HostMoment {
    val host: HostCalls
    val callAnswers: CallAnswers
    val meet: Meet
    val errors: Errors

    /** The oracles a run answers, by name; null at load. */
    val answers: Map<String, Thunk>?
}

/** Each call a load or a run makes to its host, made once however often the work is tried, on the thread that called treadle (SPEC §11). */
internal class HostCalls(private val imports: ImportResolver? = null) {
    private val bundles = hashMapOf<String, List<Fragment>?>()
    private val reads = IdentityHashMap<Any, Any?>()
    private val asked = IdentityHashMap<HostFunction, HashMap<List<Any?>, Any?>>()

    val resolvesImports: Boolean get() = imports != null

    fun fragmentsOf(bundleName: String): List<Fragment>? {
        if (bundleName !in bundles) bundles[bundleName] = imports?.let { onHostThread { it.fragmentsOf(bundleName) } }
        return bundles[bundleName]
    }

    /** What the host's [deferred], a [Lazy] or a [java.util.function.Supplier], gives when [read], or ⊥ where it throws. */
    fun read(deferred: Any, read: () -> Any?): Any? {
        if (deferred !in reads) reads[deferred] = asked(read)
        return reads[deferred]
    }

    /** What [function] gives [arguments], or ⊥ where it throws; asked once for each arguments, a sequence's order part of them. */
    fun ask(function: HostFunction, arguments: List<Any?>): Any? {
        val answers = asked.getOrPut(function, ::HashMap)
        val key = arguments.map(::dataKey)
        if (key !in answers) answers[key] = asked { function.call(arguments) }
        return answers[key]
    }

    /** What the host's [call] gives, or, where it throws, ⊥ with the reason it gives: a host that could not answer (SPEC §10.2). */
    private fun asked(call: () -> Any?): Any? = try {
        onHostThread(call)
    } catch (wait: WaitsForRun) {
        // What the host's code asks of treadle waits for the run as treadle's own reading does (SPEC §10.4).
        throw wait
    } catch (failure: Exception) {
        // A reason the host's exception cannot give is no reason.
        val reason = runCatching { failure.message }.getOrNull()
        Bottom.of(ErrorCode.HOST_FAILURE, Span.SYNTHETIC, "the host could not answer" + reason?.let { " — $it" }.orEmpty())
    }
}

/** An argument as it crosses to the host: data, compared as data, its hash taken once however often it is asked with (SPEC §10.2). */
internal class Crossing(val data: Any?) {
    private val key = dataKey(data)
    private val hash = key.hashCode()

    override fun equals(other: Any?): Boolean = this === other || other is Crossing && hash == other.hash && key == other.key

    override fun hashCode(): Int = hash
}

/** [data] as it compares as an argument: a map by its entries in order, as a sequence's order is part of its meaning (SPEC §2.4). */
private fun dataKey(data: Any?): Any? = when (data) {
    is Map<*, *> -> InOrder(data.entries.map { (key, value) -> key to dataKey(value) })
    is List<*> -> data.map(::dataKey)
    else -> data
}

/** A map's entries in their order, which no list's items compare equal to. */
private data class InOrder(val entries: List<Pair<Any?, Any?>>)

/** Each host function's answers as one load or one run read them, by the arguments asked with: one step for each set (SPEC §10.2, §11). */
internal class CallAnswers {
    private val answers = IdentityHashMap<HostFunction, HashMap<List<Crossing>, Value>>()

    /** Each value as it crossed as an argument, by identity. */
    private val crossings = IdentityHashMap<Value, Crossing>()

    /** Each answer kept, so an attempt cut short by the host's stack keeps none, and the next spends as it did (SPEC §11). */
    private val journal = arrayListOf<Pair<HostFunction, List<Crossing>>>()

    /** [value] as it crosses as an argument, crossed by [cross] the first time this load or run passes it; null where it cannot. */
    fun crossing(value: Value, cross: () -> Crossing?): Crossing? = crossings[value] ?: cross()?.also { crossings[value] = it }

    /** [function]'s answer to [arguments] as read here; null where it is yet to be read. */
    fun answered(function: HostFunction, arguments: List<Crossing>): Value? = answers[function]?.get(arguments)

    /** Keeps [answer], so this load or run reads it again rather than asking again. */
    fun keep(function: HostFunction, arguments: List<Crossing>, answer: Value): Value {
        answers.getOrPut(function, ::HashMap)[arguments] = answer
        journal += function to arguments
        return answer
    }

    /** How much is kept, to come back to with [rollback]. */
    fun mark(): Int = journal.size

    fun rollback(mark: Int) {
        while (journal.size > mark) {
            val (function, arguments) = journal.removeAt(journal.lastIndex)
            answers[function]?.remove(arguments)
        }
    }
}
