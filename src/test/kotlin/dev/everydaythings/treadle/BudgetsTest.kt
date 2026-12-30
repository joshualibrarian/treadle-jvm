package dev.everydaythings.treadle

import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.schema.SchemaVersion
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.StringValue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Timeout
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The budgets as a host meets them (SPEC §11): the meter's latch, a run's own budgets, a budget's message. */
class BudgetsTest {
    @Test
    fun `a budget is a whole number, 0 or more, wherever a host gives one, and none can be removed`() {
        assertFailsWith<IllegalArgumentException> { Budgets(depth = -1) }
        assertFailsWith<IllegalArgumentException> { Budgets.DEFAULT.withSteps(-1) }
        assertEquals(Budgets(depth = 7), Budgets.DEFAULT.withDepth(7))
        val none = LoadOptions(budgets = Budgets(steps = 0))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOne("x: [each n in 1..3: n]", options = none).codes())
    }

    @Test
    fun `exhaustion latches, and the first reason stands`() {
        val budget = Budget(Budgets(steps = 5))
        repeat(10) { budget.step() }
        assertTrue(budget.isExhausted)
        // Every later charge fails at once, so the document unwinds with the first reason reported once.
        budget.field(1_000_000)
        assertFalse(budget.step())
        assertEquals(ErrorCode.BUDGET_STEPS, budget.exhaustion?.code)
    }

    @Test
    fun `the load's own exhaustion is said beside a placed one of the same budget`() {
        val chain = (0 until 600).joinToString("\n") { "a$it: a${it + 1} + 1" } + "\na600: 1"
        val evaluation = loadOne("p: ${"(".repeat(450)}1${")".repeat(450)}\n$chain")
        assertEquals(
            listOf(true, false),
            evaluation.verify().filter { it.code == ErrorCode.BUDGET_DEPTH }.map { it.span.isWritten },
            evaluation.verify().joinToString("\n") { it.format() },
        )
    }

    @Test
    fun `a load and a run each say what they spent`() {
        val budgets = Budgets(steps = 1_000)
        val spent = loadOne("\$host: { n: #int }\nx: 1 + 1\ny: \$host.n * 2", options = LoadOptions(budgets = budgets)).budget
        assertEquals(budgets, spent.budgets)
        assertTrue(spent.stepsTaken > 0)
        assertEquals(1_000L, spent.stepsTaken + spent.stepsLeft)
        assertNull(spent.exhaustion)
        val exhausted = loadOne("x: [each k in 1..100: k * 2]", options = LoadOptions(budgets = Budgets(steps = 10)))
        val exhaustion = assertNotNull(exhausted.budget.exhaustion)
        assertEquals(ErrorCode.BUDGET_STEPS, exhaustion.code)
        assertFalse(exhaustion.span.isWritten, "a budget is the load's as a whole")
        assertNull(exhaustion.span.fragmentIndex)
        assertEquals("budget-steps: ${exhaustion.message}", exhaustion.format())
        assertEquals(listOf(exhaustion), exhausted.verify(), "and the load reports it as it is")
        val evaluation = loadOne("\$host: { n: #int }\ny: \$host.n * 2").assertClean()
        val run = Run(evaluation, mapOf("host" to mapOf("n" to 3)))
        val before = run.budget.stepsTaken
        run.evaluate(evaluation.formula("y"))
        assertTrue(run.budget.stepsTaken > before, "a run spends its own budget, and says so")
    }

    @Test
    fun `a load past a budget is ⊥ and says so in its budget, and an ordinary one exhausts nothing`() {
        val doubling = "a0: \"xxxxxxxxxxxxxxxx\"\n" + (1..40).joinToString("\n") { "a$it: a${it - 1} + a${it - 1}" }
        val spent = loadOne("keep: \"this field is fine\"\n$doubling")
        assertEquals(listOf(ErrorCode.BUDGET_STRING_LENGTH), spent.codes())
        assertEquals(ErrorCode.BUDGET_STRING_LENGTH, spent.budget.exhaustion?.code)
        assertIs<Bottom>(spent.root)
        val ordinary = loadOne("id: \"pancakes\"\nsteps: [for step in [\"mix\", \"fry\"] { (step): { n: 1 } }]\nlabel: \"a \${id} b\"")
        assertNull(ordinary.assertClean().budget.exhaustion)
    }

    @Test
    fun `an arm whose meet exhausts a budget refutes nothing, so the exhaustion is said alone`() {
        val evaluation = loadOne(
            "x: #text & { \"en-Latn-GB\": \"a\" }",
            standardLibrary = true,
            options = LoadOptions(budgets = Budgets(patternSteps = 1)),
        )
        assertEquals(listOf(ErrorCode.BUDGET_PATTERN_STEPS), evaluation.codes())
    }

    @Test
    fun `a number budget is held by bit count, however many bits it allows`() {
        for (numberBits in listOf(1 shl 30, Int.MAX_VALUE)) {
            val evaluation = loadOne("x: 2 ^ 100", options = LoadOptions(budgets = Budgets(numberBits = numberBits))).assertClean()
            assertEquals(mapOf("x" to BigInteger.TWO.pow(100)), evaluation.toHost(), "$numberBits")
        }
    }

    @Test
    @Timeout(10)
    fun `the squaring bomb comes back promptly, with the reason once`() {
        // Unbudgeted, thirty squarings of 10 would be 2^30 digits.
        val evaluation = loadOne("x0: 10\n" + (1..30).joinToString("\n") { "x$it: x${it - 1} * x${it - 1}" })
        assertEquals(listOf(ErrorCode.BUDGET_NUMBER_BITS), evaluation.codes())
        assertEquals(listOf("an exact number grew past 4,096 bits"), evaluation.messages())
    }

    @Test
    fun `the axes, the contracts and the schema check are asked of the load verified, which spends what it spent`() {
        val source = listOf(
            "@schema: { id: \"k\", version: 1 }",
            "~tone: [\"casual\", \"formal\"]",
            "\$site: { n: #int }",
            "#squares: [each n in 1..2000: n * n]",
        ).joinToString("\n")
        val tight = LoadOptions(budgets = Budgets.DEFAULT.withSteps(loadOne(source).budget.stepsTaken + 5))
        val expected = SchemaVersion("k", 1)
        val asked = loadOne(source, options = tight)
        val axes = describeAxes(asked)
        val contracts = describeContracts(asked)
        val check = checkSchema(asked, expected)
        val verified = loadOne(source, options = tight)
        val taken = verified.budget.stepsTaken
        verified.verify()
        assertEquals(taken, verified.budget.stepsTaken, "verification spends budgets of its own")
        assertEquals(describeAxes(verified), axes)
        assertEquals(describeContracts(verified), contracts)
        assertEquals(checkSchema(verified, expected).map { it.message }, check.map { it.message })
    }

    @Test
    fun `a load that took its whole budget verifies on budgets of its own, and spends what it spent`() {
        val source = "#s: { a: #int, b: *2 | #int, c?: [...#s] }\nx: #s & { a: 1, c: [{ a: 2 }] }\ny: #s"
        val taken = loadOne(source).budget.stepsTaken
        val evaluation = loadOne(source, options = LoadOptions(budgets = Budgets.DEFAULT.withSteps(taken)))
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED), evaluation.verify().map { it.code })
        assertEquals(taken, evaluation.budget.stepsTaken)
        assertEquals(
            mapOf("x" to mapOf("a" to 1L, "b" to 2L, "c" to listOf(mapOf("a" to 2L, "b" to 2L))), "y" to mapOf("b" to 2L)),
            evaluation.toHost(),
        )
    }

    @Test
    fun `a pattern's matching is charged to the budget that runs it`() {
        val budget = Budget(Budgets(patternSteps = 10))
        assertFalse(Pattern.compile("a+b").matches("a".repeat(20), budget))
        assertEquals(ErrorCode.BUDGET_PATTERN_STEPS, budget.exhaustion?.code)
    }

    @Nested
    inner class Runs {
        @Test
        fun `a run spends a budget of its own, and one run's spending is not the next one's`() {
            // A host runs a formula again and again: what one run spent must not bankrupt the next.
            val evaluation = loadOne("\$host: { name: #string }\ngreet: \"hi \${\$host.name}\"").assertClean()
            val first = evaluation.runField(
                "greet",
                mapOf("host" to mapOf("name" to "x".repeat(4_000))),
                RunOptions(budgets = Budgets(stringLength = 100)),
            )
            assertEquals(ErrorCode.BUDGET_STRING_LENGTH, assertIs<Bottom>(first.value).error.code)
            assertEquals(listOf(ErrorCode.BUDGET_STRING_LENGTH), first.errors.map { it.code })
            assertTrue(evaluation.verify().isEmpty())
            assertEquals(
                "hi world",
                assertIs<StringValue>(evaluation.runField("greet", mapOf("host" to mapOf("name" to "world"))).value).value,
            )
        }

        @Test
        fun `what a run compiles and builds is held to the run's budgets, not the load's`() {
            val evaluation = loadOne(
                "\$host: { p: #string, n: #int }\nm: pattern`\${\$host.p}`\nu: 1m ^ \$host.n",
                standardLibrary = true,
            ).assertClean()
            val host = mapOf("host" to mapOf("p" to "a{1,20}", "n" to 20L))
            fun code(path: String, budgets: Budgets) =
                (evaluation.runField(path, host, RunOptions(budgets = budgets)).value as? Bottom)?.error?.code
            assertNull(code("m", Budgets.DEFAULT))
            assertEquals(ErrorCode.BUDGET_PATTERN_PROGRAM, code("m", Budgets(patternProgram = 10)))
            assertNull(code("u", Budgets.DEFAULT))
            assertEquals(ErrorCode.BUDGET_NUMBER_BITS, code("u", Budgets(numberBits = 16)))
        }

        @Test
        fun `a host's exact number in an answer is held to the run's number budget`() {
            val evaluation = loadOne("\$host: { n: #number }\nm: \$host.n * 2", standardLibrary = true).assertClean()
            val tiny = mapOf("host" to mapOf("n" to BigDecimal("1E-2000")))
            assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(evaluation.runField("m", tiny).value).error.code)
            assertFalse(evaluation.runField("m", tiny, RunOptions(budgets = Budgets.GENEROUS)).value is Bottom)
        }
    }
}
