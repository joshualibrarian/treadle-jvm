package dev.everydaythings.treadle.pattern

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** The pattern engine's own API (SPEC §8.2): what a refusal says, the budgets' bounds, and equality by source and steps. */
class PatternTest {
    private fun refusal(source: String, budgets: Budgets = Budgets.DEFAULT): PatternException =
        assertFailsWith<PatternException> { Pattern.compile(source, PatternOptions(budgets)) }

    @ParameterizedTest
    @ValueSource(strings = ["^abc", "abc$", "(?:ab)", "(?=ab)", "a*?", "(a?)*", "a{5,2}", "\\q", "[\\D]"])
    fun `what the portable subset leaves out is pattern-refused`(source: String) {
        assertEquals(ErrorCode.PATTERN_REFUSED, refusal(source).code)
    }

    @Test
    fun `a refusal says what it refuses`() {
        assertEquals("this `(` is never closed", refusal("(a").message)
        assertEquals("this `)` closes no group — write `\\)` for the character", refusal("a)").message)
        assertEquals("this `[` is never closed", refusal("[").message)
        assertEquals("the pattern ends in a lone `\\` — write `\\\\` for the character", refusal("a\\").message)
        assertEquals("`*?` is a lazy quantifier — write `*`", refusal("a*?").message)
        assertEquals(
            "this quantifier repeats what can match nothing — make each repetition match at least one character",
            refusal("(a?)*").message,
        )
    }

    @Test
    fun `a match says whether it matches, and refuses to answer past the steps the pattern was compiled within`() {
        val letters = Pattern.compile("[a-z]+")
        assertEquals(true, letters.matches("treadle"))
        assertEquals(false, letters.matches("treadle!"))
        val exhausted = assertFailsWith<PatternException> { letters.matches("a".repeat(60_000)) }
        assertEquals(ErrorCode.BUDGET_PATTERN_STEPS, exhausted.code)
        assertEquals("matching pattern`[a-z]+` took more than 100,000 steps", exhausted.message)
        assertNull(exhausted.offset)
        assertEquals(true, Pattern.compile("[a-z]+", PatternOptions(Budgets(patternSteps = 1_000_000))).matches("a".repeat(60_000)))
    }

    @Test
    fun `a refusal's offset is where in the source it is, and none where the whole pattern is at fault`() {
        assertEquals(3, refusal("abc(?:d)").offset)
        assertEquals(1, refusal("a[b").offset)
        assertNull(refusal("(a{100}){200}").offset)
    }

    @Test
    fun `groups nest only as deep as the depth budget`() {
        val budgets = Budgets(depth = 10)
        Pattern.compile("(".repeat(10) + "a" + ")".repeat(10), PatternOptions(budgets))
        assertEquals(ErrorCode.BUDGET_DEPTH, refusal("(".repeat(11) + "a" + ")".repeat(11), budgets).code)
    }

    @Test
    fun `a bounded repetition counts toward the program budget`() {
        assertEquals(ErrorCode.BUDGET_PATTERN_PROGRAM, refusal("(a{100}){200}").code)
    }

    @Test
    fun `equality is by source and the steps a match may take, so a cache can key on it`() {
        assertEquals(Pattern.compile("[a-z]+"), Pattern.compile("[a-z]+"))
        assertEquals(Pattern.compile("[a-z]+").hashCode(), Pattern.compile("[a-z]+").hashCode())
        assertNotEquals(Pattern.compile("[a-z]+"), Pattern.compile("[a-z]+", PatternOptions(Budgets(patternSteps = 1_000_000))))
    }

    @Test
    fun `a host's match takes only the pattern steps, so two equal patterns answer every subject alike`() {
        val fewSteps = Pattern.compile("a*", PatternOptions(Budgets(steps = 50, patternSteps = 1_000)))
        val manySteps = Pattern.compile("a*", PatternOptions(Budgets(patternSteps = 1_000)))
        assertEquals(manySteps, fewSteps)
        assertEquals(true, fewSteps.matches("a".repeat(100)))
    }
}
