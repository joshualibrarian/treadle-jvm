package dev.everydaythings.treadle

import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.pattern.PatternException
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Timeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** The conformance suite's patterns, `patterns.tsv`: each line a pattern that matches, rejects or is refused (SPEC §8.2). */
class ConformancePatternsTest {
    private class Case(val line: Int, val verb: String, val pattern: String, val argument: String)

    /** A subject's `\uXXXX` and `\u{X…}` decoded as a string decodes them; a pattern is taken exactly as written. */
    private fun decoded(subject: String): String {
        val decoded = StringBuilder()
        var index = 0
        while (index < subject.length) {
            if (subject.startsWith("\\u", index)) {
                index = when (val escape = scanCodePointEscape(subject, index + 2)) {
                    is UnicodeEscape.Ok -> {
                        decoded.appendCodePoint(escape.codePoint)
                        escape.end
                    }
                    is UnicodeEscape.Bad -> fail("patterns.tsv writes a bad escape in \"$subject\": ${escape.problem}")
                }
                continue
            }
            decoded.append(subject[index])
            index++
        }
        return decoded.toString()
    }

    private fun cases(): List<Case> = File(conformanceDir(), "patterns.tsv").readLines().mapIndexedNotNull { index, line ->
        if (line.isBlank() || line.startsWith("#")) return@mapIndexedNotNull null
        val columns = line.split("\t")
        assertTrue(columns[0] in setOf("match", "reject", "refuse"), "line ${index + 1}: bad verb \"${columns[0]}\"")
        Case(index + 1, columns[0], columns[1], columns.getOrElse(2) { "" })
    }

    /** What is wrong with [case]'s line, or null where it holds. */
    private fun disagreement(case: Case): String? {
        val compiled = try {
            Pattern.compile(case.pattern)
        } catch (refusal: PatternException) {
            return when {
                case.verb != "refuse" -> "refused, expected to compile: ${refusal.message}"
                case.argument !in refusal.message.orEmpty() ->
                    "refused, but the message does not contain \"${case.argument}\":\n    ${refusal.message}"
                else -> null
            }
        }
        if (case.verb == "refuse") return "expected a refusal naming \"${case.argument}\", but it compiled"
        // Generous: the conformance suite asserts verdicts, and an exhausted budget would be a different failure.
        val budget = Budget(Budgets.GENEROUS)
        val subject = decoded(case.argument)
        val matched = compiled.matches(subject, budget)
        if (budget.isExhausted) return "no verdict — the budget ran out: ${budget.exhaustion?.message}"
        val expected = case.verb == "match"
        return if (matched != expected) "against \"$subject\": got $matched, want $expected" else null
    }

    @TestFactory
    fun `every pattern of the conformance suite holds`(): List<DynamicTest> {
        val cases = cases()
        // A checkout without the spec submodule fails rather than skips: the suite is the claim of conformance.
        assertTrue(cases.isNotEmpty(), "the conformance suite has no patterns")
        return cases.map { case ->
            DynamicTest.dynamicTest("patterns.tsv:${case.line} ${case.verb} ${case.pattern}") { disagreement(case)?.let(::fail) }
        }
    }

    @Test
    @Timeout(10)
    fun `matching is linear, so a nest of repetitions against ten thousand characters answers at once`() {
        // A backtracking engine would try 2^10000 paths here.
        val budget = Budget(Budgets.GENEROUS)
        assertFalse(Pattern.compile("(a+)+b").matches("a".repeat(10_000) + "c", budget))
        assertFalse(budget.isExhausted)
    }
}
