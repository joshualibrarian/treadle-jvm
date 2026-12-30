package dev.everydaythings.treadle

import kotlin.math.floor
import kotlin.math.log10

/** The budgets of SPEC §11, one per resource a document could exhaust; the defaults are normative. */
public class Budgets(
    /** Evaluations, meets, calls, a host's answers, generated entries and items, and the size of an export or a host call's arguments. */
    public val steps: Long = 2_000_000,
    /** The longest string a concatenation or an interpolation may build. */
    public val stringLength: Int = 1 shl 20,
    /** The deepest nesting of expressions, values and source, a chain of references counted, and of a pattern's groups. */
    public val depth: Int = 400,
    /** The fields a load or a run may create, generated ones included. */
    public val fields: Int = 200_000,
    /** The steps of one pattern match. */
    public val patternSteps: Long = 100_000,
    /** The instructions of one compiled pattern. */
    public val patternProgram: Int = 10_000,
    /** The bit length of an exact integer, numerator or denominator, and the magnitude of a unit's power. */
    public val numberBits: Int = 4096,
) {
    init {
        require(amounts.all { it.toLong() >= 0 }) { "a budget is never negative: $this" }
    }

    /** These budgets with [steps]. */
    public fun withSteps(steps: Long): Budgets = copy(steps = steps)

    /** These budgets with [stringLength]. */
    public fun withStringLength(stringLength: Int): Budgets = copy(stringLength = stringLength)

    /** These budgets with [depth]. */
    public fun withDepth(depth: Int): Budgets = copy(depth = depth)

    /** These budgets with [fields]. */
    public fun withFields(fields: Int): Budgets = copy(fields = fields)

    /** These budgets with [patternSteps]. */
    public fun withPatternSteps(patternSteps: Long): Budgets = copy(patternSteps = patternSteps)

    /** These budgets with [patternProgram]. */
    public fun withPatternProgram(patternProgram: Int): Budgets = copy(patternProgram = patternProgram)

    /** These budgets with [numberBits]. */
    public fun withNumberBits(numberBits: Int): Budgets = copy(numberBits = numberBits)

    private fun copy(
        steps: Long = this.steps,
        stringLength: Int = this.stringLength,
        depth: Int = this.depth,
        fields: Int = this.fields,
        patternSteps: Long = this.patternSteps,
        patternProgram: Int = this.patternProgram,
        numberBits: Int = this.numberBits,
    ): Budgets = Budgets(steps, stringLength, depth, fields, patternSteps, patternProgram, numberBits)

    private val amounts: List<Number> get() = listOf(steps, stringLength, depth, fields, patternSteps, patternProgram, numberBits)

    override fun equals(other: Any?): Boolean = this === other || other is Budgets && amounts == other.amounts

    override fun hashCode(): Int = amounts.hashCode()

    override fun toString(): String = "Budgets(steps=$steps, stringLength=$stringLength, depth=$depth, fields=$fields, " +
        "patternSteps=$patternSteps, patternProgram=$patternProgram, numberBits=$numberBits)"

    public companion object {
        /** The budgets every conforming implementation loads a document within, unless its host says otherwise. */
        @JvmField public val DEFAULT: Budgets = Budgets()

        /** Budgets for a host's own documents, never for one that arrived. */
        @JvmField public val GENEROUS: Budgets = Budgets(
            steps = 50_000_000,
            stringLength = 16 shl 20,
            depth = 2_000,
            fields = 5_000_000,
            patternSteps = 5_000_000,
            patternProgram = 100_000,
            numberBits = 65_536,
        )
    }
}

/** The most decimal digits a whole number within `numberBits` can have. */
internal val Budgets.mostDigits: Int get() = floor(numberBits * log10(2.0)).toInt() + 1

/** `numberBits` refusing a computed exact number, however it grew (SPEC §11). */
internal fun numberPastBits(budgets: Budgets): String = "an exact number grew past ${counted(budgets.numberBits, "bit")}"

/** What a load or a run spent of its budgets, as a host reads it (SPEC §11). */
public class BudgetSpent internal constructor(
    /** The budgets it was given. */
    public val budgets: Budgets,
    /** The error that says which budget ran out, with no place; null where none did. */
    public val exhaustion: TreadleError?,
    /** The steps it has taken. */
    public val stepsTaken: Long,
    /** The steps it has left before `steps` runs out. */
    public val stepsLeft: Long,
) {
    override fun toString(): String = "BudgetSpent(stepsTaken=$stepsTaken, stepsLeft=$stepsLeft, exhaustion=$exhaustion)"
}

/** The meter a load or a run spends, as [spender] names it; it latches, so the first overrun is the one reported, once (SPEC §11). */
internal class Budget(
    budgets: Budgets = Budgets.DEFAULT,
    private val spender: String = "the load",
    /** The host's, asked every [STEPS_BETWEEN_CHECKS] steps whether to go on. */
    private val cancellation: LoadCancellation? = null,
    /** Whether it meters source text, which `depth` judges exactly (SPEC §11). */
    private val readsSource: Boolean = false,
) {
    var budgets: Budgets = budgets
        private set

    /** The error that says which budget ran out first, with no place (SPEC §11). */
    var exhaustion: TreadleError? = null
        private set

    val isExhausted: Boolean get() = exhaustion != null

    var stepsTaken = 0L
        private set

    private var stepsSinceCheck = 0L
    private var fieldsMade = 0
    private var currentDepth = 0

    /** The deepest level [enterDepth] reached: where the parser cuts `depth` when the stack gave out first. */
    var deepest = 0
        private set

    /** What [step] may still spend before the budget is exhausted. */
    val stepsLeft: Long get() = budgets.steps - stepsTaken

    private fun latch(code: ErrorCode, message: String): Boolean {
        if (exhaustion == null) exhaustion = TreadleError(code, message, Span.SYNTHETIC)
        return false
    }

    /** [block], the standard library's own reading and checking, done under the default budgets and spending none of these (SPEC §11). */
    fun <T> underDefaults(block: () -> T): T {
        val own = budgets
        val steps = stepsTaken
        val sinceCheck = stepsSinceCheck
        val fields = fieldsMade
        val depth = currentDepth
        val deepestOwn = deepest
        budgets = Budgets.DEFAULT
        stepsTaken = 0
        fieldsMade = 0
        currentDepth = 0
        return try {
            block()
        } finally {
            budgets = own
            stepsTaken = steps
            stepsSinceCheck = sinceCheck
            fieldsMade = fields
            currentDepth = depth
            deepest = deepestOwn
        }
    }

    /** [block] reading what is written at [span]: the standard library's own under the default budgets (SPEC §11). */
    fun <T> readingAt(span: Span, block: () -> T): T = if (StandardLibrary.wrote(span)) underDefaults(block) else block()

    /** Exhaust the budget ahead of work whose cost is known before it is spent. */
    fun exhaust(code: ErrorCode, message: String) {
        latch(code, message)
    }

    /** Spends [count] steps, at most one past what is left, so what was taken never reads past the budget's overrun (SPEC §11). */
    fun step(count: Long = 1): Boolean {
        if (exhaustion != null) return false
        stepsTaken += minOf(count, stepsLeft + 1)
        checkCancellation(count)
        return stepsTaken <= budgets.steps ||
            latch(ErrorCode.BUDGET_STEPS, "evaluation took more than ${counted(budgets.steps, "step")}")
    }

    /** Asks the host whether to go on, now and then: what it throws cancels the load. */
    private fun checkCancellation(count: Long) {
        val cancellation = cancellation ?: return
        stepsSinceCheck += count
        if (stepsSinceCheck < STEPS_BETWEEN_CHECKS) return
        stepsSinceCheck = 0
        onHostThread { cancellation.check() }
    }

    fun field(count: Int = 1): Boolean {
        if (exhaustion != null) return false
        fieldsMade += count
        return fieldsMade <= budgets.fields ||
            latch(ErrorCode.BUDGET_FIELDS, "$spender made more than ${counted(budgets.fields, "field")}")
    }

    /** An exact number of [bits] was just produced. */
    fun number(bits: Int): Boolean {
        if (exhaustion != null) return false
        return bits <= budgets.numberBits || latch(ErrorCode.BUDGET_NUMBER_BITS, numberPastBits(budgets))
    }

    /** An integer literal of [digits] significant digits, judged before it is parsed: parsing is quadratic. */
    fun numberLiteral(digits: Int): Boolean {
        if (exhaustion != null) return false
        return digits <= budgets.mostDigits ||
            latch(
                ErrorCode.BUDGET_NUMBER_BITS,
                "a number literal of ${counted(digits, "digit")} is past the number budget of ${counted(budgets.numberBits, "bit")}",
            )
    }

    /** A string of [length] characters is about to be built. */
    fun string(length: Long): Boolean {
        if (exhaustion != null) return false
        return length <= budgets.stringLength ||
            latch(ErrorCode.BUDGET_STRING_LENGTH, "a string would be longer than ${counted(budgets.stringLength, "UTF-16 code unit")}")
    }

    fun enterDepth(): Boolean {
        if (exhaustion != null) return false
        if (++currentDepth > reach) {
            return latch(ErrorCode.BUDGET_DEPTH, "evaluation nests deeper than ${counted(budgets.depth, "level")}")
        }
        if (currentDepth > deepest) deepest = currentDepth
        return true
    }

    /** The deepest level allowed: `depth` for source text, and for evaluation the frames it spends of its own past it (SPEC §11). */
    private val reach: Long get() = budgets.depth.toLong() + if (readsSource) 0 else EVALUATION_DEPTH_MARGIN

    fun exitDepth() {
        if (currentDepth > 0) currentDepth--
    }

    /** The levels entered and not yet left. */
    val depth: Int get() = currentDepth

    /** Leaves every level entered since the budget stood at [depth]. */
    fun returnTo(depth: Int) {
        currentDepth = depth
    }

    /** [body] one level deeper, or what [fallback] makes where that is past `depth`. */
    inline fun <R> nested(fallback: () -> R, charge: Boolean = true, body: () -> R): R {
        if (!charge) return body()
        if (!enterDepth()) return fallback()
        return try {
            body()
        } finally {
            exitDepth()
        }
    }

    /** Report the latched reason at [span], once: a fault said again is the same fault (SPEC §11). */
    fun reportTo(errors: Errors, span: Span) {
        val reason = exhaustion ?: return
        errors.report(reason.code, span, reason.message)
    }

    /** The meter of one match of the pattern written [source]. */
    fun patternBudget(source: String): PatternBudget = PatternBudget(this, source)

    /** What this meter has spent, as a host reads it. */
    fun spentByHost(): BudgetSpent = BudgetSpent(budgets, exhaustion, stepsTaken, stepsLeft.coerceAtLeast(0))

    /** [block] on fresh counters of these budgets, which run out for it alone: what ran out, where one did. What was spent before stays as it was (SPEC §11). */
    fun afresh(block: () -> Unit): TreadleError? {
        val outer = mark()
        rollback(Mark(exhaustion = null, steps = 0, fields = 0, depth = currentDepth, deepest = deepest))
        return try {
            block()
            exhaustion
        } finally {
            rollback(outer)
        }
    }

    /** Where the meter is, to roll back to. */
    class Mark(val exhaustion: TreadleError?, val steps: Long, val fields: Int, val depth: Int, val deepest: Int)

    fun mark(): Mark = Mark(exhaustion, stepsTaken, fieldsMade, currentDepth, deepest)

    /** Back to [mark], as if nothing since had been spent. */
    fun rollback(mark: Mark) {
        exhaustion = mark.exhaustion
        stepsTaken = mark.steps
        fieldsMade = mark.fields
        currentDepth = mark.depth
        deepest = mark.deepest
    }

    companion object {
        /** The meter of source text, judged at `depth` itself (SPEC §11). */
        fun ofSource(budgets: Budgets): Budget = Budget(budgets, readsSource = true)
    }

    /** One pattern match's meter, which also spends its budget's steps: a runaway match cannot spend them all. */
    class PatternBudget(private val outer: Budget, private val source: String) {
        private var spent = 0L

        fun step(): Boolean {
            if (outer.exhaustion != null) return false
            spent++
            if (spent > outer.budgets.patternSteps) {
                // With no place, the pattern names which match ran out (SPEC §11).
                return outer.latch(
                    ErrorCode.BUDGET_PATTERN_STEPS,
                    "matching ${patternText(source)} took more than ${counted(outer.budgets.patternSteps, "step")}",
                )
            }
            return outer.step()
        }
    }
}

/** Frames the evaluator spends around a value nested exactly `depth` deep, so what parsed within `depth` evaluates within it (SPEC §11). */
private const val EVALUATION_DEPTH_MARGIN = 16

/** How many steps a load spends between asking its host whether to go on. */
private const val STEPS_BETWEEN_CHECKS = 1_024L
