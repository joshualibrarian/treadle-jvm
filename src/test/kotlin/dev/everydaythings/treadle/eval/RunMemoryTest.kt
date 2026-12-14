package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.HostFunction
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.RunOptions
import dev.everydaythings.treadle.RunResult
import dev.everydaythings.treadle.SITE
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.formula
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadedClean
import dev.everydaythings.treadle.onStack
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Bottom
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a run keeps of what it computes, and what the runs of one load keep in common (SPEC §10.4, §11). */
class RunMemoryTest {
    /** A guard that changes nothing but makes what it guards cost enough to be kept. */
    private val costly = "true${" && true".repeat(12)} ? "

    private val siteOneContract = "\$site: { one: #int }\n"

    private val siteOne = mapOf("site" to mapOf("one" to 1))

    private fun site(answer: Int) = mapOf("site" to mapOf("n" to answer))

    /** `f16` calls `f15` twice, and so on down to `f1`: 65,536 calls written. */
    private fun doublingCalls(levels: Int): String =
        (1..levels).joinToString("\n") { if (it == 1) "f1(x): x + x" else "f$it(x): f${it - 1}(x) + f${it - 1}(x)" }

    /** What a formula came to: its value as host data, none where it is ⊥, and what it said. */
    private data class RunOutcome(val value: Any?, val errors: List<Said>)

    private data class Said(val code: ErrorCode, val message: String, val span: String, val related: String)

    private fun RunResult.outcome(): RunOutcome = RunOutcome(
        if (value is Bottom) null else value.toHost(),
        errors.map {
            Said(it.code, it.message, it.span.toString(), it.related.toString())
        },
    )

    private fun RunOutcome.code(): ErrorCode? = errors.firstOrNull()?.code

    /** Each of [names] evaluated in one run, in order, and each in a run of its own, of a load of its own. */
    private fun inOneRunAndAlone(
        source: String,
        answers: Map<String, Any?>,
        names: List<String>,
    ): Pair<List<RunOutcome>, List<RunOutcome>> {
        val evaluation = loadedClean(source)
        val shared = Run(evaluation, answers)
        val together = names.map { shared.evaluate(evaluation.formula(it)).outcome() }
        val alone = names.map { name ->
            val own = loadedClean(source)
            Run(own, answers).evaluate(own.formula(name)).outcome()
        }
        return together to alone
    }

    @Test
    fun `a run computes a call once, however often its formulas make it`() {
        val evaluation = loadedClean("$SITE${doublingCalls(16)}\ntop: f16(\$site.n)\nagain: f16(\$site.n) + 1")
        val run = Run(evaluation, site(3), RunOptions(Budgets(steps = 2_000)))
        assertEquals(
            listOf(RunOutcome(3L * 65_536, emptyList()), RunOutcome(3L * 65_536 + 1, emptyList())),
            listOf("top", "again").map { run.evaluate(evaluation.formula(it)).outcome() },
            "65,536 calls written, a few dozen computed",
        )
    }

    @Test
    fun `a call that reads nothing of its run is kept for every run of its load`() {
        val evaluation =
            loadedClean(
                "${SITE}spread(k): { for i in 1..400 { (\"x\${i}\"): i * k } }.x400\np: spread(\$site.n * 0 + 1)\nq: spread(\$site.n + 1)",
            )
        assertEquals(400L, Run(evaluation, site(1)).evaluate(evaluation.formula("p")).value.toHost())
        val frugal = RunOptions(Budgets(steps = 100))
        val kept = Run(evaluation, site(7), frugal).evaluate(evaluation.formula("p"))
        assertEquals(RunOutcome(400L, emptyList()), kept.outcome(), "another run reads what the first computed")
        val fresh = Run(evaluation, site(7), frugal).evaluate(evaluation.formula("q"))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), fresh.errors.map { it.code }, "and pays in full for a call no run has made")
    }

    @Test
    fun `a call the host makes is kept for every run of its load, as a call written in the document is`() {
        val evaluation = loadedClean("${SITE}spread(k): { for i in 1..400 { (\"x\${i}\"): i * k } }.x400")
        val spread = evaluation.field("spread")
        assertEquals(400L, Run(evaluation, site(1)).call(spread, listOf(1)).value.toHost())
        val kept = Run(evaluation, site(7), RunOptions(Budgets(steps = 100))).call(spread, listOf(1))
        assertEquals(RunOutcome(400L, emptyList()), kept.outcome())
    }

    @Test
    fun `a call that asks a function the host handed over at load is kept for every run, and one asking a run's is not`() {
        val source = "\$oven: { heat(step): #number }\n${SITE}warm(step): math.sum([each i in 1..100: \$oven.heat(step + i)]) > 0\n" +
            "p: warm(\$site.n * 0 + 1)"
        fun asked(constant: Boolean): Int {
            var calls = 0
            val oven = mapOf("heat" to HostFunction { arguments -> ++calls - (arguments[0] as Long) })
            val constants = if (constant) mapOf("oven" to oven) else emptyMap()
            val evaluation = loadOf("main" to source, standardLibrary = true, options = LoadOptions(constants = constants)).assertClean()
            val asRunAnswer = if (constant) emptyMap() else mapOf("oven" to oven)
            for (count in 1..3) Run(evaluation, site(count) + asRunAnswer).evaluate(evaluation.formula("p"))
            return calls
        }
        assertEquals(listOf(100, 300), listOf(asked(constant = true), asked(constant = false)))
    }

    @Test
    fun `past the most a load keeps, it forgets what cost least`() {
        val evaluation = loadedClean(
            "${SITE}spread(k): { for i in 1..400 { (\"x\${i}\"): i * k } }.x400\ncheap(k): ${costly}k + 1 : 0\n" +
                "p: spread(\$site.n * 0 + 1)\nmany: math.sum([each k in 1..20000: cheap(k + \$site.n)])",
        )
        Run(evaluation, site(1)).evaluate(evaluation.formula("p"))
        assertEquals(emptyList(), Run(evaluation, site(1)).evaluate(evaluation.formula("many")).errors, "20,000 calls kept")
        val kept = Run(evaluation, site(7), RunOptions(Budgets(steps = 100))).evaluate(evaluation.formula("p"))
        assertEquals(RunOutcome(400L, emptyList()), kept.outcome())
    }

    @Test
    fun `a run that reads eighty thousand formulas, each from the one before, keeps each once and reads none again`() {
        val chain = (1..80_000).joinToString("\n") { "x$it: x${it - 1} + 1" }
        val evaluation = loadOf("main" to "\$o: { v: #int }\nx0: \$o.v\n$chain").assertClean()
        val run = Run(evaluation, mapOf("o" to mapOf("v" to 1)))
        val read = (0..80_000).map { run.evaluate(evaluation.formula("x$it")) }
        assertEquals(emptyList(), read.flatMap { it.errors })
        assertEquals(80_001L, read.last().value.toHost())
    }

    @Test
    fun `a call that reads the run, itself or through what it calls, is kept for that run alone`() {
        val evaluation = loadedClean("${SITE}plus(x): ${costly}x + \$site.n : 0\nouter(x): ${costly}plus(x) : 0\nq: plus(1)\np: outer(1)")
        fun ranOn(answer: Int, names: List<String>): List<Any?> {
            val run = Run(evaluation, site(answer))
            return names.map { run.evaluate(evaluation.formula(it)).value.toHost() }
        }
        assertEquals(
            listOf(listOf(2L), listOf(6L), listOf(2L, 2L), listOf(8L)),
            listOf(ranOn(1, listOf("p")), ranOn(5, listOf("p")), ranOn(1, listOf("q", "p")), ranOn(7, listOf("p"))),
        )
    }

    @Test
    fun `what a run kept is not read where computing it again would re-enter a function`() {
        // `c(d)` gives 1 at the top, but inside `d` it would call `d` again, which the language refuses (SPEC §7.1).
        val reentry = "${siteOneContract}c(k): ${costly}k(\$site.one) : 0\nd(x): x == \$site.one ? 1 : c(d)\nfirst: c(d)\nsecond: d(0)"
        val (together, alone) = inOneRunAndAlone(reentry, siteOne, listOf("first", "second"))
        assertEquals(alone, together)
        assertEquals(ErrorCode.RECURSION, together[1].code())
        // `w(d)` read `c(d)` kept, so what `c(d)` entered, `w(d)` did too.
        val throughAKeptCall = "${siteOneContract}c(k): ${costly}k(\$site.one) : 0\nw(k): ${costly}c(k) : 0\n" +
            "d(x): x == \$site.one ? 1 : w(d)\nfirst: c(d)\nmiddle: w(d)\nsecond: d(0)"
        val (keptTogether, keptAlone) = inOneRunAndAlone(throughAKeptCall, siteOne, listOf("first", "middle", "second"))
        assertEquals(keptAlone, keptTogether)
        assertEquals(ErrorCode.RECURSION, keptTogether[2].code())
        // The way back to `f` goes through a formula, which no call of `f` names.
        val throughAFormula = "${SITE}big: lift(\$site.n)\nlift(x): ${costly}f(x + 1) : 0\n" +
            "f(y): y > 100 ? 0 : big + 1\nsmall: f(\$site.n - 150)"
        val (formulasTogether, formulasAlone) = inOneRunAndAlone(throughAFormula, site(200), listOf("big", "small"))
        assertEquals(formulasAlone, formulasTogether)
        assertEquals(ErrorCode.RECURSION, formulasTogether[1].code())
    }

    @Test
    fun `what a run kept is not shared lazily, nor computed by a function the run made`() {
        // `F` read inside `d` must read `c(d)` there, and so re-enter `d`, as a fresh `F` would.
        val container = "${siteOneContract}c(k): ${costly}k(\$site.one) : 0\nd(x): x == \$site.one ? 1 : F.a + 0\n" +
            "F: \$site.one > 0 && $costly{ a: c(d) } : {}\nG: d(0)"
        val (together, alone) = inOneRunAndAlone(container, siteOne, listOf("F", "G"))
        assertEquals(alone, together)
        assertEquals(ErrorCode.RECURSION, together[1].code())
        val made = siteOneContract +
            "box: \$site.one > 0 ? { c(k): ${costly}k(\$site.one) : 0, d(x): x == \$site.one ? 1 : c(d), first: c(d), second: d(0) } : {}"
        assertEquals(ErrorCode.RECURSION, inOneRunAndAlone(made, siteOne, listOf("box")).first[0].code())
        // `g` is the load's, but what it applies here the run made.
        val appliedByTheLoad = "${siteOneContract}g(k, v): ${costly}k(v) : 0\n" +
            "box: \$site.one > 0 ? { d(x): x == \$site.one ? 1 : g(d, 1), first: g(d, 1), second: d(0) } : {}"
        assertEquals(ErrorCode.RECURSION, inOneRunAndAlone(appliedByTheLoad, siteOne, listOf("box")).first[0].code())
    }

    @Test
    fun `a call that hands back its argument is computed again, so what it gives keeps its own place`() {
        val source = "${SITE}same(x): ${costly}x : x\na: same(\$site.n) & \"a\"\nb: same(\$site.n) & \"b\""
        val (together, alone) = inOneRunAndAlone(source, site(1), listOf("a", "b"))
        assertEquals(alone, together)
    }

    @Test
    fun `a call that says something is computed again, so each run says it`() {
        val evaluation = loadedClean("${SITE}f(k): $costly({ a: k * 2, b: 1 } & { a: 3 }).a : 0\np: f(\$site.n * 0 + 1)")
        assertEquals(
            listOf(listOf(ErrorCode.CONFLICT), listOf(ErrorCode.CONFLICT)),
            listOf(1, 2).map { count -> Run(evaluation, site(count)).evaluate(evaluation.formula("p")).errors.map { it.code } },
        )
    }

    @Test
    fun `a cycle one run closes leaves its formulas ⊥ for that run, and what the run kept as it was`() {
        val source = "${SITE}a: \$site.n > 0 ? b : 1\nb: a + 0\nc: ${costly}\$site.n * 2 : 0\nd: c + 1"
        val (together, alone) = inOneRunAndAlone(source, site(1), listOf("c", "a", "d", "b"))
        assertEquals(listOf(2L, null, 3L, null), together.map { it.value })
        assertEquals(listOf(ErrorCode.REFERENCE_CYCLE), together[1].errors.map { it.code })
        assertEquals(alone.map { it.value }, together.map { it.value })
    }

    @Test
    fun `an attempt the host's stack cuts short keeps nothing, so a run's steps never depend on its thread`() {
        // `deep` nests past a small stack, so the run is tried again on a wide one, after `kept` was computed and kept.
        val levels = 2_000
        val source = "${SITE}id(x): x\nkept(k): { for i in 1..200 { (\"x\${i}\"): i * k + \$site.n * 0 } }.x200\n" +
            "deep: " + "id(".repeat(levels) + "\$site.n" + ")".repeat(levels) + "\n" +
            "both: kept(\$site.n) + deep"
        val evaluation = loadOf("main" to source, options = LoadOptions(budgets = Budgets(depth = 20_000))).assertClean()
        val outcomes = {
            (1_000L..20_000L step 250L).map { steps ->
                Run(
                    evaluation,
                    site(1),
                    RunOptions(Budgets(steps = steps, depth = 20_000)),
                ).evaluate(evaluation.formula("both")).errors.map { it.code }
            }
        }
        assertEquals(onStack(bytes = 1L shl 30) { outcomes() }, onStack { outcomes() })
    }
}
