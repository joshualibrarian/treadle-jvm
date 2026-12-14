package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.quotedKey

/** Entries that decide a container's fields, run once it settles: what decides reads its written fields, bodies the whole (SPEC §3.5). */
internal interface Generator {
    /** What these entries give [container] as it settles; on failure they report it and give nothing. */
    fun produce(container: SettlingFields): Produced

    /** Whether they could give a field named [key]: a lookup of a name none could give need not run them. */
    fun mayGive(key: String): Boolean = true

    /** Whether they give a field named [key], written under that name or computed so far (SPEC §3.5). */
    fun gives(key: String): Boolean = false

    /** Settles, before [container] begins to, the container where these entries are written, which decides what they give (SPEC §7.3). */
    fun decideWhereWritten(container: SettlingFields) {}

    /** Says what deciding [container] found and kept, where a read of it asks for its fault. */
    fun sayFound(container: SettlingFields) {}
}

/** What a [Generator] gives: placed fields, key rules a computed key naming a pattern gave, and each generator a ⊥ left deciding none. */
internal class Produced(
    val placed: List<Placed>,
    val rules: List<KeyRule> = emptyList(),
    val failures: List<Pair<Generator, Bottom>> = emptyList(),
)

/** Fields that follow key [after] in their own literal, null at its start; [over] are where a malformed entry wrote them (SPEC §2.2). */
internal class Placed(val after: String?, val fields: Map<String, Binding>, val over: Set<String> = emptySet())

/** A literal's [Generator] and the fields the literal [writes]; [before], what earlier operands wrote, their fields first (SPEC §3.7); its
 * literal's place in the gather's chain, whether it was handed over, and the container it decides in where that is not the one it settles. */
internal data class PendingGenerator(
    val generator: Generator,
    val writes: List<String>,
    val fromShape: Boolean = false,
    val before: Map<String, Binding>? = null,
    val order: Int = 0,
    val handed: Boolean = false,
    val decidesIn: SettlingFields? = null,
)

/** [pending], met after [before]: what it gives follows what [before] wrote (SPEC §3.3). */
internal fun following(pending: PendingGenerator, before: Map<String, Binding>): PendingGenerator =
    if (pending.before != null || before.isEmpty()) pending else pending.copy(before = before)

/** A contribution to a sequence whose order is judged when it settles (SPEC §2.4, §3.7), [written] there. */
internal data class SequencePart(
    /** The sequence it is, judged by itself where the order makes the met sequence ⊥ (SPEC §12.2). */
    val contribution: SequenceValue,
    val keys: List<String>,
    val generators: List<Generator>,
    val written: Span,
    /** Written keys that are no entries: a shape's entries with no value, or such slots a claim carries. */
    val slots: Set<String> = emptySet(),
    /** The orders the shapes it met declare. */
    val orders: List<List<String>> = emptyList(),
    /** A shape a literal writes, whose keys, once generated, are such an order. */
    val isDeclaring: Boolean = false,
    /** A shape, whose generated entries with no value are slots too. */
    val isVocabulary: Boolean = false,
)

/** What settling gives: the fields, the key rules computed keys gave (SPEC §2.3), and why a sequence's parts do not meet. */
internal class Settled(
    val fields: Map<String, Binding>,
    val producedRules: List<KeyRule>,
    val refusal: TreadleError?,
    /** Each generator a ⊥ left deciding none of its fields, a cycle among them, and that ⊥. */
    val failures: List<Pair<Generator, Bottom>> = emptyList(),
)

/** A container's fields, settled on first read; a meet reads only [written], so meets of meets stay one (SPEC §3.5). */
internal class SettlingFields(
    val written: Map<String, Binding>,
    val pending: List<PendingGenerator>,
    val parts: List<SequencePart>?,
    /** Fields a definition wrote are read in it, as they follow the instance (SPEC §3.5). */
    val readsDefinitionFields: Boolean,
    /** Where the container is built, which names a definition's field read in it. */
    private val path: String?,
    /** The container's definitions, among which a definition's field read in it finds a `#name` (SPEC §3.5). */
    private val definitions: Map<String, Definition>,
    /** The keys its facets stamp it with, which add no step to the path of what they stamp (SPEC §6.3). */
    private val stampKeys: Set<String>,
    private val withConditionals: (Map<String, Binding>) -> Map<String, Binding>,
    private val settle: (SettlingFields) -> Settled,
) : AbstractMap<String, Binding>() {
    private var settled: Settled? = null
    private var settledFields: Map<String, Binding>? = null
    private val building: Thunk = Thunk.lazy {
        val result = settle(this)
        settled = result
        settledFields = withConditionals(result.fields)
        Top(span = Span.SYNTHETIC)
    }

    /** Its fields as far as known now: all of them once settled, else those written. */
    val known: Map<String, Binding> get() = settledFields ?: written

    /** The generators still to run: none once settled. */
    val unrun: List<Generator> get() = if (settledFields == null) pending.map { it.generator } else emptyList()

    /** Generators are running, so a value iterating the container now needs what they are deciding (SPEC §3.5). */
    val isBuilding: Boolean get() = building.isForcing

    /** The key rules its computed keys gave once settled, which a meet reads beside the container's own. */
    val producedRules: List<KeyRule> get() = settled?.producedRules.orEmpty()

    /** Why the sequence's [parts] do not meet, once settled (`sequence-order`): said by the load's sweep. */
    val refusal: TreadleError? get() = settled?.refusal

    /** Each generator a ⊥ left deciding none of its fields, once settled, those its generators' templates hold among them. */
    val failures: List<Pair<Generator, Bottom>> get() = settled?.failures.orEmpty()

    /** The written fields, a definition's read in this container: settling keeps these. */
    val fieldsReadInContainer: Map<String, Binding> by lazy {
        if (!readsDefinitionFields) return@lazy written
        val container = liveView(ofClaim = true, definitions = definitions) { this }
        written.mapValuesTo(LinkedHashMap(written.size)) { (key, field) -> field.readIn(container, key, path, key in stampKeys) }
    }

    /** [fieldsReadInContainer], as a lookup that runs no generator reads it: with what conditionals supply. */
    val plainly: Map<String, Binding> by lazy { withConditionals(fieldsReadInContainer) }

    /** Settles it now, where it is not already settling. */
    fun settle() {
        if (!building.isForcing) whole()
    }

    private fun whole(): Map<String, Binding> {
        settledFields?.let { return it }
        if (building.isForcing) {
            Thunk.provisional(building)
            return plainly
        }
        pending.forEach { it.generator.decideWhereWritten(it.decidesIn ?: this) }
        val deciding = Walk.here().deciding
        deciding.addLast(this)
        try {
            building.force()
        } finally {
            deciding.removeLast()
        }
        return settledFields ?: plainly
    }

    companion object {
        /** Of [value] and its arms, the container whose generators are deciding its fields now, the innermost such. */
        fun decidingIn(value: Value): KeyedValue? {
            val deciding = Walk.here().deciding.ifEmpty { return null }
            val containers = (value as? DisjunctionValue)?.arms?.map { it.thunk.force() } ?: listOf(value)
            return deciding.asReversed().firstNotNullOfOrNull { fields ->
                containers.firstOrNull { (it as? KeyedValue)?.fields === fields } as? KeyedValue
            }
        }
    }

    /** No generator could give [key]: its field, if any, is a written one, and nothing need run. */
    private fun plain(key: String): Boolean = settledFields == null && pending.none { it.generator.mayGive(key) }

    override val entries: Set<Map.Entry<String, Binding>> get() = whole().entries
    override val keys: Set<String> get() = whole().keys
    override val size: Int get() = whole().size

    override fun get(key: String): Binding? = when {
        plain(key) -> plainly[key]
        // Looked up while a generator that could give [key] is deciding, by a value it reads: a cycle, placed at the lookup (SPEC §3.5).
        building.isForcing -> Binding(
            Thunk.of(
                Bottom.of(
                    ErrorCode.REFERENCE_CYCLE,
                    Span.SYNTHETIC,
                    "${quotedKey(key)} could come from an entry still being decided, and deciding that entry reads ${quotedKey(key)}",
                ),
            ),
        )
        // An entry that could give it decided nothing, for a ⊥: the lookup is that ⊥, said once (SPEC §3.5, §12.2).
        else -> whole()[key]
            ?: failures.firstOrNull { (generator, _) -> generator.mayGive(key) }?.let { Binding(Thunk.of(it.second)) }
    }

    override fun containsKey(key: String): Boolean = if (plain(key)) key in written else whole().containsKey(key)
}

internal fun settlingOf(fields: Map<String, Binding>): SettlingFields? = fields as? SettlingFields

/** The ⊥ that left an entry of [container] deciding none of its fields, once it settles: a fault its literal holds, said once asked for where deciding kept it (SPEC §12.2). */
internal fun generatorFault(container: KeyedValue): Bottom? {
    val settling = settlingOf(container.fields) ?: return null
    settling.settle()
    settling.pending.forEach { it.generator.sayFound(it.decidesIn ?: settling) }
    return settling.failures.firstOrNull { (_, failure) -> failure.error.code != ErrorCode.REFERENCE_CYCLE }?.second
}

/** A container's fields as far as known without settling it: all of them once settled, else those written. */
internal fun knownOf(fields: Map<String, Binding>): Map<String, Binding> = settlingOf(fields)?.known ?: fields

/** The fields a comparison of arms reads of [container]: a shape's as far as known, its generators left to run where it is read whole. */
internal fun comparedFields(container: KeyedValue): Map<String, Binding> =
    if (container.role == Role.VOCABULARY) knownOf(container.fields) else container.fields

/** The generators a shape [container] has still to run, which tell two arms apart unrun (SPEC §3.4). */
internal fun unrunOf(container: KeyedValue): List<Generator> =
    if (container.role == Role.VOCABULARY) settlingOf(container.fields)?.unrun.orEmpty() else emptyList()

/** What a meet reads of a container: its written fields, not settling it. */
internal fun writtenOf(fields: Map<String, Binding>): Map<String, Binding> = settlingOf(fields)?.written ?: fields

internal fun pendingOf(fields: Map<String, Binding>): List<PendingGenerator> = settlingOf(fields)?.pending.orEmpty()

/** A scope's frame of a container's fields, which knows a claim's field from the value it reads. */
internal interface ClaimFields {
    /** The field [key] names, where the container is a claim. */
    fun claimField(key: String): Binding?

    /** Whether a read at [span] is in a field no shape admits, which reads its siblings as its literal writes them (SPEC §12.2). */
    fun readInRefusedField(span: Span): Boolean = false

    /** The container's definitions, which a definition's field read in it finds a `#name` among (SPEC §3.5). */
    val definitions: Map<String, Definition> get() = emptyMap()
}

/** A container's fields as values, read at every lookup so names resolve in any order; [inClaim], as a claim reads its own. */
internal fun liveView(
    inClaim: Boolean = false,
    /** Its [ClaimFields.claimField] answers, as a claim's container's does. */
    ofClaim: Boolean = inClaim,
    definitions: Map<String, Definition> = emptyMap(),
    /** How a claim takes what its shapes give it. */
    take: (Value) -> Value = { it },
    fields: () -> Map<String, Binding>,
): Map<String, Thunk> = LiveView(inClaim, ofClaim, definitions, take, fields)

private class LiveView(
    private val inClaim: Boolean,
    private val ofClaim: Boolean,
    override val definitions: Map<String, Definition>,
    private val take: (Value) -> Value,
    private val fields: () -> Map<String, Binding>,
) : AbstractMap<String, Thunk>(),
    ClaimFields {
    private fun thunkOf(field: Binding): Thunk = if (inClaim && field.isUnfilled) {
        Thunk.lazy(span = field.span) { readInClaim(field, take) }
    } else {
        field.thunk
    }

    override val entries: Set<Map.Entry<String, Thunk>> get() = fields().mapValues { thunkOf(it.value) }.entries

    override fun get(key: String): Thunk? = fields()[key]?.let(::thunkOf)

    override fun containsKey(key: String): Boolean = fields().containsKey(key)

    override fun claimField(key: String): Binding? = if (ofClaim) fields()[key] else null

    override fun readInRefusedField(span: Span): Boolean =
        ofClaim && fields().values.any { field -> field.refusal != null && field.valueSpans.any(span::startsWithin) }

    /** Whether this and [other] show one container's fields, read without closing a cycle. */
    fun showsOneContainerWith(other: LiveView): Boolean = Thunk.comparing { fields() === other.fields() } == true
}

/** Whether [values] and [other] are one container's fields, as each read of one declaration met into it closes over (SPEC §7.1). */
internal fun bindOneContainer(values: Map<String, Thunk>, other: Map<String, Thunk>): Boolean =
    values === other || values is LiveView && other is LiveView && values.showsOneContainerWith(other)
