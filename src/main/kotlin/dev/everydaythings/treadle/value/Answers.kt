package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.tailPath
import java.util.IdentityHashMap

/** Whether it answers a demand (SPEC §4.3); a shape that holds itself answers nothing through itself. */
internal val Value.answers: Boolean
    get() = when (this) {
        is Bottom, is Top, is Awaiting -> false
        is ScalarValue, is FormulaValue, is FunctionValue -> true
        is PatternValue -> isDatum
        is ConstraintValue -> false
        is KeyedValue -> role == Role.CLAIM || answering(this) {
            if (fields.isEmpty()) return@answering isWrittenEmpty
            val armed = armedFields
            var present = isWrittenEmpty
            for ((key, field) in fields) {
                val value = field.thunk.force()
                val answered = value.answers || value.alreadySaid
                if ((field.isRequired || key in armed) && !answered) return@answering false
                if (answered) present = true
            }
            present
        }
        is ListValue -> (itemThunks.isNotEmpty() || tailThunk == null) &&
            (role == Role.CLAIM || answering(this) { itemThunks.all { it.force().let { item -> item.answers || item.alreadySaid } } })
        is DisjunctionValue -> answering(this) {
            val defaults = defaults
            defaults.size == 1 && defaults[0].thunk.force().answers
        }
    }

/** The conditional requirements this struct arms: each that holds in its declared fields, whose field holds an answer (SPEC §4.3). */
internal fun StructValue.armedConditionals(): List<ConditionalRequirement> {
    if (conditionals.isEmpty()) return emptyList()
    val declared = declaredIn(fields)
    return conditionals.filter { it.holdsIn(declared) && fields[it.whenPresent]?.thunk?.force()?.answers == true }
}

/** The fields the conditional requirements this container arms require, beside those it requires itself (SPEC §4.3). */
internal val KeyedValue.armedFields: Set<String>
    get() = (this as? StructValue)?.armedConditionals()?.flatMapTo(hashSetOf()) { requirement ->
        (requirement.shape as? StructValue)?.fields?.filterValues { it.isRequired && !it.isWrittenOnlyByMalformedEntries }?.keys.orEmpty()
    }.orEmpty()

/** ⊥ by its own error: ⊥, a disjunction reading makes ⊥ (SPEC §3.4) or a sequence its order does; what meets or reads it says no more. */
internal val Value.alreadySaid: Boolean
    get() = when (this) {
        is Bottom -> true
        is DisjunctionValue -> readFault != null
        is SequenceValue -> orderRefusal != null
        else -> false
    }

/** Why this sequence's contributions do not meet once it settles (`sequence-order`, SPEC §3.3, §7.2); null where they do. */
internal val SequenceValue.orderRefusal: TreadleError?
    get() = settlingOf(fields)?.let { settling ->
        settling.settle()
        settling.refusal
    }

/** Whether [this] is what a claim leaves missing: no answer, nor a ⊥ that says why; undecided while its answer is asked (SPEC §3.5). */
internal val Value.leftMissing: Boolean get() = !alreadySaid && Walk.here().asked?.isJudging(this) != true && !answers

/** Whether every claim [value] holds, as far as it is read, answers each field it demands: none still to read, nor one a conditional
 * requirement or a generator may yet demand (SPEC §4.3). */
internal fun answersAsBuilt(value: Value): Boolean {
    val seen = identitySet<Value>()
    val toVisit = arrayListOf(value)
    while (toVisit.isNotEmpty()) {
        val next = toVisit.removeLast()
        if (next.role != Role.CLAIM || !seen.add(next)) continue
        when (next) {
            is ListValue -> for (item in next.itemThunks) {
                if (!item.isForced) return false
                toVisit += item.force()
            }
            is KeyedValue -> {
                if (settlingOf(next.fields)?.unrun.orEmpty().isNotEmpty() ||
                    (next as? StructValue)?.conditionals?.isNotEmpty() == true
                ) {
                    return false
                }
                for (field in next.fields.values) {
                    if (!field.thunk.isForced) return false
                    val held = field.thunk.force()
                    if (field.isRequired && !held.answers && !held.alreadySaid) return false
                    toVisit += held
                }
            }
            else -> Unit
        }
    }
    return true
}

/** A claim's data: what it writes, the definitions it holds, and what its shapes give it, each field as [read] reads it (SPEC §3.4). */
internal fun dataOf(value: Value, read: (String, Binding) -> Value): Value = when {
    value.role == Role.VOCABULARY -> value.heldByClaim()
    value is KeyedValue -> {
        val fields = LinkedHashMap<String, Binding>()
        for ((key, field) in value.fields) {
            if (field.refusal != null) continue
            val held = read(key, field)
            if (held.answers || held.alreadySaid) fields[key] = Binding(Thunk.lazy { dataOf(held, read) })
        }
        if (value is StructValue) StructValue(fields, definitions = value.definitions) else SequenceValue(fields)
    }
    value is ListValue -> value.copy(
        itemThunks = value.itemThunks.map { item ->
            Thunk.lazy { dataOf(item.force(), read) }
        },
        tailThunk = null,
    )
    else -> value
}

/** What reading the disjunction says where that is ⊥: a ⊥ an arm holds, said where it was, or two marks, no default (SPEC §3.4, §12.2). */
internal val DisjunctionValue.readFault: TreadleError?
    get() = heldFault ?: ambiguity

/** The first ⊥ [arms] hold, at any depth, read without closing a cycle, a refused field among them; a cycle is no fault of theirs, nor a read
 * of a field an arm leaves missing, a demand the load judges (SPEC §3.4, §3.5). */
internal fun faultHeldIn(arms: List<DisjunctionValue.Arm>): TreadleError? {
    var fault: TreadleError? = null
    walkHeld(arms.map { it.thunk }) { bottom ->
        (bottom.error.code != ErrorCode.REFERENCE_CYCLE && bottom.error.missingField == null).also { if (it) fault = bottom.error }
    }
    return fault
}

/** Whether [arms] hold a ⊥ that is said, at any depth, a cycle's among them, but a read of a field an arm leaves missing (SPEC §3.5, §12.2). */
internal fun holdsBottom(arms: List<DisjunctionValue.Arm>): Boolean = walkHeld(arms.map { it.thunk }) { bottom -> !bottom.error.silent }

/** Whether [start] or what it holds, breadth first and closing no cycle, holds a ⊥ [stop] takes. */
private inline fun walkHeld(start: List<Thunk>, stop: (Bottom) -> Boolean): Boolean {
    val seen = identitySet<Value>()
    val queue = ArrayDeque(start)
    while (queue.isNotEmpty()) {
        val value = Thunk.comparing { queue.removeFirst().force() } ?: continue
        if (!seen.add(value)) continue
        when (value) {
            is Bottom -> if (stop(value)) return true
            is KeyedValue -> {
                generatorFault(value)?.let { if (stop(it)) return true }
                for ((key, field) in value.fields) {
                    // A claim's field a closed shape refuses is ⊥ (SPEC §4.2), a malformed entry's aside (SPEC §12.2).
                    val refusal = field.refusal?.takeIf { value.role == Role.CLAIM }
                    if (refusal != null && stop(Bottom(refusal.refusing(key, field)))) return true
                    queue.add(field.thunk)
                }
            }
            is ListValue -> {
                queue.addAll(value.itemThunks)
                value.tailThunk?.let(queue::add)
            }
            is DisjunctionValue -> value.arms.mapTo(queue) { it.thunk }
            else -> Unit
        }
    }
    return false
}

/** The arm a disjunction is read as: its one default, or its one arm — null while it has none, or reading it is ⊥ (SPEC §3.4). */
internal val DisjunctionValue.chosen: Value?
    get() {
        if (readFault != null) return null
        val defaults = defaults
        return when {
            defaults.size == 1 -> defaults[0].thunk.force()
            arms.size == 1 -> arms[0].thunk.force()
            else -> null
        }
    }

/** [value] with a disjunction's default taken, and that default's, while it is one; ⊥ where reading one is. */
internal fun resolveDefault(value: Value): Value {
    if (value !is DisjunctionValue) return value
    value.readFault?.let { return Bottom(it) }
    return value.chosen?.let(::resolveDefault) ?: value
}

/** Data a shape gives, which an edit of its claim replaces (SPEC §9): an answer, but not a declared function. */
internal val Value.given: Boolean get() = answers && this !is FunctionValue

/** Whether a definition's value gives a claim no data: no field, item or arm of it, at any depth, is a value it gives (SPEC §12.1) that holds
 * data, an arm of a disjunction giving its own and a function none; one that reaches a value still being built may give some (SPEC §3.2, §3.4). */
internal fun onlyDescribes(value: Value): Boolean = Thunk.comparing { !DataGiven().holds(value) } ?: false

/** Whether values hold data a shape gives a claim, each worked out once; a value met again on its own path holds none. */
private class DataGiven {
    private val known: MutableMap<Value, Boolean> = IdentityHashMap()
    private val onPath = identitySet<Value>()

    fun holds(held: Value): Boolean = when {
        held is FunctionValue -> false
        held is DisjunctionValue -> once(held) { held.arms.any { holds(it.thunk.force()) } }
        held is KeyedValue && held.role == Role.VOCABULARY ->
            if (held.isWrittenEmpty) held.answers else once(held) { held.fields.values.any { gives(it.thunk.force()) } }
        held is ListValue && held.role == Role.VOCABULARY ->
            (held.itemThunks.isEmpty() && held.tailThunk == null) || once(held) { held.itemThunks.any { gives(it.force()) } }
        else -> held.answers
    }

    private fun gives(held: Value): Boolean = if (held is DisjunctionValue) holds(held) else held.given && holds(held)

    private inline fun once(held: Value, decide: () -> Boolean): Boolean {
        known[held]?.let { return it }
        if (!onPath.add(held)) return false
        try {
            return decide().also { known[held] = it }
        } finally {
            onPath.remove(held)
        }
    }
}

/** Whether writing `=` would replace [earlier] with [later] (SPEC §9): one is a claim, the other a claim's value or data a shape gives. */
internal fun replaceable(earlier: Value, later: Value): Boolean =
    (earlier.role == Role.CLAIM || later.role == Role.CLAIM) && (earlier.role == Role.CLAIM || earlier.given) &&
        (later.role == Role.CLAIM || later.given)

/** [field] of [container] as a read sees it, what shapes give a claim as [take] takes it. */
internal fun readOf(container: Value, field: Binding, take: (Value) -> Value): Value =
    if (container.role == Role.CLAIM) readInClaim(field, take) else field.thunk.force()

/** A claim's [field] as a read sees it: what its shapes give as [take] takes it, and what a shape fixed, unrestated, as the claim's, unless
 * given through itself (SPEC §3.2, §3.4, §12.1). */
internal fun readInClaim(field: Binding, take: (Value) -> Value): Value {
    val taken = take(field.thunk.force())
    return if (field.isUnfilled && taken.given && !givesItself(taken)) taken.heldByClaim() else taken
}

/** Whether what [value] gives comes to it again: back to a value it gave, or to a value of a definition it is a value of where that definition gives a value on its own; a field that only describes gives nothing (SPEC §3.2, §12.1). */
internal fun givesItself(value: Value, judged: Judgements<Unit> = Judgements(onCycle = true)): Boolean =
    anyShapeGiven(value, { shape, decide -> judged.judge(shape, Unit, decide) }) { shape ->
        givingDefinitions(shape).any { givenBelow(shape, it) }
    }

/** Whether a value [container] gives is again a value of [definition]. */
private fun givenBelow(container: KeyedValue, definition: Definition): Boolean {
    val reached: MutableSet<Value> = identitySet()
    return container.fields.values.any { field ->
        field.thunk.force().let { held ->
            held.given && anyShapeGiven(held, { shape, decide -> reached.add(shape) && decide() }) { definition in givingDefinitions(it) }
        }
    }
}

/** Whether a shape [value] gives, itself or one it gives at any depth, passes [test]; [entering] decides each shape the walk reaches. */
private fun anyShapeGiven(
    value: Value,
    entering: (shape: KeyedValue, decide: () -> Boolean) -> Boolean,
    test: (KeyedValue) -> Boolean,
): Boolean {
    fun through(held: Value): Boolean = held.given && anyShapeGiven(held, entering, test)
    return when (val given = (value as? DisjunctionValue)?.chosen ?: value) {
        is ListValue -> given.itemThunks.any { through(it.force()) }
        is KeyedValue ->
            given.role == Role.VOCABULARY &&
                entering(given) { test(given) || given.fields.values.any { through(it.thunk.force()) } }
        else -> false
    }
}

/** The definitions a struct was written against whose own shapes give a value. */
private fun givingDefinitions(container: KeyedValue): List<Definition> =
    (container as? StructValue)?.provenance.orEmpty().filter { it.givesOnItsOwn }

/** A value a shape fixed, as the claim given it holds it: its data at every depth and the functions it declares, nothing that describes,
 * written nowhere (SPEC §7.1, §12.1). */
internal fun Value.heldByClaim(): Value = when {
    role == Role.CLAIM || this is FunctionValue -> this
    this is DisjunctionValue -> chosen?.heldByClaim() ?: this
    this is StructValue -> StructValue(heldByClaim(fields), role = Role.CLAIM)
    this is SequenceValue -> SequenceValue(heldByClaim(fields), role = Role.CLAIM)
    this is ListValue -> copy(
        itemThunks = itemThunks.map { item -> Thunk.lazy { item.force().heldByClaim() } },
        tailThunk = null,
        span = Span.SYNTHETIC,
        role = Role.CLAIM,
        madeAt = null,
    )
    else -> withRole(Role.CLAIM)
}

private fun heldByClaim(fields: Map<String, Binding>): Map<String, Binding> = fields.filterValues {
    // A field ⊥ in the shape is ⊥ in the claim too, read as said already (SPEC §12.2).
    it.thunk.force().let { value -> value.alreadySaid || value is FunctionValue || value.given && !givesItself(value) }
}.mapValuesTo(LinkedHashMap(fields.size)) { (key, field) ->
    Binding(
        Thunk.lazy(name = field.thunk.name ?: key, span = field.span) { field.thunk.force().heldByClaim() },
        docs = field.docs,
        places = FieldPlaces(span = field.span),
    )
}

/** Whether [value] answers, asked of a value that may share parts or hold itself: once per value in a question; re-entered, it does not. */
private inline fun answering(value: Value, crossinline decide: () -> Boolean): Boolean {
    val walk = Walk.here()
    walk.asked?.let { asked -> return asked.judge(value, Unit) { decide() } }
    val question = Judgements<Unit>(onCycle = false)
    walk.asked = question
    try {
        return question.judge(value, Unit) { decide() }
    } finally {
        walk.asked = null
    }
}
