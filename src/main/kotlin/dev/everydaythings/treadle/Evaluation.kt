package dev.everydaythings.treadle

import dev.everydaythings.treadle.eval.Evaluator
import dev.everydaythings.treadle.eval.LoadMemory
import dev.everydaythings.treadle.eval.Moment
import dev.everydaythings.treadle.eval.Sweep
import dev.everydaythings.treadle.host.Importer
import dev.everydaythings.treadle.host.chargeExport
import dev.everydaythings.treadle.host.formulasIn
import dev.everydaythings.treadle.host.heldDefinitions
import dev.everydaythings.treadle.lattice.firstWritten
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.number.convert
import dev.everydaythings.treadle.number.magnitude
import dev.everydaythings.treadle.syntax.parseUnit
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.ValueWalk
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.identitySet
import java.math.BigDecimal
import java.math.BigInteger
import java.util.IdentityHashMap

/** A loaded bundle: its value, what the load met and what it declares; use it and its runs from one thread at a time. */
public class Evaluation internal constructor(
    root: Value,
    /** What only verification reports that the load found, held until it is verified, beside what the load said: none of its runs or
     * host's questions says either again (SPEC §10.4, §12.6). */
    internal val held: Errors,
    /** What only verification reports, run on the load's budget the first time the load is verified (SPEC §12.2). */
    private val verification: () -> Unit,
    declarations: Declarations,
    definitions: Map<String, Definition>,
    internal val evaluator: Evaluator,
    /** A fragment's parse was cut short by this thread's stack, so the load is worth reading again on a wider one. */
    internal val cutShort: Boolean,
    /** Each fragment the load read, in load order, the standard library's first, as the host gave it: what [Span.fragmentIndex] indexes. */
    public val fragments: List<Fragment>,
) {
    private val loaded: Value = root

    /** The bundle's value: a struct, or ⊥ where a budget stopped the load or its verification. */
    public val root: Value get() = if (evaluator.load.budget.isExhausted) evaluator.load.budget.bottom() else loaded

    /** What the load found reading the bundle, the parser's, the imports' and the evaluation's, in the order of their places among
     * [fragments]; [verify] gives these and every other error (SPEC §12.2). */
    public val found: List<TreadleError> = inPlaceOrder(evaluator.load.errors.all.map { it.among(fragments) })

    private val verified: List<TreadleError> by lazy {
        val errors = evaluator.load.errors
        val budget = evaluator.load.budget
        val before = errors.size
        var cutShort: List<TreadleError> = emptyList()
        // Verifying counts what it spends afresh, so a load spends the same verified or not (SPEC §11, §12.2).
        if (!budget.isExhausted) {
            budget.afresh {
                val spent = budget.mark()
                fun restore() {
                    cutShort = errors.all.subList(before, errors.size).toList()
                    errors.truncate(before)
                    budget.rollback(spent)
                }
                var attempts = 0
                withinHostStack(
                    attempt = {
                        if (attempts++ > 0) restore()
                        evaluator.within(evaluator.load) { if (!budget.isExhausted) verification() }
                    },
                    overflowed = {
                        restore()
                        budget.exhaust(ErrorCode.BUDGET_DEPTH, nestedTooDeep("the verification").message)
                    },
                )
                // What an attempt cut short said of values it read to the end is not said again by the one after it.
                cutShort.forEach(errors::report)
                errors.write()
            }?.let { budget.exhaust(it.code, it.message) }
        }
        budget.reportTo(errors, Span.SYNTHETIC)
        inPlaceOrder(errors.all.map { it.among(fragments) })
    }

    /** The load verified: every error it finds, what it [found] and what only reports — a demand left unanswered, a read no one can tell apart,
     * a shape nothing uses — in the order of their places; the only word that the load is clean (SPEC §12.2). */
    public fun verify(): List<TreadleError> = verified

    /** A load a budget stopped returns its fragments and its errors, and declares and reflects nothing (SPEC §11, §12.3). */
    private val stopped: Boolean get() = root is Bottom

    private val declared: Declarations = declarations

    /** The bundle's axes and oracles' contracts, with the host's; none where a budget stopped the load. */
    public val declarations: Declarations get() = if (stopped) Declarations.EMPTY else declared

    private val defined: Map<String, Definition> = definitions

    /** The bundle's definitions, by name without the `#` (SPEC §4.1); none where a budget stopped the load. */
    public val definitions: Map<String, Definition> get() = if (stopped) emptyMap() else defined

    /** Every definition the bundle holds, the root's and each one written inside a container, once, by its path (SPEC §12.3). */
    internal val definitionsHeld: Map<String, Definition> by lazy { asked { heldDefinitions(root, this.definitions) } }

    /** Each definition's shape, by its path. */
    internal val shapes: Map<String, Value> by lazy { definitionsHeld.mapValues { it.value.value } }

    /** Each definition's value a reference placed where it reads it, by identity, with the definition it read (SPEC §4.5). */
    internal val definitionsRead: Map<Value, Definition> get() = evaluator.world.definitionsRead

    /** Each definition's shape as the contracts read it, where one did, by its path (SPEC §10.3). */
    internal val contractShapes: Map<String, Value> by lazy {
        asked { evaluator.world.contractDefinitions.values.filter { !stopped && it.thunk.isForced }.associate { it.path to it.value } }
    }

    /** What the load spent of its budgets (SPEC §11). */
    public val budget: BudgetSpent get() = evaluator.load.budget.spentByHost()

    /** The budgets the load was given. */
    internal val budgets: Budgets get() = evaluator.load.budget.budgets

    /** What the runs of this evaluation keep in common (SPEC §11). */
    internal val loadMemory = LoadMemory()

    /** Every formula left in what the value exports, each once, at the first path in field order that reaches it: what a host runs. */
    public fun formulas(): List<FormulaAt> = withinHostStack({ formulasIn(root) }, overflowed = { emptyList() })

    /** The root as [Value.toHost] writes it; null where the root is ⊥. */
    @JvmOverloads
    public fun toHost(options: ExportOptions = ExportOptions()): Map<String, Any?>? {
        @Suppress("UNCHECKED_CAST")
        return root.toHost(options) as? Map<String, Any?>
    }

    /** [value] in [unit], written as a quantity literal's unit is (`s`, `km/h`, `m/s²`), exact; ⊥ for a unit no measure declares. */
    public fun quantity(value: Long, unit: String): Value = handedOver(value, unit)

    /** [value] in [unit], exact; ⊥ for a number past this load's number budget. */
    public fun quantity(value: BigInteger, unit: String): Value = handedOver(value, unit)

    /** [value] in [unit], exact; ⊥ for a number past this load's number budget. */
    public fun quantity(value: BigDecimal, unit: String): Value = handedOver(value, unit)

    /** [value] in [unit], a float; ⊥ for one that is not finite. */
    public fun quantity(value: Double, unit: String): Value = handedOver(value, unit)

    /** [value] read as the host's data is (SPEC §12.6), in [unit]. */
    private fun handedOver(value: Number, unit: String): Value = when (val number = Importer(budgets = budgets).convert(value)) {
        is NumberValue -> quantity(number, unit)
        else -> number
    }

    private fun quantity(number: NumberValue, unit: String): Value {
        val terms = parseUnit(unit)
            ?: return Bottom.of(
                ErrorCode.UNKNOWN_UNIT,
                Span.SYNTHETIC,
                "${quoted(unit)} is no unit's spelling",
                hint = "write it as a quantity does, as `km/h` or `m/s²`",
            )
        return withinHostStack(
            { apart { evaluator.quantities.literal(Outcome.Ok(number), terms, unit, Span.SYNTHETIC, Role.CLAIM) } },
            overflowed = { Bottom(nestedTooDeep("the unit ${quoted(unit)}")) },
        )
    }

    /** Where [quantity] lies in its dimension's base units, rounded once (`20°C` is 293.15); null past this load's budgets or a double. */
    public fun inBaseUnits(quantity: QuantityValue): NumberValue? =
        withinHostStack({ apart { (magnitude(quantity, evaluator.budget)?.toNumber() as? Outcome.Ok)?.value } }, overflowed = { null })

    /** [quantity] in [unit], written as a quantity literal's unit is, converted as `+` converts (SPEC §6.2): exact where its number and the units'
     * sizes are; null where [unit] is no unit of its dimension this load declares, or the quantity has no value there. */
    public fun inUnit(quantity: QuantityValue, unit: String): QuantityValue? = withinHostStack(
        {
            apart { moment ->
                val terms = parseUnit(unit) ?: return@apart null
                val one = NumberValue.exactly(Ratio.ONE)
                val target = evaluator.quantities.literal(Outcome.Ok(one), terms, unit, Span.SYNTHETIC, Role.CLAIM)
                if (target !is QuantityValue || target.dimension != quantity.dimension) return@apart null
                val converted = (convert(quantity, target.units, moment.budget) as? Outcome.Ok)?.value?.toNumber()
                (converted as? Outcome.Ok)?.let { QuantityValue(it.value, target.units) }
            }
        },
        overflowed = { null },
    )

    /** `left & right` as a document would write it, read in this load's context, saying only what the load did not (SPEC §12.6). */
    public fun meet(left: Value, right: Value): MeetResult = asked {
        withinHostStack(
            {
                writtenAgainst(left, right) ?: apart { moment ->
                    // What the meet leaves undecided is settled as when a load is whole, and its demands are the host's to ask (SPEC §3.4).
                    val demands = Sweep(Errors(), moment.budget, moment.meet)
                    // Each is a value handed over: what either holds is never an edit (SPEC §9, §12.6).
                    // The meet is a field of its own, its root: what it finds is about the fields under it (SPEC §12.6).
                    val met = demands.settle(
                        Thunk.buildingAt("") {
                            val operands = listOf(left, right).map { Binding(Thunk.of(it)).operands.single() }
                            placedAtClaim(moment.meet.fold.of(operands, ""), left, right)
                        },
                    )
                    Sweep(moment.errors, moment.budget, moment.meet, forHost = true).run {
                        if (met.role == Role.VOCABULARY) collectShapeBottoms(listOf("" to met)) else collectClaimBottoms(met)
                        collectSetAsideBottoms()
                    }
                    chargeExport(met, moment.budget)
                    MeetResult(if (moment.budget.isExhausted) moment.budget.bottom() else met, saidIn(moment))
                }
            },
            overflowed = { nestedTooDeep("this meet").let { MeetResult(Bottom(it), listOf(it)) } },
        )
    }

    /** The demands [value] leaves unanswered that the load did not say, each at the claim that writes its container (SPEC §4.3, §12.6). */
    public fun unansweredDemands(value: Value): List<TreadleError> = asked {
        withinHostStack(
            {
                apart { moment ->
                    Sweep(moment.errors, moment.budget, moment.meet).checkRequired(value, writtenAt = claimPlaceOf(value) ?: Span.SYNTHETIC)
                    saidIn(moment)
                }
            },
            overflowed = { listOf(nestedTooDeep("this value")) },
        )
    }

    /** What a host's question said in [moment]: each fault, or the budget alone where one stopped it (SPEC §11, §12.6). */
    private fun saidIn(moment: Moment): List<TreadleError> {
        if (!moment.budget.isExhausted) return moment.errors.all.map { it.among(fragments) }
        return Errors().also { moment.budget.reportTo(it, Span.SYNTHETIC) }.all
    }

    /** The result of meeting [left] and [right] where one is a shape the other was written against: that other, as it is. */
    private fun writtenAgainst(left: Value, right: Value): MeetResult? = when {
        isWrittenAgainst(right, left) -> MeetResult(right, emptyList())
        isWrittenAgainst(left, right) -> MeetResult(left, emptyList())
        else -> null
    }

    /** Whether [shape], or an arm of it, is among what [value] was composed of: a definition it names, or a shape a meet made it of. */
    private fun isWrittenAgainst(value: Value, shape: Value, seen: MutableSet<Value> = identitySet()): Boolean {
        if (!seen.add(value)) return false
        val shapes = listOf(shape) + (shape as? DisjunctionValue)?.arms?.map { it.value }.orEmpty()

        // A shape it was made of, or one that shape was itself made of, its definitions' own (SPEC §3.3, §9).
        fun madeOf(read: Value): Boolean = shapes.any { isShape(read, it) } || isWrittenAgainst(read, shape, seen)
        return (value as? StructValue)?.provenance.orEmpty().any { madeOf(it.value) } ||
            evaluator.load.meet.memory.madeOf(value).any { it !== value && madeOf(it) }
    }

    /** Whether [read] is [shape], or a reading of it that names it: the same fields, arms or items. */
    private fun isShape(read: Value, shape: Value): Boolean = read === shape || when (read) {
        is KeyedValue -> shape is KeyedValue && read.fields === shape.fields
        is DisjunctionValue ->
            shape is DisjunctionValue && read.arms.size == shape.arms.size &&
                read.arms.indices.all { read.arms[it].thunk === shape.arms[it].thunk }
        is ListValue -> shape is ListValue && read.itemThunks === shape.itemThunks && read.tailThunk === shape.tailThunk
        else -> definitionsRead[read]?.value === shape
    }

    /** [met], a container the meet made, written where its later claim was: where what it leaves unanswered is said (SPEC §12.2). */
    private fun placedAtClaim(met: Value, left: Value, right: Value): Value {
        if (met === left || met === right) return met
        val claimsAt = listOf(left, right).filter { it.role == Role.CLAIM }.mapNotNull(::claimPlaceOf)
        val place = claimsAt.maxWithOrNull(compareBy({ it.fragmentIndex ?: -1 }, { it.start })) ?: Span.SYNTHETIC
        return when (met) {
            is StructValue -> met.copy(span = place)
            is SequenceValue -> met.copy(span = place)
            is ListValue -> met.copy(span = place)
            else -> met
        }
    }

    /** Where a claim wrote [value]: the field of the load's value that holds it, as the load says its demands, else its own place. */
    private fun claimPlaceOf(value: Value): Span? = claimPlaces[value] ?: value.span.takeIf { it.isWritten }

    /** Each container of the load's value that has no place of its own, by where the claim that writes the field holding it is. */
    private val claimPlaces: Map<Value, Span> by lazy {
        val places = IdentityHashMap<Value, Span>()
        val walk = ValueWalk(budget = null)
        fun visit(value: Value) {
            walk.into(value) {
                when (value) {
                    is KeyedValue -> if (value.role == Role.CLAIM) {
                        for (field in value.fields.values) {
                            if (!field.thunk.isForced) continue
                            val held = field.thunk.force()
                            firstWritten(field.span)?.let { places.putIfAbsent(held, it) }
                            visit(held)
                        }
                    }
                    is ListValue -> value.itemThunks.forEach { item -> if (item.isForced) visit(item.force()) }
                    else -> Unit
                }
            }
        }
        visit(root)
        places
    }

    /** [question] asked of the load verified, so it asks the same whether or not [verify] ran (SPEC §12.2, §12.6). */
    internal fun <T> asked(question: () -> T): T {
        verify()
        return question()
    }

    /** [compute] on a budget of its own, with the load's amounts and facets, so what the load spent and said is not touched (SPEC §11). */
    private fun <T> apart(compute: (Moment) -> T): T {
        val world = evaluator.world
        val moment = Moment(
            Budget(budgets),
            // A host's question says what the load did not, however its paths name it (SPEC §12.6).
            Errors(parent = held, byTerms = true),
            facets = { declarations.facets },
            written = world,
            charged = { evaluator.budget },
            meetMemory = evaluator.load.meet.memory.apart { evaluator.budget },
            forHost = true,
        )
        return evaluator.within(moment) { compute(moment) }
    }
}

/** What a host's meet gives: the value, and what is wrong in it. */
public class MeetResult internal constructor(
    /** The value, read whole. */
    public val value: Value,
    /** What is wrong in it, each once, leaving out what the load said already. */
    public val errors: List<TreadleError>,
) {
    override fun toString(): String = "MeetResult(value=$value, errors=$errors)"
}

/** A formula in an evaluation's value, and the path to it: each step a field's name or a list item's index. */
public class FormulaAt internal constructor(
    /** From the root: each step a field's name, a `String`, or a list item's index, an `Int`. */
    public val path: List<Any>,
    /** The formula, which a [Run] evaluates. */
    public val formula: FormulaValue,
) {
    override fun toString(): String = "FormulaAt(path=$path)"
}
