package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Bottom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A run (SPEC §10.4, §11): one budget and one report for every formula it evaluates, apart from the load's and other runs'. */
class RunTest {
    private val meter = "\$meter: { reading: #int }\n"
    private val answers = mapOf("meter" to mapOf("reading" to 1))

    @Test
    fun `a cycle two formulas of one run reach is said once in the run, by the first to reach it`() {
        // Whether `a` reads `b` is the oracle's to decide, so only a run closes the cycle.
        val evaluation = loadedClean("${SITE}a: \$site.n > 0 ? b : 1\nb: a + 0")
        val site = mapOf("site" to mapOf("n" to 1))
        val run = Run(evaluation, site)
        val (first, second) = listOf("a", "b").map { run.evaluate(evaluation.formula(it)) }
        assertIs<Bottom>(first.value)
        assertIs<Bottom>(second.value)
        assertEquals(listOf("this read of `b` depends on itself at this run"), first.errors.map { it.message })
        assertEquals(emptyList(), second.errors, "the second formula of the run is ⊥ silently")
        assertEquals(
            listOf(listOf(ErrorCode.REFERENCE_CYCLE), listOf(ErrorCode.REFERENCE_CYCLE)),
            listOf("a", "b").map { name -> evaluation.runField(name, site).errors.map { it.code } },
            "separate runs each say it",
        )
    }

    @Test
    fun `an answer short of its contract is said once in the run, by the first formula to read it`() {
        val evaluation = loadedClean("\$site: { n: #int, m: #int }\na: \$site.n\nb: \$site.m")
        val site = mapOf("site" to mapOf("n" to 5))
        val run = Run(evaluation, site)
        val (first, second) = listOf("a", "b").map { run.evaluate(evaluation.formula(it)) }
        assertEquals(listOf("\$site.m: the host's answer gives it no value — `\$site` requires #int"), first.errors.map { it.message })
        assertEquals(emptyList(), second.errors, "the same fault, said once for the run")
        assertEquals(
            listOf(ErrorCode.MISSING_REQUIRED),
            evaluation.runField("b", site).errors.map { it.code },
            "a run of its own says it again",
        )
    }

    @Test
    fun `formulas share their run's budget, and once it is spent every later one is ⊥`() {
        val sum = (1..40).joinToString(" + ") { "\$meter.reading" }
        val evaluation = loadOne(meter + "a: $sum\nb: $sum\nc: \$meter.reading").assertClean()
        val run = Run(evaluation, answers, RunOptions(budgets = Budgets.DEFAULT.withSteps(150)))
        assertEquals(40L, run.evaluate(evaluation.formula("a")).value.toHost())
        assertIs<Bottom>(run.evaluate(evaluation.formula("b")).value)
        assertIs<Bottom>(run.evaluate(evaluation.formula("c")).value)
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), run.errors.map { it.code })
    }

    @Test
    fun `a run's budgets are the load's unless it is given its own`() {
        // Cheap at load, which stops at the oracle; at a run the sum costs more than 150 steps.
        val sum = (1..80).joinToString(" + ") { "1" }
        val evaluation = loadOne(
            meter + "a: \$meter.reading > 0 ? $sum : 0",
            options = LoadOptions(budgets = Budgets.DEFAULT.withSteps(150)),
        ).assertClean()
        assertIs<Bottom>(Run(evaluation, answers).evaluate(evaluation.formula("a")).value)
        assertEquals(80L, Run(evaluation, answers, RunOptions(budgets = Budgets.DEFAULT)).evaluate(evaluation.formula("a")).value.toHost())
    }

    @Test
    fun `a run charges the size of each formula's value to its steps`() {
        val levels = (1..22).joinToString(", ") { "l$it: { a: l${it - 1}, b: l${it - 1} }" }
        val evaluation = loadedClean("${SITE}x: \$site.n > 0 ? { l0: { f: 1 }, $levels }.l22 : 0")
        val past = evaluation.runField("x", mapOf("site" to mapOf("n" to 1)))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), past.errors.map { it.code })
        assertIs<Bottom>(past.value)
    }

    @Test
    fun `what a run spends and says is its own, never the load's or another run's`() {
        val evaluation = loadOne(meter + "a: \$meter.reading + \"x\"").assertClean()
        val loadSpent = evaluation.budget.stepsTaken
        val first = Run(evaluation, answers).also { it.evaluate(evaluation.formula("a")) }
        val second = Run(evaluation, answers)
        assertEquals(listOf(ErrorCode.TYPE_MISMATCH), second.evaluate(evaluation.formula("a")).errors.map { it.code })
        assertEquals(first.budget.stepsTaken, second.budget.stepsTaken, "each run spends from a budget of its own")
        assertEquals(loadSpent, evaluation.budget.stepsTaken)
        assertEquals(emptyList(), evaluation.verify())
    }
}
