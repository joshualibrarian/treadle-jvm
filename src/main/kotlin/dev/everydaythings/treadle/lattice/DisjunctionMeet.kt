package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.pathThen
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue.Arm
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Marking
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.alreadySaid
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.armsText
import dev.everydaythings.treadle.value.armsTexts
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.comparedFields
import dev.everydaythings.treadle.value.generatorFault
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.knownOf
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.notedAt
import dev.everydaythings.treadle.value.orderRefusal
import dev.everydaythings.treadle.value.readIn
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.withRole
import dev.everydaythings.treadle.value.writtenOf
import dev.everydaythings.treadle.withArticle

/** A disjunction met: each arm with the other side, as "and" meets "or" (SPEC §3.4). */
internal class DisjunctionMeet(private val meet: Meet) {
    private val budget: Budget get() = meet.budget

    /** What a meet of arms came to, and the marks each way of making it carries. */
    private class Survivor(val value: Value, val marks: Set<Map<Marking, Int>>, val arms: List<Arm>)

    /** The fields [value] names that constrain: braces holding only annotations constrain nothing (SPEC §4.4). */
    private fun constrainingNames(value: Value): List<String> =
        (value as? KeyedValue)?.let(::comparedFields)?.filterValues { !it.annotationsOnly }?.keys?.toList().orEmpty()

    /** [value] without its braces of only annotations for a field some arm, in [declared], and none of [partners] names (SPEC §3.4, §4.4). */
    private fun describing(value: Value, declared: Set<String>, partners: List<Value>): Value {
        val struct = value as? StructValue ?: return value
        val describing = comparedFields(struct).filter { (key, field) -> field.annotationsOnly && key in declared }.ifEmpty { return value }
        val named = partners.flatMapTo(hashSetOf(), ::constrainingNames)
        val described = describing.keys - named
        return if (described.isEmpty()) value else struct.copy(fields = struct.fields - described)
    }

    /** Two defaults surviving a meet stay marked; reading the disjunction is ⊥, said as a conflict is, at [claims] (SPEC §3.4, §12.2). */
    private fun twoDefaultsSurvive(defaults: List<Arm>, claims: Value?): TreadleError {
        val shown = defaults.take(MOST_DEFAULTS).map { valueText(it.thunk.force()) }
        // Past three, the rest as `…`, which no `and` joins.
        val values = listed(shown, more = defaults.size > MOST_DEFAULTS, last = " and ")
        val span = meet.context.edit?.span ?: claims?.span?.takeIf { it.isWritten } ?: Span.SYNTHETIC
        return TreadleError(
            ErrorCode.AMBIGUOUS_DEFAULT,
            "the meet leaves ${defaults.size} defaults, $values, so the disjunction has none",
            span,
        ).judgingField()
    }

    /** Each arm met with each arm of the other side: a container in written order, so the first to write a field orders it, and a scalar arm
     * keeps its spelling, the other's arm first where it is one (SPEC §3.4, §3.7). */
    fun meetDisjunction(disjunction: DisjunctionValue, other: Value, otherOnRight: Boolean): Value {
        // `d & d` is `d`: references share their arms, and a narrowed disjunction has its own.
        if (other is DisjunctionValue && other.arms === disjunction.arms) return disjunction.withRole(disjunction.role meet other.role)
        val values = if (otherOnRight) listOf(disjunction, other) else listOf(other, disjunction)
        val at = if (otherOnRight) 0 else 1
        return distributed(values) { chosen ->
            val arm = chosen[at]
            val otherFirst = if (arm is KeyedValue || arm is ListValue) !otherOnRight else other is DisjunctionValue
            if (otherFirst) meet.meet(chosen[1 - at], arm) else meet.meet(arm, chosen[1 - at])
        }
    }

    /** [values], a chain in written order, each disjunction among them distributed: each choice of an arm in each disjunction's place, a
     * step each, met by [combine], probed, and judged, cheapest first: a ⊥ meet drops, then an arm that leaves a demand unanswered where
     * another does not, then one its deep look refutes; what survives merged, its default decided by its arms' marks, but the [claims]'
     * where every survivor holds the same arm of each: they came to one value, which keeps no mark (SPEC §3.4, §11). */
    fun distributed(values: List<Value>, claims: Set<Int> = emptySet(), combine: (List<Value>) -> Value): Value {
        val disjunctions = values.filterIsInstance<DisjunctionValue>()
        val first = disjunctions.first()
        val other = values.firstOrNull { it !is DisjunctionValue } ?: disjunctions.getOrNull(1) ?: first
        val armsOf = values.map { (it as? DisjunctionValue)?.arms ?: listOf(Arm(Thunk.of(it), isDefault = false)) }
        val firstAt = values.indexOf(first)
        val survivors = arrayListOf<Survivor>()
        val tried = arrayListOf<Pair<List<Value>, Value>>()
        val lacking = arrayListOf<() -> Unit>()
        val faults = arrayOfNulls<Refutation>(first.arms.size)
        val declared = armsOf.flatten().flatMapTo(hashSetOf()) { constrainingNames(it.thunk.force()) }
        // `d & d` is `d`: disjunctions sharing their arms choose the same arm (SPEC §3.3).
        val tied = values.indices.map { at ->
            values.indices.first { values[it] is DisjunctionValue && armsOf[it] === armsOf[at] || it == at }
        }
        val free = values.indices.filter { tied[it] == it }
        val freeAt = values.indices.map { free.indexOf(tied[it]) }
        for (freeChoice in choices(free.map { armsOf[it].size })) {
            if (!budget.step()) return budget.bottom()
            val positions = values.indices.map { freeChoice[freeAt[it]] }
            val choice = values.indices.map { armsOf[it][positions[it]] }
            val chosen = choice.map { it.thunk.force() }
            val index = positions[firstAt]
            val container = chosen[firstAt] is KeyedValue || chosen[firstAt] is ListValue
            // What refutes an arm of the first disjunction, against the first arm of each other side, where the arm is a container (SPEC §3.4).
            val firstOffered = positions.indices.all { it == firstAt || positions[it] == 0 }
            fun refuted(refutation: Refutation?) {
                if (firstOffered && container && faults[index] == null) faults[index] = refutation
            }
            val described = chosen.mapIndexed { at, value ->
                describing(value, declared, chosen.filterIndexed { partner, _ -> partner != at })
            }
            val probed = meet.inProbe { combine(described) }
            if (!meet.context.probing) tried += described to probed
            if (probed is Bottom) {
                refuted(Refutation.at(probed.error))
                continue
            }
            val marks = marksOfMeeting(choice.map { it.marks })
            // A survivor that is a disjunction brings its arms, each judged where it was made (SPEC §3.4).
            val pieces = (probed as? DisjunctionValue)?.arms ?: listOf(Arm(Thunk.of(probed), isDefault = false))
            for (piece in pieces) {
                val pieceValue = piece.thunk.force()
                val operands = if (pieceValue === probed) described else described + pieceValue
                fun judged() {
                    val refutation = refutation(pieceValue, lazyOf(operands))
                    if (refutation != null) {
                        refuted(refutation)
                    } else {
                        survivors += Survivor(pieceValue, marksOfMeeting(listOf(marks, piece.marks)), choice)
                    }
                }
                // An arm that leaves a demand unanswered is looked into only where no other arm survives (SPEC §3.4, §4.3).
                if (leavesDemand(pieceValue)) lacking += ::judged else judged()
            }
        }
        if (survivors.isEmpty()) lacking.forEach { it() }

        /** What refuses [chosen], met as [probed]: each term of each arm that joins several with `&`, else the chain, by the arm in the
         * first disjunction's place; nothing is asked in a probe, which says no error (SPEC §3.4). */
        fun refusals(chosen: List<Value>, probed: Value): List<Refused> {
            fun codeOf(met: Value, term: Value): Refused? =
                (met as? Bottom)?.error?.takeIf { it.refusedKey == null }?.let { Refused(it.code, term) }
            val joined = chosen.withIndex().filter { it.value is ConjunctionValue }
            if (joined.isEmpty()) return listOfNotNull(codeOf(probed, chosen[firstAt]))
            return joined.flatMap { (at, value) ->
                (value as ConjunctionValue).parts.mapNotNull { term ->
                    codeOf(meet.inProbe { combine(chosen.mapIndexed { other, side -> if (other == at) term else side }) }, term)
                }
            }
        }
        return disjunctionOf(
            unmarked(survivors, claims),
            disjunctions,
            disjunctions.firstNotNullOfOrNull { it.ambiguity },
            values.map { it.role }.reduce(Role::meet),
            claimsOf(first, other),
        ) {
            val (arms, offered) = if (other is DisjunctionValue) {
                armsTexts(listOf(first, other)).let { it[0] to it[1] }
            } else {
                armsText(first) to valueText(other, byKeys = true)
            }
            val shared = sharedRefusal(tried.map { (chosen, probed) -> refusals(chosen, probed) })
            meet.refuse(
                shared?.code ?: ErrorCode.NO_DISJUNCT,
                other,
                first,
                THE_ARMS,
                hint = {
                    // A claim's arms a shape refuses are refused from the shape's side (SPEC §12.2).
                    val refusedBy = (other as? StructValue)?.takeIf { !first.isShapeTerm && other.isShapeTerm }?.provenance
                        ?.takeIf { it.isNotEmpty() }?.joinToString(" & ") { "#${it.name}" }
                    val ordered = first.arms.zip(faults) { arm, fault -> firstInOrder(arm, other, fault) }
                    reasons(first, ordered, refusedBy = refusedBy)
                },
            ) { shared?.let { sharedMessage(it, offered, arms) } ?: "no arm of $arms admits $offered" }
        }
    }

    /** [survivors] without the marks of the arms they all hold in the places [at]. */
    private fun unmarked(survivors: List<Survivor>, at: Set<Int>): List<Survivor> {
        val first = survivors.firstOrNull() ?: return survivors
        if (at.isEmpty() || survivors.any { survivor -> at.any { survivor.arms[it] !== first.arms[it] } }) return survivors
        val held = at.flatMapTo(identitySet()) { first.arms[it].marks.flatMap(Map<Marking, Int>::keys) }
        if (held.isEmpty()) return survivors
        return survivors.map { survivor ->
            Survivor(survivor.value, survivor.marks.mapNotNullTo(hashSetOf()) { way -> (way - held).ifEmpty { null } }, survivor.arms)
        }
    }

    /** Each choice of one position among each of [sizes], the last varying fastest. */
    private fun choices(sizes: List<Int>): Sequence<IntArray> = sequence {
        if (sizes.any { it == 0 }) return@sequence
        val at = IntArray(sizes.size)
        while (true) {
            yield(at.copyOf())
            var which = sizes.size - 1
            while (which >= 0 && ++at[which] >= sizes[which]) at[which--] = 0
            if (which < 0) return@sequence
        }
    }

    /** Whether a claim's arm demands at its top level a key nothing in its meet names: no claim writes it, no shape gives it a value, no
     * conditional requirement names it and no generator may give it (SPEC §3.4, §4.3). */
    private fun leavesDemand(met: Value): Boolean {
        if (met !is KeyedValue || met.role != Role.CLAIM) return false
        val generating = settlingOf(met.fields)?.unrun.orEmpty()
        val required = (met as? StructValue)?.conditionals.orEmpty().mapNotNull {
            (meet.readToCompare(it.shapeThunk) as? KeyedValue)?.fields?.keys
        }
        return writtenOf(met.fields).any { (key, field) ->
            field.isRequired && field.isUnfilled && !field.isWrittenOnlyByMalformedEntries && generating.none { it.mayGive(key) } &&
                required.none { key in it } && field.operands.none { it.givesShapes && givesValue(it.entry) }
        }
    }

    /** Whether this operand brings what shapes give: a shape's field read in the claim, or one a claim handed over leaves to its shapes. */
    private val Operand.givesShapes: Boolean get() = kind == Operand.Kind.TEMPLATE || kind == Operand.Kind.HANDED && entry.isUnfilled

    /** Whether a shape's [field], as written, gives a value: a datum, a default, or one it computes where it lands (SPEC §4.3). */
    private fun givesValue(field: Binding): Boolean = when (val value = meet.readToCompare(field.thunk)) {
        null, is Awaiting, is FormulaValue -> true
        is DisjunctionValue -> value.defaults.isNotEmpty() || value.answers
        else -> value.answers
    }

    /** Of [arm]'s faults against [judged], the first in the order [judged] writes its fields, where [refusal] came first (SPEC §12.2). */
    private fun firstInOrder(arm: Arm, judged: Value, refusal: Refutation?): Refutation? {
        val shape = arm.thunk.force() as? KeyedValue ?: return refusal
        // An arm of another kind than the value it judges reads none of its fields, nor decides them (SPEC §7.4).
        if (refusal == null || judged !is KeyedValue || (shape is StructValue) != (judged is StructValue)) return refusal
        for ((key, field) in judged.fields) {
            val name = keyText(key)
            if (refusal.path == name) return refusal
            val held = shape.fields[key] ?: continue
            val own = read(shape, held.thunk) ?: continue
            // A field ⊥ by its own error is no arm's fault (SPEC §12.2).
            val claimed = field.thunk.force().takeUnless { it.alreadySaid } ?: continue
            val met = meet.inProbe { meet.meet(own, claimed) }
            val fault = if (met is Bottom) Refutation.at(met.error) else refutation(met, lazyOf(listOf(own, claimed)))
            if (fault != null) return fault.under(name)
        }
        return refusal
    }

    /** What survives a meet of [disjunctions], its default decided by its arms' marks; an arm holding a said ⊥ makes it ⊥ (SPEC §12.2). */
    private fun disjunctionOf(
        survivors: List<Survivor>,
        disjunctions: List<DisjunctionValue>,
        ambiguity: TreadleError?,
        role: Role,
        claims: Value?,
        noneSurvive: () -> Value,
    ): Value {
        val armValues = disjunctions.flatMap { disjunction -> disjunction.arms.map { it.thunk.force() } }
        armValues.firstNotNullOfOrNull { malformedHeld(it) }?.let { return it }
        // A claim's malformed field an arm names is held by each arm met with it (SPEC §12.2).
        val named = armValues.flatMapTo(hashSetOf(), ::constrainingNames)
        claims?.let { malformedHeld(it) { key -> key in named } }?.let { return it }
        val landed = survivors.flatMapTo(identitySet()) { it.arms }
        disjunctions.firstNotNullOfOrNull { bottomHeld(it, landed) }?.let { return it }
        // What survives holding a ⊥ said already makes the meet ⊥ as an arm holding one does: no default is taken past it (SPEC §3.4, §12.2).
        survivors.firstNotNullOfOrNull { survivor ->
            heldIn(survivor.value, landing = true)?.let { survivor.value to it }
        }?.let { (value, held) ->
            meet.setAsideAsRead(Thunk.buildingPath().orEmpty(), value)
            return Bottom.unsaid(held)
        }
        if (survivors.isEmpty()) return noneSurvive()
        val surviving = survivors.map { Arm(Thunk.of(it.value), isDefault = false, it.marks) }
        val arms = withDefaultsDecided(mergedArms(surviving, budget, meet.readToCompare))
        // One survivor keeps the role the meet gave it, not that of where the disjunction is written (SPEC §3.2).
        if (arms.size == 1) return arms[0].thunk.force()
        val twoMarks = if (arms.count { it.isDefault } <= 1) null else ambiguity ?: twoDefaultsSurvive(arms.filter { it.isDefault }, claims)
        // What a meet makes is written nowhere: a later refutation is said where it is judged (SPEC §12.2).
        return DisjunctionValue(arms, Span.SYNTHETIC, role, twoMarks, madeAt = disjunctions.first().notedAt)
    }

    /** ⊥, unsaid, where [value] holds a malformed entry for a field [among] admits, in it or a definition it names (SPEC §12.2). */
    private fun malformedHeld(value: Value, among: (String) -> Boolean = { true }): Bottom? {
        val keyed = value as? KeyedValue ?: return null
        val malformed =
            knownOf(keyed.fields).entries.firstOrNull { (key, field) -> field.isWrittenOnlyByMalformedEntries && among(key) } ?: return null
        return (read(keyed, malformed.value.thunk) as? Bottom)?.let { Bottom.unsaid(it.error) }
    }

    /** ⊥, unsaid, where an arm of [disjunction] holds a ⊥, but a field reading names in an arm [landed] is read in place (SPEC §3.5). */
    private fun bottomHeld(disjunction: DisjunctionValue, landed: Set<Arm>): Bottom? {
        val held = disjunction.arms.firstNotNullOfOrNull { arm -> heldIn(arm.thunk.force(), landing = arm in landed) } ?: return null
        meet.setAsideAsRead(Thunk.buildingPath().orEmpty(), disjunction)
        return Bottom.unsaid(held)
    }

    /** The ⊥ [arm] holds at any depth, but a malformed entry's or a read of a field it leaves missing (SPEC §12.2). */
    private fun heldIn(arm: Value, landing: Boolean, seen: MutableSet<Value> = identitySet()): TreadleError? {
        if (!seen.add(arm) || !budget.step()) return null
        meet.bottomTail(arm)?.let { return it.error }
        fun heldInValue(value: Value?): TreadleError? = when (value) {
            is Bottom -> value.error.takeUnless { it.missingField != null || it.isUnbound }
            is KeyedValue, is ListValue -> heldIn(value, landing, seen)
            is DisjunctionValue -> value.arms.firstNotNullOfOrNull { arm -> heldIn(arm.thunk.force(), landing = false, seen) }
            else -> null
        }
        if (arm is ListValue) return arm.itemThunks.firstNotNullOfOrNull { item -> heldInValue(read(arm, item)) }
        val keyed = arm as? KeyedValue ?: return null

        // What is written, never decided: what generators would give an arm a meet refuses by its kind is not read (SPEC §7.4).
        fun heldInFields(container: KeyedValue): TreadleError? = knownOf(container.fields).values.firstNotNullOfOrNull { field ->
            val waits = landing && container.role == Role.CLAIM && field.readInContainer?.readsAsWritten == false
            if (waits || field.isWrittenOnlyByMalformedEntries) null else heldInValue(read(container, field.thunk))
        }
        // A claim's arm that lands decides its entries where it lands; any other, as it is written (SPEC §3.5, §7.3, §12.2).
        val decidedAsWritten = !landing || keyed.role != Role.CLAIM
        return (if (decidedAsWritten) Thunk.comparing { listOfNotNull(generatorFault(keyed)) }?.firstOrNull()?.error else null)
            ?: heldInFields(keyed)
            ?: keyed.keyRules.firstNotNullOfOrNull { rule -> (rule.shapeThunk?.let(meet.readToCompare) as? Bottom)?.error }
            ?: (keyed as? StructValue)?.conditionals?.firstNotNullOfOrNull { requirement ->
                (meet.readToCompare(requirement.shapeThunk) as? KeyedValue)?.let(::heldInFields)
            }
    }

    /** Values a deep look read whole and found no ⊥ in, at any depth: none refutes an arm, so none is read again (SPEC §3.4). */
    private val clean = identitySet<Value>()

    /** A deep look's walk: the values it reached, and whether what it read inside the value it is reading held a ⊥ or was left unread. */
    private class Look(val seen: MutableSet<Value> = identitySet()) {
        var unclean = false
    }

    /** What refutes [met], depth first: a ⊥ its meet introduced that no operand held, but a cycle or a demand for the load (SPEC §3.4). */
    private fun refutation(met: Value, operands: Lazy<List<Value>>, look: Look = Look()): Refutation? {
        if (met is Bottom) {
            look.unclean = true
            return Refutation.at(met.error).takeIf {
                met.error.code != ErrorCode.REFERENCE_CYCLE && met.error.code != ErrorCode.MISSING_REQUIRED &&
                    operands.value.none { it is Bottom }
            }
        }
        if (met in clean) return null
        if (!budget.step() || !look.seen.add(met)) {
            look.unclean = true
            return null
        }
        val outer = look.unclean
        look.unclean = false
        val found = lookInto(met, operands, look)
        if (!look.unclean) clean += met
        look.unclean = outer || look.unclean
        return found
    }

    /** What refutes [met] in its sequence's order, its definitions, its fields or its items (SPEC §3.4). */
    private fun lookInto(met: Value, operands: Lazy<List<Value>>, look: Look): Refutation? {
        // A sequence its settled order makes ⊥, where no operand was already (SPEC §3.3, §3.4).
        if (met is SequenceValue) {
            met.orderRefusal?.let { refusal ->
                look.unclean = true
                if (operands.value.none { it.alreadySaid }) return Refutation.at(refusal)
            }
        }
        // Narrowing forces fields: a discriminant's conflict is inside a lazy field meet. Where it is, is written only once one is found.
        fun refutes(place: Value?, held: Lazy<List<Value>>): Refutation? {
            if (place == null) look.unclean = true
            return place?.let { refutation(it, held, look) }
        }
        return budget.nested({
            look.unclean = true
            null
        }) {
            when (met) {
                // A malformed entry's field refutes no arm (SPEC §12.2); a definition the meet composed to ⊥ does (SPEC §3.4).
                is KeyedValue -> definitionRefuting(met, operands, look) ?: comparedFields(met).firstNotNullOfOrNull { (key, field) ->
                    if (field.isWrittenOnlyByMalformedEntries) {
                        look.unclean = true
                        null
                    } else {
                        refutes(read(met, field.thunk), lazy { operands.value.mapNotNull { heldAt(met, key, it) } })?.under(keyText(key))
                    }
                }
                // A tail is a list's further items, so it refutes as an item does.
                is ListValue -> {
                    fun at(index: Int?) = lazy {
                        operands.value.filterIsInstance<ListValue>().mapNotNull { list ->
                            (index?.let(list.itemThunks::getOrNull) ?: list.tailThunk)?.let { read(list, it) }
                        }
                    }
                    val item = met.itemThunks.withIndex().firstNotNullOfOrNull { (index, item) ->
                        refutes(read(met, item), at(index))?.under("[$index]")
                    }
                    item ?: met.tailThunk?.let { tail -> refutes(read(met, tail), at(null))?.under("[…]") }
                }
                else -> null
            }
        }
    }

    /** What refutes [met] in its definitions: one the meet composed to ⊥ where none of [operands] held a ⊥ of it (SPEC §3.4). */
    private fun definitionRefuting(met: KeyedValue, operands: Lazy<List<Value>>, look: Look): Refutation? {
        val definitions = (met as? StructValue)?.definitions ?: return null
        return definitions.entries.firstNotNullOfOrNull { (name, definition) ->
            val read = meet.readToCompare(definition.thunk)
            if (read == null || read is Bottom) look.unclean = true
            val composed = read as? Bottom ?: return@firstNotNullOfOrNull null
            val held = operands.value.mapNotNull { (it as? StructValue)?.definitions?.get(name)?.thunk?.let(meet.readToCompare) }
            Refutation.at(composed.error).takeIf { held.none { it is Bottom } }
        }
    }

    /** A ⊥ that the shape of a key rule of [container] claiming [key] is, which the field it judges holds, said already (SPEC §12.2). */
    private fun faultOfRules(container: KeyedValue, key: String): Bottom? =
        rulesClaiming(container.keyRules, key, budget).firstNotNullOfOrNull { rule -> rule.shapeThunk?.let(meet.readToCompare) as? Bottom }

    /** A field or item of [container]: a shape's read guarded, as it may describe a shape still being built (SPEC §3.2). */
    private fun read(container: Value, thunk: Thunk): Value? = if (container.role == Role.VOCABULARY) {
        meet.readToCompare(thunk)
    } else {
        thunk.force()
    }

    /** A ⊥ a conditional requirement of [container] supplies at [key], said where the requirement is written (SPEC §4.3, §12.2). */
    private fun faultOfRequirements(container: KeyedValue, key: String): Bottom? =
        (container as? StructValue)?.conditionals?.firstNotNullOfOrNull { requirement ->
            val body = meet.readToCompare(requirement.shapeThunk) as? StructValue
            body?.fields?.get(key)?.let { read(body, it.thunk) as? Bottom }
        }

    /** What [operand] holds at [met]'s field [key], read as [met] reads its own, or the ⊥ a key rule or requirement gives (SPEC §12.2). */
    private fun heldAt(met: KeyedValue, key: String, operand: Value): Value? {
        val keyed = operand as? KeyedValue ?: return null
        faultOfRequirements(keyed, key)?.let { return it }
        val field = keyed.fields[key] ?: return faultOfRules(keyed, key)
        if (field.readInContainer == null || settlingOf(met.fields)?.readsDefinitionFields != true) return read(operand, field.thunk)
        return read(met, field.readIn(liveView(definitions = (met as? StructValue)?.definitions.orEmpty()) { met.fields }, key).thunk)
    }
}

/** A code a choice of arms is refused by at the disjunction's field, and the term that refuses it, where it is known. */
private class Refused(val code: ErrorCode, val term: Value?)

/** The code every choice is refused by, the first the first choice's terms give, and the term that refuses each, where they write it alike
 * (SPEC §3.4). */
private fun sharedRefusal(refusals: List<List<Refused>>): Refused? {
    val code = refusals.firstOrNull()?.map { it.code }?.firstOrNull { code -> refusals.all { choice -> choice.any { it.code == code } } }
        ?: return null
    val terms = refusals.map { choice -> choice.first { it.code == code }.term }
    val term = terms.first()
    return Refused(code, term?.takeIf { terms.all { other -> other != null && valueText(other) == valueText(term) } })
}

/** What the arms of [arms] say of [offered] where they refuse it by one code, where it has words of its own. */
private fun sharedMessage(shared: Refused, offered: String, arms: String): String? {
    val by = shared.term?.let(::valueText) ?: arms
    return when (shared.code) {
        ErrorCode.TYPE_MISMATCH -> "$offered is not ${withArticle(arms)}"
        ErrorCode.OUT_OF_RANGE -> "$offered is outside $by"
        ErrorCode.PATTERN_MISMATCH -> "$offered does not match $by"
        else -> null
    }
}

/** What refutes an arm: the [path] below the disjunction's field where a fault is, and whether a shape [refused] a field there. */
internal class Refutation(val path: String, val refused: Boolean) {
    /** This, found in the field or item [segment] of what it refutes. */
    fun under(segment: String): Refutation = Refutation(pathThen(segment, path), refused)

    companion object {
        /** What [error] refutes: a refused field at its key, anything else at the field itself. */
        fun at(error: TreadleError): Refutation = Refutation(error.refusedKey?.let(::keyText).orEmpty(), error.refusedKey != null)
    }
}

/** A disjunction's arms as its errors name them, by their definitions or as values; at most four. */
internal fun armsText(disjunction: DisjunctionValue): String = armsTexts(listOf(disjunction)).single()

/** Each of [disjunctions]' arms as [armsText] writes them, containers written alike told apart across all of them. */
private fun armsTexts(disjunctions: List<DisjunctionValue>): List<String> =
    armsTexts(disjunctions, { it.thunk.force() }) { value -> armName(value) ?: valueText(value, byKeys = true) }

/** An arm by the definitions it was written against, `#circle & #labelled`, or a list by the one it was read as; null for none. */
private fun armName(value: Value): String? = when (value) {
    is StructValue -> value.provenance.takeIf { it.isNotEmpty() }?.joinToString(" & ") { "#${it.name}" }
    is ListValue -> value.definition?.let { "#$it" }
    else -> null
}

/** At most three container arms' faults below the disjunction's field, as ``#circle has no `lable` ``; [lacks] for unanswered demands. */
internal fun reasons(disjunction: DisjunctionValue, faults: List<Refutation?>, lacks: Boolean = false, refusedBy: String? = null): String? {
    fun verb(fault: Refutation, every: Boolean) = when {
        lacks -> if (every) "every arm lacks" else "lacks"
        fault.refused -> if (every) "no arm has" else "has no"
        else -> if (every) "every arm refuses" else "refuses"
    }
    val given = faults.withIndex().mapNotNull { (index, fault) ->
        val arm = disjunction.arms[index].thunk.force()
        fault?.takeIf { it.path.isNotEmpty() && (arm is KeyedValue || arm is ListValue) }?.let { IndexedValue(index, it) }
    }
    val first = given.firstOrNull()?.value ?: return null
    if (given.size == disjunction.arms.size && given.all { (_, fault) -> fault.path == first.path && fault.refused == first.refused }) {
        if (refusedBy != null && first.refused) return "$refusedBy refuses ${quoted(first.path)}"
        return "${verb(first, every = true)} ${quoted(first.path)}"
    }
    val said = given.take(MOST_REASONS + 1).map { (index, fault) ->
        val arm = armName(disjunction.arms[index].thunk.force()) ?: "arm ${index + 1}"
        when {
            refusedBy != null && fault.refused -> "$refusedBy refuses ${quoted(fault.path)}"
            refusedBy != null -> "$arm's ${quoted(fault.path)} is refused"
            else -> "$arm ${verb(fault, every = false)} ${quoted(fault.path)}"
        }
    }
    return listed(said, MOST_REASONS)
}

private const val THE_ARMS = "the arms"
private const val MOST_REASONS = 3
private const val MOST_DEFAULTS = 3

/** Among a chain's shapes: each arm a shape, or naming no field, as a scalar or `_` does (SPEC §3.3, §3.4). */
internal val DisjunctionValue.isOfShapes: Boolean
    get() = arms.all { it.thunk.force().let { arm -> arm.role == Role.VOCABULARY || arm is ScalarValue || arm is Top } }

/** A shape among a chain's terms: vocabulary, a constraint or a disjunction of shapes, wherever it is written (SPEC §3.4, §12.2). */
internal val Value.isShapeTerm: Boolean
    get() = when (this) {
        is DisjunctionValue -> isOfShapes
        is PatternValue -> !isDatum
        is ConstraintValue -> true
        else -> role == Role.VOCABULARY
    }
