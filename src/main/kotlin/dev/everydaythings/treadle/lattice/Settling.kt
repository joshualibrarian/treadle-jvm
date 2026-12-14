package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConditionalRequirement
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.Generator
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.PendingGenerator
import dev.everydaythings.treadle.value.Placed
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequencePart
import dev.everydaythings.treadle.value.Settled
import dev.everydaythings.treadle.value.SettlingFields
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.declaredIn
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.matches
import dev.everydaythings.treadle.value.readIn
import dev.everydaythings.treadle.value.withRole

/** A container's fields before they settle: what was written, the generators still to run, and how what they give joins it. */
internal class UnsettledFields(
    val written: Map<String, Binding>,
    val pending: List<PendingGenerator>,
    val joining: Joining,
    val role: Role,
    val conditionals: List<ConditionalRequirement> = emptyList(),
    /** A sequence's contributions when one generates entries, judged once every generator has run (SPEC §3.3). */
    val parts: List<SequencePart>? = null,
    /** A claim's fields a definition wrote are read in it, as they follow the instance; a literal's own are bound in place. */
    val readsDefinitionFields: Boolean = true,
    /** Where a claim's container sits in the bundle, which names a definition's field read in it. */
    val path: String? = null,
    /** The container's definitions, among which a definition's field read in it finds a `#name` (SPEC §3.5). */
    val definitions: Map<String, Definition> = emptyMap(),
    /** The keys its facets stamp it with, which add no step to the path of what they stamp (SPEC §6.3). */
    val stampKeys: Set<String> = emptySet(),
)

/** Settles containers: each generator reads the written fields and meets its own into place (SPEC §3.5). */
internal class Settler(private val meet: Meet) {
    private val budget: Budget get() = meet.budget

    /** The fields [unsettled] comes to: as written, or settling on first read while anything remains to settle. */
    fun fieldsOf(unsettled: UnsettledFields): Map<String, Binding> {
        val readsDefinitionFields =
            unsettled.readsDefinitionFields && unsettled.role == Role.CLAIM && unsettled.written.values.any { it.readInContainer != null }
        if (unsettled.pending.isEmpty() && !readsDefinitionFields && unsettled.conditionals.isEmpty()) return unsettled.written
        // Settled when first read, as a meet introduced where this container was made, and never a probe.
        val started = meet.context.copy(probing = false)
        // Where the container is built, which names what is read and given in it.
        val place = Thunk.buildingPath() ?: unsettled.path
        val defined = Thunk.definedPath()
        return SettlingFields(
            unsettled.written,
            unsettled.pending,
            unsettled.parts,
            readsDefinitionFields,
            place,
            unsettled.definitions,
            unsettled.stampKeys,
            withConditionals = { fields -> meet.within(started) { withConditionalRequirements(fields, unsettled, place) } },
        ) { fields ->
            Thunk.buildingAt(place, definedAt = defined) { meet.within(started) { Settlement(fields, unsettled, place).settled() } }
        }
    }

    /** Conditional requirements supply their values where the field they name is present, as the rules before leave it (SPEC §4.3). */
    private fun withConditionalRequirements(
        fields: Map<String, Binding>,
        unsettled: UnsettledFields,
        place: String?,
    ): Map<String, Binding> {
        val conditionals = unsettled.conditionals
        if (conditionals.isEmpty()) return fields
        val armed = LinkedHashMap(fields)
        // Met apart from the written meet the container was made in.
        val started = meet.context.copy(site = null)
        // The shape read in the container it arms in, as that container is: a claim's field no shape admits is ⊥ to it (SPEC §3.5, §4.2).
        val container = liveView(ofClaim = unsettled.role == Role.CLAIM) { armed }
        val declared = declaredIn(fields)
        for (conditional in conditionals) {
            // A rule that names a field its shape does not declare is ⊥, and arms nothing (SPEC §4.3).
            if (!conditional.holdsIn(declared)) continue
            val shape = Thunk.buildingAt(place) { conditional.shapeIn(container) } as? StructValue ?: continue
            // Its subject as the rules before it leave it, so two rules that arm each other close no cycle.
            val subject = armed[conditional.whenPresent]?.thunk
            for ((key, supplied) in shape.fields) {
                val field = armed[key] ?: continue
                armed[key] = field.copy(
                    thunk = Thunk.lazy(name = field.thunk.name ?: key, span = field.span) {
                        val arms = subject?.force()?.answers == true
                        if (arms) withRequirement(field, key, supplied, conditional.whenPresent, started) else field.thunk.force()
                    },
                    // Its operands stay, the edit among them: what the requirement supplies is applied where the container settles.
                    operands = field.operands,
                )
            }
        }
        return armed
    }

    /** [field], at [key], met in [started] with what [supplied] gives it where the requirement on [whenPresent] arms: the shape's, whatever
     * it reads, which an edit replaces (SPEC §4.3, §9, §12.2). */
    fun withRequirement(field: Binding, key: String, supplied: Binding, whenPresent: String, started: MeetContext): Value {
        // Separate entries an edit could replace, but for the field arming it, which an edit arms again (SPEC §4.3, §9).
        val separate = field.span.isWritten && key != whenPresent
        val required = supplied.thunk.force().withRole(Role.VOCABULARY)
        return meet.within(started.copy(laterEntry = if (separate) LaterEntry.SEPARATE else LaterEntry.NONE)) {
            val edit = field.lastEdit ?: return@within meet.meet(field.thunk.force(), required)
            meet.inEdit(edit) { meet.meet(field.thunk.force(), meet.constraint.of(required)) }
        }
    }

    /** One container settling: generated fields placed, the key rules they gave applied, ordered, and read in the container. */
    private inner class Settlement(private val fields: SettlingFields, private val unsettled: UnsettledFields, private val place: String?) {
        private val out = HashMap<String, Binding>(fields.fieldsReadInContainer)

        /** The keys placed after each written key, null at the start. */
        private val placed = linkedMapOf<String?, MutableList<String>>()

        /** Keys a malformed entry wrote and a well-formed one gives, which is where it is placed. */
        private val moved = hashSetOf<String>()

        /** What generators gave each key, each at its literal's place in the chain (SPEC §3.3, §9). */
        private val generated = linkedMapOf<String, MutableList<Naming>>()

        private val producedRules = arrayListOf<KeyRule>()
        private val writtenKeys = fields.written.keys.toList()
        private val writtenAt = writtenKeys.positions()
        private val given = hashMapOf<Generator, List<Placed>>()
        private var refusal: TreadleError? = null
        private val failures = arrayListOf<Pair<Generator, Bottom>>()

        fun settled(): Settled {
            placeGenerated()
            joinGenerated()
            return Settled(readInPlace(order()), producedRules, refusal, failures)
        }

        private fun placeGenerated() {
            for (pending in fields.pending) {
                val produced = pending.generator.produce(pending.decidesIn ?: fields)
                given[pending.generator] = produced.placed
                producedRules += produced.rules
                failures += produced.failures
                val writesAt = pending.writes.positions()
                for (part in produced.placed) {
                    val anchor = anchorOf(pending.before, writesAt, part.after)
                    val here = placed.getOrPut(anchor) { arrayListOf() }
                    val anchorAt = anchor?.let { writtenAt[it] } ?: -1
                    // Among what its own literal writes, after the entry it follows.
                    val within = 2 * (part.after?.let { writesAt[it] } ?: -1) + 1
                    for ((key, field) in part.fields) {
                        if (!budget.step()) return
                        place(
                            key,
                            field,
                            part,
                            Naming(field, Order(pending.order, within), generated = true, handed = pending.handed),
                            here,
                            anchorAt,
                        )
                    }
                }
            }
        }

        /**
         * Where generated fields go that follow [after] in their own literal, whose keys are at [writesAt]: after the last
         * written key that an operand before theirs names, [before], their literal writes up to [after], or fields placed already
         * follow (SPEC §3.7).
         */
        private fun anchorOf(before: Map<String, Binding>?, writesAt: Map<String, Int>, after: String?): String? {
            val upTo = after?.let { writesAt[it] } ?: -1
            return writtenKeys.lastOrNull { key ->
                before?.containsKey(key) == true || (writesAt[key] ?: Int.MAX_VALUE) <= upTo || !placed[key].isNullOrEmpty()
            }
        }

        private fun place(key: String, field: Binding, part: Placed, naming: Naming, here: MutableList<String>, anchorAt: Int) {
            val present = out[key]
            // What only a malformed entry wrote gives way to the field a generator gives (SPEC §2.2).
            if (present != null && key in part.over && present.isWrittenOnlyByMalformedEntries) {
                out[key] = field
                moved += key
                placed.values.forEach { it.remove(key) }
                here.add(key)
                return
            }
            generated.getOrPut(key) { arrayListOf() } += naming
            // A generated field written before the written one fixes the place (SPEC §3.3).
            if (present == null || writtenAt[key]?.let { anchorAt < it } == true) here.add(key)
        }

        /** Each key's field with what generators gave it, the key rules computed keys gave judging each they admit, but a malformed entry's (SPEC §2.3, §12.2). */
        private fun joinGenerated() {
            val rules = producedRules.filter { it.shapeThunk != null }
            for (key in out.keys.toList()) {
                if (key in moved) continue
                val claiming = rules.filter { rule -> rule.predicate.matches(key, budget) }
                    .takeUnless { out.getValue(key).isWrittenOnlyByMalformedEntries }.orEmpty()
                val naming = generated[key]
                if (naming == null && claiming.isEmpty()) continue
                out[key] = unsettled.joining.field(key, naming.orEmpty(), claiming)
            }
            for ((key, naming) in generated) if (key !in out) out[key] = unsettled.joining.field(key, naming)
        }

        /** A sequence's parts in the order they meet to; then what was placed before, among and after the written keys. */
        private fun order(): List<String> {
            val order = ArrayList<String>(out.size)
            val ordered = HashSet<String>(out.size)
            // A sequence's contributions come to the order of the one that holds the others' keys (SPEC §3.3).
            fields.parts?.let { parts -> partsMet(parts)?.forEach { if (it in out && ordered.add(it)) order.add(it) } }
            placed[null]?.forEach { if (ordered.add(it)) order.add(it) }
            for (key in fields.written.keys) {
                if (key !in moved && ordered.add(key)) order.add(key)
                placed[key]?.forEach { if (ordered.add(it)) order.add(it) }
            }
            return order
        }

        /** A definition's generated fields are read in this container too, as its written ones are. */
        private fun readInPlace(order: List<String>): Map<String, Binding> {
            val readsDefinitionFields = unsettled.role == Role.CLAIM && unsettled.readsDefinitionFields
            val settled = LinkedHashMap<String, Binding>(out.size)
            val container = liveView(definitions = unsettled.definitions) { settled }
            for (key in order) {
                val field = out.getValue(key)
                val alreadyRead = field === fields.fieldsReadInContainer[key]
                settled[key] =
                    if (!readsDefinitionFields || alreadyRead) field else field.readIn(container, key, place, key in unsettled.stampKeys)
            }
            return settled
        }

        /** [part]'s keys, with what its generators gave where it was written, and those of them that are entries. */
        private fun keysAndEntriesOf(part: SequencePart): PartKeys {
            val after = hashMapOf<String?, MutableList<Pair<String, Binding>>>()
            for (generator in part.generators) {
                for (placement in given[generator].orEmpty()) after.getOrPut(placement.after) { arrayListOf() } += placement.fields.toList()
            }
            val keys = linkedSetOf<String>()
            // What its generators gave that no value fills is a slot of a shape's, as a written one is.
            val slots = HashSet(part.slots)
            fun take(fields: List<Pair<String, Binding>>?) =
                fields?.forEach { (key, field) -> if (keys.add(key) && isUnfilledSlot(field, part.isVocabulary)) slots += key }
            take(after[null])
            for (key in part.keys) {
                keys += key
                take(after[key])
            }
            return PartKeys(keys.toList(), keys.filter { it !in slots })
        }

        /** The order [parts] come to, met in turn (SPEC §3.3); null, with [refusal] said, where two do not meet. */
        private fun partsMet(parts: List<SequencePart>): List<String>? =
            when (val ordering = orderOf(budget, parts, byItself = false, ::keysAndEntriesOf)) {
                null -> null.also { refusal = budget.bottom().error }
                is SequenceOrdering.Conflict -> null.also { refusal = ordering.said(meet).error }
                is SequenceOrdering.Ordered -> ordering.layout
            }
    }
}
