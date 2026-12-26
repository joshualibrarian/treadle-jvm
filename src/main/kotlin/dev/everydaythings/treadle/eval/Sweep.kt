package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Fault
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.annotationPath
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.Refutation
import dev.everydaythings.treadle.lattice.armsText
import dev.everydaythings.treadle.lattice.firstWritten
import dev.everydaythings.treadle.lattice.lackingBeyondShared
import dev.everydaythings.treadle.lattice.reasons
import dev.everydaythings.treadle.lattice.withDefaultsDecided
import dev.everydaythings.treadle.lattice.withFields
import dev.everydaythings.treadle.lattice.within
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.quotedKey
import dev.everydaythings.treadle.tailPath
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConditionalRequirement
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.Containment
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.Judgements
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.ValueWalk
import dev.everydaythings.treadle.value.alreadySaid
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.armedConditionals
import dev.everydaythings.treadle.value.chosen
import dev.everydaythings.treadle.value.containsItself
import dev.everydaythings.treadle.value.dataOf
import dev.everydaythings.treadle.value.declaredIn
import dev.everydaythings.treadle.value.declares
import dev.everydaythings.treadle.value.given
import dev.everydaythings.treadle.value.givesItself
import dev.everydaythings.treadle.value.holdsBottom
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.knownOf
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.namesKeys
import dev.everydaythings.treadle.value.notedAt
import dev.everydaythings.treadle.value.path
import dev.everydaythings.treadle.value.readFault
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.valueText
import java.util.IdentityHashMap
import java.util.Objects

/** Whether this field holds its shape's own thunk: only shapes wrote it, and its shape reads no name, so a claim shares it (SPEC §3.5). */
private val Binding.holdsShapesThunk: Boolean get() = isUnfilled && operands.any { it.thunk === thunk }

/** [field], at [path], holding [value], missing where said at [span]. */
internal fun missingAt(path: String, field: Binding, value: Value, span: Span): TreadleError {
    val demand = listOf(TreadleError.Related("the demand", field.demandAt))
    return TreadleError(ErrorCode.MISSING_REQUIRED, hasNoValue(field, value), span, demand).of(path)
}

/** What a read of a name found in the nearest field declaring it, one only shapes write and nothing fills: that declaration (SPEC §3.5). */
internal class Capture(val found: String, val declaration: TreadleError.Related)

/** What a read of [name] found in [field], where only shapes write it and nothing fills it; else null. */
internal fun capturedBy(name: String, field: Binding?): Capture? {
    if (field == null || !field.isUnfilled) return null
    val declared = field.operands.firstOrNull { it.kind == Operand.Kind.TEMPLATE }?.entry ?: return null
    val owner = declared.thunk.writtenAt?.removeSuffix(pathJoin("", name))?.removeSuffix(".")?.takeIf { it.isNotEmpty() } ?: return null
    return Capture(
        "${quoted(name)} here is ${quoted(owner)}'s ${quoted(name)}, which nothing fills",
        TreadleError.Related("the declaration it finds", declared.span),
    )
}

/** What a missing-required error says of [field], holding [value]: what its shape requires, or what a claim wrote there. */
private fun hasNoValue(field: Binding, value: Value): String = "has no value${requiring(value, claimWrote = !field.isUnfilled)}"

/** ` — its shape requires #int`, or ` — it holds the constraint #int` where a claim wrote what [value] holds. */
private fun requiring(value: Value, claimWrote: Boolean = false): String = when {
    claimWrote && value.saysWhatItRequires -> " — it holds the constraint ${demanded(value)}"
    else -> " — its shape requires ${demanded(value)}"
}

/** What a demand of [value] requires, as written: `a value` where it is `_` (SPEC §4.3). */
private fun demanded(value: Value): String = if (value is Top || value is Awaiting) "a value" else valueText(value, byKeys = true)

/** Whether a missing-required error names what [this] requires: a container naming a key, a disjunction, a type or a constraint. */
private val Value.saysWhatItRequires: Boolean
    get() = (this is KeyedValue && namesKeys) || this is DisjunctionValue || this is ConstraintValue || this is ConjunctionValue

/** Whether [key] of [container] is a facet's key it stamps what it holds with. */
private fun stampsWith(container: Value, key: String): Boolean = (container as? StructValue)?.stamps?.any { it.key == key } == true

/** Where a field's demand is noted: the declaration that demands it (SPEC §4.3). */
private val Binding.demandAt: Span get() = span

/** Where this field's unanswered demands are said: its edit, its last claim, else [holder], nowhere for host data (SPEC §4.3, §12.2). */
private fun Binding.unansweredAt(holder: Span? = null): Span = if (lastEdit != null) span else claimedAt.lastOrNull() ?: holder ?: span

/** The checks that wait for every fragment: demands, conditional requirements, ⊥s and stray annotations. */
internal class Sweep private constructor(
    private val errors: Errors,
    private val budget: Budget,
    private val meet: Meet,
    /** Where what only verification reports is said: a demand left unanswered, a read no one can tell apart (SPEC §12.2). */
    private val held: Errors,
    /** Each disjunction settled, by what it settled on, shared with the sweep that judges an arm's demands. */
    private val settledDisjunctions: MutableMap<Value, Value>,
    /** The path of the disjunction whose arm this sweep judges, which [saidMissing] are said below. */
    private val below: String = "",
    /** A host's meet's: what has no place, as a value the host built, is said at none (SPEC §12.6). */
    private val forHost: Boolean = false,
    /** A run's formulas, which read what a choice's arms hold at the run; none at load (SPEC §3.4, §10.4). */
    private val formulas: Formulas? = null,
) {
    constructor(errors: Errors, budget: Budget, meet: Meet, held: Errors = errors, forHost: Boolean = false, formulas: Formulas? = null) :
        this(errors, budget, meet, held, IdentityHashMap(), forHost = forHost, formulas = formulas)

    /** A sweep that says what it finds to [errors], sharing this one's settled disjunctions, of an arm of the disjunction at [below]. */
    private fun childSweep(errors: Errors, below: String) =
        Sweep(errors, budget, meet, errors, settledDisjunctions, below, formulas = formulas)

    /** The claims on containment rings, each ⊥ by its ring (SPEC §3.2). */
    private val containment = Containment { true }

    /** The paths, below [below], of the fields this sweep said missing, in the order it said them. */
    private val saidMissing = linkedSetOf<String>()

    /** Each value whose demands were judged, by any of this sweep's calls. */
    private val demandsWalk = ValueWalk(budget)

    /** Definitions the walk for ⊥s met inside a container, each once, in order, at their paths, for [sweepNested]. */
    private val nestedDefinitions = arrayListOf<Pair<String, Definition>>()
    private val nestedDefinitionsSeen: MutableSet<Definition> = identitySet()

    /** Each edit's value any walk reached, by where the edit is written: a ring through one is the edit's, however reached (SPEC §9). */
    private val editValues: MutableMap<Value, Span> = IdentityHashMap()

    /** Demands are judged when the load is whole, so fragments may answer each other's (SPEC §4.3); vocabulary demands nothing. */
    fun checkRequired(value: Value, writtenAt: Span? = null) = checkRequired(value, path = "", missing = emptySet(), writtenAt = writtenAt)

    /** [value] as the load's last sweep settles it: each disjunction narrowed by the demands its arms leave (SPEC §3.4, §4.3). */
    fun settle(value: Value, path: String = ""): Value {
        val settled = settledOf(value, path, value.span)
        checkRequired(settled)
        settleUndecided(settled)
        return settled
    }

    /** [missing] were said above, and [writtenAt] is where a claim last wrote the field holding [value]. */
    private fun checkRequired(value: Value, path: String, missing: Set<String>, writtenAt: Span?) {
        // A ⊥ demands nothing, a sequence its order makes ⊥ included (SPEC §12.2).
        if (value.alreadySaid) return
        demandsWalk.into(value, isRoot = path.isEmpty()) {
            when (value) {
                // A definition's fields are required in a sequence as in a struct (SPEC §4.3).
                is KeyedValue -> demands(value, path, missing, writtenAt)
                is ListValue -> value.itemThunks.forEachIndexed { index, item ->
                    checkRequired(
                        settledOf(item.force(), itemPath(path, index), writtenAt ?: value.span),
                        itemPath(path, index),
                        missing,
                        writtenAt,
                    )
                }
                // A choice whose arms all lack a field is judged as the arm its default decides (SPEC §3.4, §4.3).
                is DisjunctionValue -> if (value.lacking) {
                    value.defaults.singleOrNull()?.let { checkRequired(it.thunk.force(), path, missing, writtenAt) }
                }
                else -> Unit
            }
        }
    }

    /** What shapes give, as a claim takes it; a disjunction left undecided, narrowed to the arms that answer every demand (SPEC §3.4). */
    private fun settledOf(value: Value, path: String, span: Span): Value {
        val given = meet.taking.of(value) { claims -> settledOf(claims, path, span) }
        if (given !is DisjunctionValue || holdsBottom(given.arms)) return given
        settledDisjunctions[given]?.let { return it }
        // Met again inside its own arms, it is unchanged.
        settledDisjunctions[given] = given
        return Thunk.buildingAt(path) { narrowed(given, path, span) }.also { settledDisjunctions[given] = it }
    }

    /** Settles each disjunction [value] holds in place, so the host and run-time formulas read what the sweep judged. */
    private fun settleUndecided(value: Value) {
        if (settledDisjunctions.isEmpty() && meet.taking.tookNothing) return
        val walk = ValueWalk(budget)
        fun settle(container: Value, path: String, span: Span, isRoot: Boolean = false) {
            if (container !is KeyedValue && container !is ListValue || container.role == Role.VOCABULARY) return
            walk.into(container, isRoot) {
                fun read(thunk: Thunk, path: String, span: Span) {
                    if (!thunk.isForced) return
                    val held = thunk.force()
                    val settled = withShapesFieldsSettled(settledOf(held, path, span), path, span)
                    if (settled !== held) thunk.decide(settled)
                    settle(settled, path, span)
                }
                when (container) {
                    // A field no shape admits is ⊥ by its refusal, and decides nothing (SPEC §3.4, §12.2).
                    is KeyedValue -> for ((key, field) in container.fields) {
                        if (!field.holdsShapesThunk &&
                            field.refusal == null
                        ) {
                            read(field.thunk, pathJoin(path, key), field.unansweredAt(span))
                        }
                    }
                    is ListValue -> container.itemThunks.forEachIndexed { index, item -> read(item, itemPath(path, index), span) }
                    else -> Unit
                }
            }
        }
        settle(value, "", value.span, isRoot = true)
    }

    /** [value], a claim, as a copy where a field holding its shape's own thunk settles to another value: a shape's is never decided. */
    private fun withShapesFieldsSettled(value: Value, path: String, span: Span): Value {
        if (value !is KeyedValue || value.role != Role.CLAIM) return value
        var fields: MutableMap<String, Binding>? = null
        for ((key, field) in value.fields) {
            if (!field.holdsShapesThunk || !field.thunk.isForced) continue
            val held = field.thunk.force()
            val settled = settledOf(held, pathJoin(path, key), field.unansweredAt(span))
            if (settled === held) continue
            val holding = fields ?: LinkedHashMap(value.fields).also { fields = it }
            holding[key] = field.copy(thunk = Thunk.of(settled), readInContainer = null)
        }
        return fields?.let(value::withFields) ?: value
    }

    /** [disjunction] with each arm dropped that leaves a demand unanswered which another arm does not, ⊥ where a claim's is left
     *  undecided (SPEC §3.4, §4.3). */
    private fun narrowed(disjunction: DisjunctionValue, path: String, span: Span): Value {
        val faults = arrayOfNulls<Refutation>(disjunction.arms.size)
        var failsAtRun = false
        val values = disjunction.arms.map { it.thunk.force() }
        val judged = values.map { value ->
            if (value !is KeyedValue || value.role != Role.CLAIM) return@map Judged(emptyList(), emptyList())
            val armErrors = Errors()
            val armSweep = childSweep(armErrors, below = path)
            armSweep.checkRequired(value, path, emptySet(), null)
            Judged(armSweep.saidMissing.toList(), armErrors.all)
        }
        val beyond = lackingBeyondShared(judged.map { it.missing })
        val kept = disjunction.arms.filterIndexed { index, _ ->
            val value = values[index]
            // At a run, an arm a formula it holds makes ⊥ drops (SPEC §3.4, §10.4).
            formulas?.let { run -> formulaIn(value) { run.evaluateAtRun(it) is Bottom } }?.let { failing ->
                failsAtRun = true
                faults[index] = Refutation(fieldWithin(path, failing.path), refused = false)
                return@filterIndexed false
            }
            if (value !is KeyedValue || value.role != Role.CLAIM) return@filterIndexed true
            faults[index] = (beyond[index] ?: judged[index].missing.firstOrNull())?.let { Refutation(it, refused = false) }
            beyond[index] == null && judged[index].errors.all { it.code == ErrorCode.MISSING_REQUIRED }
        }
        val why = if (failsAtRun) "holds what this run answers" else "has a value for every field it requires"
        val narrowed = when {
            kept.size == disjunction.arms.size -> disjunction
            kept.isEmpty() -> Bottom.judging(
                ErrorCode.NO_DISJUNCT,
                span,
                "no arm of ${armsText(disjunction)} $why",
                listOf(TreadleError.Related("the arms", disjunction.notedAt)),
                hint = reasons(disjunction, faults.toList(), lacks = !failsAtRun),
            )
            kept.size == 1 -> kept[0].thunk.force()
            else -> withDefaultsDecided(kept).let { arms ->
                disjunction.copy(
                    arms = arms,
                    ambiguity = disjunction.ambiguity.takeIf { arms.count { it.isDefault } > 1 },
                )
            }
        }
        val settled = decided(narrowed, path, span)
        val lacks = kept.firstOrNull()?.let { first -> judged[disjunction.arms.indexOfFirst { it === first }].missing }.orEmpty()
        return if (settled is DisjunctionValue && lacks.isNotEmpty()) settled.copy(lacking = true) else settled
    }

    /** What judging an arm's demands found: the paths below the disjunction it leaves unanswered, and every error it said. */
    private class Judged(val missing: List<String>, val errors: List<TreadleError>)

    /** [value] decided: arms agreeing on data as the first, ⊥ where they differ and no default; at load a formula where an arm holds
     *  one, which a run decides (SPEC §3.4, §10.4). */
    private fun decided(value: Value, path: String, span: Span): Value {
        if (value !is DisjunctionValue || value.ambiguity != null || value.defaults.isNotEmpty()) return value
        val arms = value.arms.map { it.thunk.force() }
        // One that holds a claim on a containment ring is ⊥ by the ring, which the walk for ⊥s says (SPEC §3.2).
        if (arms.none { it.role == Role.CLAIM } || containment.reachesRing(value)) return value
        if (formulas == null) {
            formulaIn(value)?.let { held ->
                return FormulaValue(held.body, held.scope, value.span, Role.CLAIM, path = path, writtenAt = held.writtenAt, choice = value)
            }
        }
        if (agree(arms)) return arms[0]
        return Bottom.judging(
            ErrorCode.UNDECIDED,
            span,
            "nothing chooses among ${armsText(value)}, and none is the default — narrow it to one, or mark one `*`",
            listOf(TreadleError.Related("the arms", value.notedAt)),
        )
    }

    /** Whether [arms] give the same data, so nothing is left to choose; a shape's arm holds none (SPEC §3.4). */
    private fun agree(arms: List<Value>): Boolean = arms.none { it.role == Role.VOCABULARY } &&
        meet.taking.agree(
            arms.map { arm ->
                dataOf(arm) { key, field ->
                    settledOf(field.thunk.force(), key, field.unansweredAt()).let { held ->
                        if (held is FormulaValue && formulas != null) formulas.evaluateAtRun(held) else held
                    }
                }
            },
        )

    /** Whether a required field's value waits only on names left unanswered around it (SPEC §3.5). */
    private inner class WaitsOnMissing(private val unanswered: Set<String>) {
        private val judgements = Judgements<Missing>(onCycle = false)

        /** Whether [value], held by the field [key], waits only on the other unanswered fields. */
        fun only(value: Value, key: String): Boolean = waitsOnly(value, Missing(outer = null, open = emptySet(), key = key))

        private fun waitsOnly(value: Value, missing: Missing): Boolean = when {
            value is Top -> false
            value is Awaiting -> value.names.any { missing.contains(it) }
            value.role != Role.VOCABULARY || value.answers -> false
            else -> judgements.judge(value, missing) {
                budget.step() && when (value) {
                    is KeyedValue -> openFieldsWaitOnly(value.fields, missing)
                    is ListValue -> value.itemThunks.isNotEmpty() &&
                        value.itemThunks.all { it.force().let { item -> item.answers || waitsOnly(item, missing) } }
                    else -> false
                }
            }
        }

        private fun openFieldsWaitOnly(fields: Map<String, Binding>, missing: Missing): Boolean {
            val open = fields.filterValues { it.isRequired && !it.thunk.force().answers }.keys
            return open.isNotEmpty() && open.all { key -> waitsOnly(fields.getValue(key).thunk.force(), Missing(missing, open, key)) }
        }

        /** Whether [name] is missing: open in a shape around, or unanswered around them all, but the field asking. */
        private fun Missing.contains(name: String): Boolean = name != key && (name in open || outer?.contains(name) ?: (name in unanswered))
    }

    /** Judges every shape's conditional requirements, used or not, each shape at the path that names it (SPEC §12.2). */
    private fun checkShapes(shapes: List<Pair<String, Value>>) {
        val walk = ValueWalk(budget)
        fun visit(value: Value, path: String) {
            fun into(part: Value, at: String) = walk.into(part) { visit(it, at) }
            when (value) {
                is KeyedValue -> {
                    if (value is StructValue && value.conditionals.isNotEmpty()) {
                        val declared = declaredIn(value.fields)
                        value.conditionals.forEach { judgeConditional(it, declared, path) }
                        armedByItself(value, declared, path)
                        bodiesComposed(value, path)
                    }
                    value.fields.forEach { (key, field) -> into(field.thunk.force(), pathJoin(path, key)) }
                }
                is ListValue -> {
                    value.itemThunks.forEachIndexed { index, item -> into(item.force(), itemPath(path, index)) }
                    value.tailThunk?.let { into(it.force(), tailPath(path)) }
                }
                is DisjunctionValue -> value.arms.forEach { into(it.thunk.force(), path) }
                else -> Unit
            }
        }
        shapes.forEach { (path, shape) -> walk.into(shape, isRoot = true) { visit(it, path) } }
    }

    /** What a requirement [shape]'s own data arms refuse in every claim: its own fault, said at its own path (SPEC §4.3, §12.2). */
    private fun armedByItself(shape: StructValue, declared: Set<String>, path: String) {
        if (shape.role != Role.VOCABULARY) return
        val armed = shape.conditionals.filter { requirement ->
            requirement.holdsIn(declared) && shape.fields.getValue(requirement.whenPresent).thunk.force().answers
        }
        if (armed.isEmpty()) return
        val claim = Thunk.buildingAt(path) { meet.meet(shape, StructValue(emptyMap(), role = Role.CLAIM)) } as? StructValue ?: return
        for (key in armed.flatMap { (it.shapeThunk.force() as? StructValue)?.fields?.keys.orEmpty() }.distinct()) {
            val refused = claim.fields[key]?.thunk?.force() as? Bottom ?: continue
            if (shape.fields[key]?.thunk?.force() is Bottom) continue
            errors.report(refused.error)
        }
    }

    /** What the bodies [shape]'s literals write for one field's requirement come to composed, judged as a shape where the shape is
     * written, armed or not (SPEC §4.3, §12.2). */
    private fun bodiesComposed(shape: StructValue, path: String) {
        if (shape.role != Role.VOCABULARY) return
        for (bodies in shape.conditionals.groupBy { it.whenPresent }.values) {
            if (bodies.size < 2) continue
            val composed = Thunk.buildingAt(path) { bodies.map { it.shapeThunk.force() }.reduce { left, right -> meet.meet(left, right) } }
            BottomsWalk(ofClaims = false).run {
                walk(composed, composed.span, path, isRoot = true)
                sayCyclesMet()
            }
        }
    }

    /** Says, at the shape at [path], where [requirement] names or requires a field the shape does not declare (SPEC §4.3). */
    private fun judgeConditional(requirement: ConditionalRequirement, declared: Set<String>, path: String) {
        if (requirement.holdsIn(declared)) return
        val rule = quoted("?${requirement.whenPresent}")
        val message = if (requirement.whenPresent !in declared) {
            "$rule names no field of this shape"
        } else {
            val field = requirement.undeclaredBy(declared).first()
            "$rule requires ${quoted(field)}, which this shape does not declare — declare ${quoted("$field?:")} beside the rule"
        }
        // The fault of the literal that writes it, whatever shape composes it (SPEC §12.2).
        errors.report(TreadleError(ErrorCode.UNKNOWN_NAME, message, requirement.span).of(requirement.shapeThunk.name ?: path))
    }

    /** Demands attach to what satisfies a shape, never to the shape itself. */
    private fun demands(container: KeyedValue, path: String, missingAbove: Set<String>, writtenAt: Span?) {
        if (container.role == Role.VOCABULARY) return
        val fields = container.fields
        val armedBy = (container as? StructValue)?.let { armedDemands(it, path) }.orEmpty()
        fun isRequired(key: String, field: Binding) = field.isRequired || key in armedBy
        val values = fields.mapValues { (key, field) ->
            settledOf(field.thunk.force(), pathJoin(path, key), field.unansweredAt())
        }
        // A field computed from an unanswered required one is not said missing beside it (SPEC §3.5).
        val unansweredHere = fields.filter { (key, field) -> isUnanswered(field, values.getValue(key), isRequired(key, field)) }
        val missing = missingAbove + unansweredHere.keys
        val waitsOnMissing = WaitsOnMissing(missing)
        // A field on a cycle a field beside it closes is ⊥ there, and demands nothing (SPEC §12.2).
        val onCycle = values.values.flatMapTo(hashSetOf()) { (it as? Bottom)?.error?.loop?.paths.orEmpty() }
        val containerSaidAt = firstWritten(writtenAt, container.span)
        for ((key, field) in fields) {
            val value = values.getValue(key)
            if (key in unansweredHere && !waitsOnMissing.only(value, key) && pathJoin(path, key) !in onCycle) {
                // Said where last written, as a conflict is, or at the edit that left it unanswered (SPEC §4.3, §9).
                val where = if (field.lastEdit != null) field.span else containerSaidAt ?: writtenAt ?: field.span
                // A demand the shape makes itself, not one a conditional requirement adds, is the shape's field's.
                val armedDemand = armedBy[key]?.takeUnless { field.isRequired }
                saidMissing += pathJoin(path, key).removePrefix(below).removePrefix(".")
                val capture = (value as? Awaiting)?.names?.firstNotNullOfOrNull { capturedBy(it, fields[it]) }
                val demand = listOfNotNull(TreadleError.Related("the demand", armedDemand?.span ?: field.demandAt), capture?.declaration)
                val error = TreadleError(ErrorCode.MISSING_REQUIRED, unanswered(field, value, armedDemand, capture), where, demand)
                // A demand is judged when the load is verified (SPEC §4.3, §12.2).
                held.report(error.of(pathJoin(path, key)))
            }
            // Demands inside a field are said where a claim last wrote the container's own field; a refused field is ⊥ (SPEC §12.2).
            if (field.refusal == null) checkRequired(value, pathJoin(path, key), missing, field.unansweredAt(containerSaidAt ?: writtenAt))
        }
        for ((key, annotation) in container.annotations) {
            checkRequired(
                annotation.thunk.force(),
                annotationPath(path, key),
                emptySet(),
                null,
            )
        }
    }

    /** What `missing-required` says of [field]: what its shape requires, and why where an edit or a requirement is the cause. */
    private fun unanswered(field: Binding, value: Value, armed: ArmedDemand?, capture: Capture?): String = when {
        field.lastEdit != null -> "this edit leaves it without a value${requiring(value)}"
        armed != null -> "has no value — with ${quotedKey(armed.whenPresent)} present, its shape requires ${demanded(value)}"
        capture != null -> "has no value — ${capture.found}"
        else -> hasNoValue(field, value)
    }

    /** A demand a conditional requirement adds, where the field whose presence arms it is present: the requirement's own field. */
    private class ArmedDemand(val whenPresent: String, val span: Span)

    /** Whether [field], where [required], is unanswered, whoever wrote it; a ⊥ or ambiguous default has said why already (SPEC §12.1). */
    private fun isUnanswered(field: Binding, value: Value, required: Boolean = field.isRequired): Boolean =
        required && !value.alreadySaid && (!value.answers || field.isUnfilled && value.given && givesItself(value))

    /** Each conditional requirement [container] arms as it settled, met again into the fields it names, so rules that arm each other each
     * apply: `gift: false` arms `?gift`, and what one refuses makes its field ⊥, said here, where it is found. The demands they add, each
     * field's by the first (SPEC §4.3, §12.2). */
    private fun armedDemands(container: StructValue, path: String): Map<String, ArmedDemand> {
        // A requirement that names an undeclared field is the shape's error, which checkShapes says.
        if (container.conditionals.isEmpty()) return emptyMap()
        val fields = container.fields
        val started = meet.context.copy(site = null)
        val armedBy = hashMapOf<String, ArmedDemand>()
        for (requirement in container.armedConditionals()) {
            // What a requirement says as it arms is said of the container it arms in (SPEC §4.3, §12.2).
            val shape = Thunk.buildingAt(path) { requirement.shapeIn(liveView(ofClaim = true) { fields }) } as? StructValue ?: continue
            for ((key, supplied) in shape.fields) {
                if (supplied.isRequired) armedBy.putIfAbsent(key, ArmedDemand(requirement.whenPresent, supplied.span))
                val field = fields[key] ?: continue
                if (field.thunk.force().alreadySaid) continue
                val met = Thunk.buildingAt(pathJoin(path, key)) {
                    meet.settler.withRequirement(field, key, supplied, requirement.whenPresent, started)
                }
                if (met is Bottom) {
                    errors.report(met.error)
                    field.thunk.decide(met)
                }
            }
        }
        return armedBy
    }

    /** Reports every ⊥ in the bundle's value, each claim that contains itself, and each ⊥ disjunction export reads (SPEC §3.2, §3.4). */
    fun collectClaimBottoms(value: Value, path: String = "") = BottomsWalk(fieldRank = fieldRankIn(value)).run {
        walk(value, value.span, path, isRoot = true, read = true)
        sayCyclesMet()
    }

    /** Where the field at a path is in [root]'s field order, by the root's field that holds it: a cycle is said at its first. */
    private fun fieldRankIn(root: Value): (String) -> Int {
        val ranks = hashMapOf<String, Int>()
        (root as? StructValue)?.fields?.keys.orEmpty().forEachIndexed { rank, key -> ranks.putIfAbsent(keyText(key), rank) }
        return { path ->
            var rank = ranks[path] ?: Int.MAX_VALUE
            path.forEachIndexed { at, char -> if (char == '.' || char == '[') ranks[path.substring(0, at)]?.let { rank = minOf(rank, it) } }
            rank
        }
    }

    /** How many of what meets set aside this sweep has walked. */
    private var setAsideWalked = 0

    /** Reports the ⊥s in what meets set aside since this sweep last did, generated fields included, each contribution's own refusals among
     * them (SPEC §9, §12.2). */
    fun collectSetAsideBottoms() {
        val walk = BottomsWalk(setAside = true)
        while (setAsideWalked < meet.setAside.size) {
            val setAside = meet.setAside[setAsideWalked]
            val value = Thunk.buildingAt(setAside.path) { setAside.thunk.force() }
            // A contribution by itself is judged as it is alone, its conditional requirements included (SPEC §4.3, §12.2).
            if (setAside.ownsPath) checkShapes(listOf(setAside.path to value))
            walk.walk(value, value.span, setAside.path, isRoot = true)
            setAsideWalked++
        }
        walk.sayCyclesMet()
    }

    /** Reports every ⊥ in [shapes] at the path that names it, used or not, where written; a definition at its own (SPEC §12.2). */
    fun collectShapeBottoms(shapes: List<Pair<String, Value>>) {
        val walk = BottomsWalk(ofClaims = false)
        for ((path, shape) in shapes) {
            // A cycle definitions close is entered at the first of them in the bundle's order, whatever read it first (SPEC §3.5).
            val entered = (shape as? Bottom)?.error?.enteredAt(Span.SYNTHETIC, path)
            if (entered != null) errors.report(entered) else walk.walk(shape, shape.span, path, isRoot = true)
        }
        walk.sayCyclesMet()
    }

    /** One depth-budgeted walk for ⊥s, each said at its own path; a ring through a claim, by a walk of claims. */
    private inner class BottomsWalk(
        private val ofClaims: Boolean = true,
        private val setAside: Boolean = false,
        /** Where a field is in the bundle's field order, which a cycle is said at the first of (SPEC §3.5, §12.2). */
        private val fieldRank: ((String) -> Int)? = null,
    ) {
        private val values = ValueWalk(budget)

        /** The claims on the path, each by the fields above it: a claim met again on its own path is a cycle (SPEC §3.2). */
        private val claimsOnPath: MutableMap<Value, Int> = IdentityHashMap()

        /** The claims on the path that are an edit's value, each by where the edit is written: a ring through one is the edit's (SPEC §9, §12.2). */
        private val editsOnPath: MutableMap<Value, Span> = IdentityHashMap()

        /** Each field on the path, by the container that holds it, and where a ring it closes is said. */
        private val fieldsOnPath = ArrayDeque<FieldOnPath>()

        private inner class FieldOnPath(val container: Value, val cycleAt: Span, val cyclePath: String)

        /** The first ring said through each field written on one: a ring through one of them is the same fault (SPEC §3.2, §12.2). */
        private val ringsSaid = hashMapOf<Span, Int>()

        /** The claims a ring runs through, each ⊥, whose fields no shape's refusal is said of (SPEC §3.2). */
        private val onRing: MutableSet<Value> = identitySet()

        /** Each cycle, as this walk enters it: at its first field or item on the loop in the bundle's order (SPEC §3.5, §12.2). */
        private val cyclesEntered = hashMapOf<Fault, Bottom>()

        /** Each cycle met where none of its fields or items is, said where the walk enters it, else as it was found. */
        private val cyclesMet = LinkedHashMap<Fault, () -> Unit>()

        /** Says each cycle this walk met and entered at none of its fields or items, as it was found. */
        fun sayCyclesMet() {
            cyclesMet.forEach { (fault, say) -> if (fault !in cyclesEntered) say() }
            cyclesMet.clear()
        }

        /** Walks [value], at [path] in the bundle, as export reads it (SPEC §12.1); braces of [annotations] name each field `@name`. */
        fun walk(
            value: Value,
            reportAt: Span,
            path: String,
            isRoot: Boolean = false,
            read: Boolean = false,
            annotations: Boolean = false,
            cycleAt: Span = reportAt,
            heldAt: Span = reportAt,
            cyclePath: String = path,
        ) {
            values.into(value, isRoot, revisit = { if (it in claimsOnPath) reportRing(it, cycleAt, cyclePath) }) {
                visit(it, reportAt, path, read, annotations, heldAt, cycleAt)
            }
        }

        /** [heldAt]: where the written field holding [value] reads it, which a field written nowhere inside it is said at (SPEC §12.6). */
        private fun visit(value: Value, reportAt: Span, path: String, read: Boolean, annotations: Boolean, heldAt: Span, cycleAt: Span) {
            fun pathOf(key: String) = when {
                annotations -> annotationPath(path, key)
                // A facet's stamp adds no step to the path of what it stamps (SPEC §6.3).
                stampsWith(value, key) -> path
                else -> pathJoin(path, key)
            }
            // A field is its own place (SPEC §3.3): a refused one is its container's fault, said once, unread; faults inside it are said.
            val refused = refusedFields(value)
            // A claim's disjunction is on the path too: `x: { a: x } | { b: x }` contains itself.
            val claim = ofClaims && value.role == Role.CLAIM && (value is KeyedValue || value is ListValue || value is DisjunctionValue)
            if (claim) claimsOnPath[value] = fieldsOnPath.size
            try {
                when (value) {
                    is Bottom -> {
                        // What the host built has no place of its own: it is pointed to where the field holding it is written (SPEC §12.6).
                        val error = value.error.ownedAt(path).let { if (it.span.isWritten || forHost) it else it.copy(span = reportAt) }
                        if (error.loop == null || error.fault in cyclesEntered) {
                            errors.report(error)
                        } else {
                            cyclesMet.putIfAbsent(error.fault) { errors.report(error) }
                        }
                    }
                    is KeyedValue -> visitFields(
                        value,
                        path,
                        ::pathOf,
                        nothingRefused = refused.isEmpty(),
                        read = read && claim,
                        heldAt = heldAt,
                    )
                    // An item's cycle is reported at the list's field; a tail is walked whether or not an item uses it.
                    is ListValue -> {
                        value.itemThunks.forEachIndexed { index, item ->
                            val itemPath = itemPath(path, index)
                            // An item is on the path as a field is: a ring an edit's item closes is said at that item (SPEC §9, §12.2).
                            fieldsOnPath.addLast(FieldOnPath(value, firstWritten(item.span, cycleAt) ?: cycleAt, itemPath))
                            try {
                                walk(
                                    enteredHere(item.force(), item.span, itemPath),
                                    reportAt,
                                    itemPath,
                                    read = read,
                                    cycleAt = cycleAt,
                                    cyclePath = itemPath,
                                )
                            } finally {
                                fieldsOnPath.removeLast()
                            }
                        }
                        value.tailThunk?.let { walk(it.force(), reportAt, tailPath(path)) }
                    }
                    // Reading a disjunction reads its default, and where reading it is ⊥, that is said once (SPEC §3.4, §12.2).
                    is DisjunctionValue -> {
                        val fault = value.readFault.takeIf { read }
                        // A ⊥ an arm holds is said at its own field, below the disjunction's; a read no one can tell apart, by verification.
                        when {
                            fault == null -> Unit
                            fault === value.ambiguity -> held.report(fault)
                            else -> errors.report(fault)
                        }
                        val chosen = if (read) value.chosen else null
                        value.arms.forEach { arm -> arm.thunk.force().let { walk(it, reportAt, path, read = it === chosen) } }
                    }
                    is Top -> walkAnnotations(value.annotations, value.declares, path)
                    is Awaiting -> walkAnnotations(value.annotations, value.declares, path)
                    // A contract holding its shapes as one, each still judged (SPEC §10.3).
                    is ConjunctionValue -> value.parts.forEach { walk(it, reportAt, path) }
                    else -> Unit
                }
            } finally {
                if (claim) claimsOnPath.remove(value)
            }
            // A claim on a ring is ⊥ by it, which the ring says: what a shape refuses in it is not said (SPEC §3.2, §12.2).
            if (value !in
                onRing
            ) {
                refused.forEach { (key, refusal) -> errors.report(refusal.takeIf { it.path != null } ?: refusal.about(pathOf(key))) }
            }
        }

        private fun visitFields(
            container: KeyedValue,
            path: String,
            pathOf: (String) -> String,
            nothingRefused: Boolean,
            read: Boolean,
            heldAt: Span,
        ) {
            // A sequence whose generated entries do not meet the rest is ⊥ by that order; each contribution is judged alone (SPEC §12.2).
            val settling = settlingOf(container.fields)
            settling?.refusal?.let { refusal ->
                errors.report(refusal)
                val apart = BottomsWalk(setAside = true)
                settling.parts?.forEach { part -> apart.walk(part.contribution, part.written, path, isRoot = true) }
                return apart.sayCyclesMet()
            }
            fun isRead(field: Binding) = nothingRefused || field.admission !is Admission.Pending
            // A claim that holds itself in a field it shares with a shape is said at its own key there (SPEC §3.2).
            container.fields.forEach { (key, field) ->
                val value = enteredHere(field.thunk.force(), field.span, pathOf(key))
                val cycleAt = if (field.lastEdit != null) field.span else field.claimedAt.firstOrNull() ?: field.span
                // The field closing a cycle is named by its own path, its claim's, whatever reached it.
                val cyclePath = ownPath(container)?.takeUnless { stampsWith(container, key) }?.let { pathJoin(it, key) } ?: pathOf(key)
                val edited = field.lastEdit != null && value !in editsOnPath
                if (edited) editsOnPath[value] = field.span
                if (field.lastEdit != null) editValues.putIfAbsent(value, field.span)
                fieldsOnPath.addLast(FieldOnPath(container, cycleAt, cyclePath))
                try {
                    walk(
                        value,
                        if (field.span.isWritten) field.span else heldAt,
                        pathOf(key),
                        read = read && isRead(field),
                        cycleAt = cycleAt,
                        heldAt = firstWritten(field.places.valueSpan, field.span) ?: heldAt,
                        cyclePath = cyclePath,
                    )
                } finally {
                    fieldsOnPath.removeLast()
                    if (edited) editsOnPath.remove(value)
                }
            }
            if (container is StructValue) {
                container.definitions.forEach { (name, definition) ->
                    if (nestedDefinitionsSeen.add(definition)) nestedDefinitions += definitionPath(path, name) to definition
                }
            }
            // A shape's key rules are checked whether or not a field uses them (SPEC §12.2).
            if (container.role == Role.VOCABULARY) {
                container.keyRules.forEach { rule -> rule.shapeThunk?.let { walk(it.force(), rule.span, path) } }
                // So is a conditional requirement's body, armed or not: whole where the shape's own field is ⊥, as in every container it
                // arms in; what it nests otherwise reads the container it arms in (SPEC §4.3).
                (container as? StructValue)?.conditionals?.forEach { requirement ->
                    (requirement.shapeThunk.force() as? StructValue)?.fields?.forEach { (key, field) ->
                        val value = field.thunk.force()
                        if (value is Bottom || container.fields[key]?.thunk?.force() is Bottom) walk(value, field.span, pathJoin(path, key))
                    }
                }
            }
            walkAnnotations(container.annotations, container.declares, path)
            // Annotation-only braces are walked once, here unless a keyed value holds them (SPEC §4.4).
            for ((name, described) in container.fieldAnnotations) {
                val field = container.fields[name]
                if (field == null || field.thunk.force() !is KeyedValue) {
                    walk(described.thunk.force(), described.span, pathJoin(path, name), annotations = true)
                }
            }
        }

        /** Where [container] sits in the bundle, a claim's own path, however a walk reached it. */
        private fun ownPath(container: KeyedValue): String? = container.path.takeIf { container.role == Role.CLAIM }

        /** [value], if a cycle the field or item at [path] is on, said from its [place], whatever walk entered it first (SPEC §3.5). */
        private fun enteredHere(value: Value, place: Span, path: String): Value {
            if (value !is Bottom || value.error.code != ErrorCode.REFERENCE_CYCLE) return value
            cyclesEntered[value.error.fault]?.let { return it }
            val entered = value.error.enteredAt(place, path)?.let { error -> fieldRank?.let(error::enteredFirst) ?: error } ?: return value
            return Bottom(entered).also { cyclesEntered[value.error.fault] = it }
        }

        /** What [annotations] say of the field at [path] and what [declares] declares of them, each at `path.@name`; a declaration is walked
         * as a shape's optional field is (SPEC §4.4). */
        private fun walkAnnotations(annotations: Map<String, Binding>, declares: Map<String, Binding>, path: String) {
            for ((name, annotation) in annotations) walk(annotation.thunk.force(), annotation.span, annotationPath(path, name))
            for ((name, declaration) in declares) walk(declaration.thunk.force(), declaration.span, annotationPath(path, name))
        }

        /** A containment cycle, said where the field at [path] that closes it is written, its path first (SPEC §3.2). */
        private fun reportCycle(reportAt: Span, path: String) = errors.report(containsItself(reportAt).judgingField().about(path))

        /** A ring back to [claim], said where it closes; one through an edit's value, at the last of its fields the edit writes (SPEC §9, §12.2). */
        private fun reportRing(claim: Value, cycleAt: Span, cyclePath: String) {
            val ring = fieldsOnPath.drop(claimsOnPath[claim] ?: 0)
            ring.mapTo(onRing) { it.container }
            // Rings that run through one written field are one fault, said where the first of them closes (SPEC §3.2, §12.2).
            val fields = ring.mapTo(hashSetOf(cycleAt)) { it.cycleAt }
            val same = fields.mapNotNull(ringsSaid::get).minOrNull()
            val said = same ?: ringsSaid.size
            fields.forEach { ringsSaid[it] = said }
            if (same != null) return
            val edit = editsOnPath[claim] ?: ring.firstNotNullOfOrNull { editValues[it.container] }
            if (edit == null || cycleAt.startsWithin(edit)) return reportCycle(cycleAt, cyclePath)
            val written = ring.lastOrNull { it.cycleAt.startsWithin(edit) }
            reportCycle(written?.cycleAt ?: cycleAt, written?.cyclePath ?: cyclePath)
        }
    }

    /** What all contributions to [value] come to once they are in, and where [setAside], what meets set aside: what the load reads. */
    fun sweep(value: Value, setAside: Boolean = false) {
        checkRequired(value)
        // A disjunction left undecided drops each arm that leaves a demand unanswered (SPEC §3.4, §4.3).
        settleUndecided(value)
        collectClaimBottoms(value)
        // Last, as what the walks before force sets aside contributions too (SPEC §12.2).
        if (setAside) collectSetAsideBottoms()
        checkAnnotations(listOf("" to value), shapes = emptyList())
    }

    /** What only verification reports: [definitions] and [contracts] checked, used or not, and where [selectedFrom] is given, the
     * definitions written inside containers (SPEC §12.2). */
    fun verify(definitions: Map<String, Definition>, contracts: Map<String, Value>, selectedFrom: List<Pair<String, Definition>>? = null) {
        // A contract is a shape (SPEC §10.3), checked as a definition is, whether or not anything reads it (SPEC §12.2).
        val named = shapesOf(definitions).toList() + contracts.mapKeys { (name, _) -> "$" + keyText(name) }.toList()
        checkShapes(named)
        // A definition's own fault is said at its own path, whatever claim reads it (SPEC §12.2).
        collectShapeBottoms(named + annotationsApart(definitions))
        checkAnnotations(emptyList(), shapes = named)
        selectedFrom ?: return
        sweepAlso(selectedFrom)
        sweepNested()
        collectSetAsideBottoms()
    }

    /** Each of [definitions] by its path, `#name`, as its value. */
    private fun shapesOf(definitions: Map<String, Definition>): Map<String, Value> =
        definitions.mapKeys { (name, _) -> definitionPath("", name) }.mapValues { it.value.thunk.force() }

    /** What braces of only annotations say of each of [definitions], apart from its value. */
    private fun annotationsApart(definitions: Map<String, Definition>): List<Pair<String, Value>> =
        definitions.mapNotNull { (name, definition) -> definition.annotationsApart()?.let { definitionPath("", name) to it } }

    /** Sweeps [definitions] as the bundle's own too, each at its path, as those written inside claims are. */
    private fun sweepAlso(definitions: List<Pair<String, Definition>>) {
        for ((path, definition) in definitions) if (nestedDefinitionsSeen.add(definition)) nestedDefinitions += path to definition
    }

    /** Sweeps definitions written inside claims or definitions as the bundle's own (SPEC §12.2), until none is new. */
    private fun sweepNested() {
        var done = 0
        while (done < nestedDefinitions.size) {
            val definitions = nestedDefinitions.subList(done, nestedDefinitions.size).toList()
            val batch = definitions.map { (path, definition) -> path to definition.thunk.force() }
            done = nestedDefinitions.size
            checkShapes(batch)
            collectShapeBottoms(batch)
            checkAnnotations(emptyList(), shapes = batch)
        }
    }

    /** Reports each field only annotations speak of, since an annotation describes a field and declares none, at the first path to it, what
     * [values] hold before what [shapes] do, which only verification reports (SPEC §4.4, §12.2). */
    private fun checkAnnotations(values: List<Pair<String, Value>>, shapes: List<Pair<String, Value>>) {
        val walk = ValueWalk(budget)
        fun check(fields: Map<String, Binding>, path: String) {
            for ((name, field) in fields) {
                if (!field.annotationsOnly || !annotationsOnlySaid.add(field.span)) continue
                val message = "${quotedKey(name)} has annotations, and no fragment declares it — " +
                    "an annotation describes a field, and declares none"
                errors.report(TreadleError(ErrorCode.UNKNOWN_NAME, message, field.span).about(pathJoin(path, name)))
            }
        }
        fun visit(value: Value, path: String) {
            fun into(part: Value, at: String) = walk.into(part) { visit(it, at) }
            when (value) {
                is KeyedValue -> {
                    check(value.fields, path)
                    value.fields.forEach { (key, field) -> into(field.thunk.force(), pathJoin(path, key)) }
                }
                // A tail is checked as fields are, whether or not an item uses it.
                is ListValue -> {
                    value.itemThunks.forEachIndexed { index, item -> into(item.force(), itemPath(path, index)) }
                    value.tailThunk?.let { into(it.force(), tailPath(path)) }
                }
                is DisjunctionValue -> value.arms.forEach { into(it.thunk.force(), path) }
                is ConjunctionValue -> value.parts.forEach { into(it, path) }
                else -> Unit
            }
        }
        (values + shapes).forEach { (path, value) -> walk.into(value, isRoot = true) { visit(it, path) } }
    }

    /** Each field only annotations speak of that was said so, by its span: a claim written against the shape carries the same field. */
    private val annotationsOnlySaid = hashSetOf<Span>()

    /** A claim's fields no shape admitted by the load's end (SPEC §3.3), malformed ones aside, each its container's fault (SPEC §12.2). */
    private fun refusedFields(value: Value): Map<String, TreadleError> {
        if (value.role != Role.CLAIM) return emptyMap()
        val fields = (value as? KeyedValue)?.fields ?: return emptyMap()
        // Braces of only annotations declare no field, and are said so, not refused (SPEC §4.4).
        return fields.entries.mapNotNull { (key, field) ->
            field.refusal?.takeUnless { field.annotationsOnly }?.let { key to it.refusing(key, field) }
        }.toMap()
    }
}

/** What the field [key] waits on as missing: the [open] fields of its shape, one set for the shape, and what is missing [outer]most. */
private class Missing(val outer: Missing?, val open: Set<String>, val key: String) {
    private val hash = Objects.hash(outer, System.identityHashCode(open), key)

    override fun equals(other: Any?): Boolean = other is Missing && open === other.open && key == other.key && outer == other.outer

    override fun hashCode(): Int = hash
}

/** [at], a field's path, from [path], which holds it: empty where it is elsewhere. */
private fun fieldWithin(path: String, at: String?): String = when {
    at == null -> ""
    path.isEmpty() -> at
    at.startsWith(path) && at.length > path.length && at[path.length] in ".[" -> at.substring(path.length).removePrefix(".")
    else -> ""
}
