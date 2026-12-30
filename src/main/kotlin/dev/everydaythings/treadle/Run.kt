package dev.everydaythings.treadle

import dev.everydaythings.treadle.eval.FormulaRead
import dev.everydaythings.treadle.eval.Moment
import dev.everydaythings.treadle.eval.PatternCache
import dev.everydaythings.treadle.eval.RunMemory
import dev.everydaythings.treadle.eval.Sweep
import dev.everydaythings.treadle.host.CallAnswers
import dev.everydaythings.treadle.host.DEVICE
import dev.everydaythings.treadle.host.HostCalls
import dev.everydaythings.treadle.host.HostCheck
import dev.everydaythings.treadle.host.Importer
import dev.everydaythings.treadle.host.chargeExport
import dev.everydaythings.treadle.host.deviceAtRun
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.spentOn
import java.util.IdentityHashMap

/** One run of an evaluation's formulas and functions (SPEC §10.4): its oracles' answers, and one budget for all of it (SPEC §11). */
public class Run @JvmOverloads constructor(
    private val evaluation: Evaluation,
    answers: Map<String, Any?> = emptyMap(),
    options: RunOptions = RunOptions(),
) {
    private val meter = Budget(options.budgets ?: evaluation.budgets, spender = "this run")
    private val said = Errors(parent = evaluation.held)
    private val host = HostCalls()
    private val callAnswers = CallAnswers()
    private val patterns = PatternCache()

    /** What this run's meets learn of values, beside what its load's learned. */
    private val meetMemory = evaluation.evaluator.load.meet.memory.apart { evaluation.evaluator.budget }

    /** Each formula this run found to come to a reference cycle, with that ⊥. */
    private val cycles = IdentityHashMap<FormulaValue, Value>()

    /** Whether this run is answering the host, whose answers cannot ask it again (SPEC §10.4). */
    private var answering = false

    private val bindings: Map<String, Thunk>

    private val memory: RunMemory

    init {
        val evaluator = evaluation.evaluator
        val check = HostCheck(
            moment = { evaluator.moment },
            writtenOf = { evaluator.world.contractsWritten[it].orEmpty() },
            readFormula = { evaluator.formulas.read(it, it.span, FormulaRead.Constraint) },
            held = evaluator.world.contractParts,
            declaredFault = evaluator::declaredFault,
            saidAtLoad = evaluator.load.errors::has,
        )
        val contracts = evaluation.declarations.contracts
        // In name order, so the host's map order never reaches what a run says (SPEC §10.2).
        val given = answers.toSortedMap().mapValues { (name, data) ->
            Thunk.lazy { meter.spentOn(Importer(host, meter.budgets, path = oraclePath(name)).convert(data)) }
        }
        val device = Thunk.lazy { deviceAtRun(given[DEVICE]?.force()) }
        bindings = (given + (DEVICE to device)).mapValues { (name, answer) ->
            val contract = contracts[name]
            // What answers a constant's fields is held field by field, to the parts of its contract that wait for it (SPEC §10.2).
            if (contract == null ||
                name in evaluator.world.constants
            ) {
                answer
            } else {
                Thunk.lazy { check.answer(name, contract, answer.force()) }
            }
        }
        memory = RunMemory(evaluation.loadMemory, meter, said, bindings.values)
    }

    /** What this run has spent so far of its one budget (SPEC §11). */
    public val budget: BudgetSpent get() = meter.spentByHost()

    /** What this run has said so far, each once. */
    public val errors: List<TreadleError> get() = saidSince(0)

    /** [formula]'s value at this run, and what evaluating it said. */
    @Throws(IllegalStateException::class)
    public fun evaluate(formula: FormulaValue): RunResult = answered(formula.path) { asked(formula) }

    /** [function], or a formula that gives one, called at this run with [arguments], each read as an answer is (SPEC §10.4, §12.6). */
    @Throws(IllegalStateException::class)
    public fun call(function: Value, arguments: List<Any?>): RunResult = answered {
        val values = arguments.mapIndexed { index, argument ->
            when (val value = meter.spentOn(Importer(host, meter.budgets).convert(argument))) {
                // A budget's exhaustion belongs to the run, which says it once and with no place (SPEC §11).
                is Bottom -> if (value.error.code.isBudget) {
                    value
                } else {
                    Bottom.of(value.error.code, Span.SYNTHETIC, "argument ${index + 1}: ${value.error.message}").also {
                        said.report(it.error)
                    }
                }
                else -> value
            }
        }
        values.firstOrNull { it is Bottom }
            ?: evaluation.evaluator.calledByHost(if (function is FormulaValue) asked(function) else function, values)
    }

    /** What [compute] gives at this run, read whole as the field at [path], and what it said; a host's answer cannot ask this run. */
    private fun answered(path: String? = null, compute: () -> Value): RunResult {
        check(!answering) { "a host's answer cannot ask the run it answers" }
        answering = true
        try {
            val before = said.size
            val spent = meter.mark()
            val cyclesBefore = IdentityHashMap(cycles)
            val kept = memory.mark()
            val read = callAnswers.mark()
            var cutShort: List<TreadleError> = emptyList()
            fun restore() {
                cutShort = said.all.subList(before, said.size).toList()
                memory.rollback(kept)
                callAnswers.rollback(read)
                meter.rollback(spent)
                said.truncate(before)
                cycles.clear()
                cycles.putAll(cyclesBefore)
            }
            var attempts = 0
            val value = withinHostStack(
                attempt = {
                    if (attempts++ > 0) restore()
                    atRun(path, compute)
                },
                overflowed = {
                    restore()
                    meter.exhaust(ErrorCode.BUDGET_DEPTH, nestedTooDeep("this run").message)
                    meter.bottom()
                },
            )
            // What an attempt cut short said of values it read to the end is not said again by the one after it.
            for (error in cutShort) said.report(error)
            said.write()
            meter.reportTo(said, Span.SYNTHETIC)
            // A run its budget stopped gives no value, so nothing a host reads of it is unbounded (SPEC §11).
            return RunResult(if (meter.isExhausted) meter.bottom() else value, saidSince(before))
        } finally {
            answering = false
        }
    }

    /** What this run said after its first [count] errors, each placed among its load's fragments (SPEC §12.6). */
    private fun saidSince(count: Int): List<TreadleError> = said.all.subList(count, said.size).map { it.among(evaluation.fragments) }

    /** [formula] as the host asks it, its oracles this run's answers. */
    private fun asked(formula: FormulaValue): Value = evaluation.evaluator.formulas.evaluateAtRun(formula)

    /** What [compute] gives in this run, which spends and says what it evaluates, as the field at [path]. */
    private fun atRun(path: String?, compute: () -> Value): Value {
        val evaluator = evaluation.evaluator
        val moment = Moment(
            meter, said, answers = bindings, cycles = cycles, facets = { evaluation.declarations.facets }, memory = memory,
            host = host, callAnswers = callAnswers, patterns = patterns,
            written = evaluator.world, charged = { evaluator.budget }, meetMemory = meetMemory,
        )
        return evaluator.within(moment) {
            // What the run leaves undecided is settled as when a load is whole (SPEC §3.4, §10.4).
            val settling = Sweep(Errors(), meter, moment.meet, formulas = evaluator.formulas)
            val value = settling.settle(Thunk.buildingAt(path, block = compute), path.orEmpty())
            // A run reports what is wrong in its result and what its meets set aside, on the budget its export is charged to (SPEC §10.4).
            Sweep(said, meter, moment.meet).run {
                collectClaimBottoms(value, path.orEmpty())
                collectSetAsideBottoms()
            }
            chargeExport(value, meter)
            value
        }
    }
}

/** What a run gives for a formula or a call: the value, and what evaluating it said. */
public class RunResult internal constructor(
    /** The value, read whole. */
    public val value: Value,
    /** What evaluating it said, each once in the run. */
    public val errors: List<TreadleError>,
) {
    override fun toString(): String = "RunResult(value=$value, errors=$errors)"
}
