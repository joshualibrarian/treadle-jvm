package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.KeyedValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** A load and its verification (SPEC §12.2): the load says what reading met; verification says every error the load finds. */
class VerifyTest {
    private fun codesAndPaths(errors: List<TreadleError>) = errors.map { it.code to it.path }

    @Test
    fun `a demand nothing answers is said by verification, not by the reading`() {
        val evaluation = loadOne("#s: { a: #int }\nx: #s & {}")
        assertEquals(emptyList(), evaluation.found)
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED to "x.a"), codesAndPaths(evaluation.verify()))
    }

    @Test
    fun `a conflict is met by the reading itself`() {
        assertEquals(listOf(ErrorCode.CONFLICT), loadOne("x: 1 & 2").found.map { it.code })
    }

    @Test
    fun `a shape nothing uses is said by verification`() {
        val evaluation = loadOne("#s: { a: 1 & 2 }\nx: 1")
        assertEquals(emptyList(), evaluation.found)
        assertEquals(listOf(ErrorCode.CONFLICT to "#s.a"), codesAndPaths(evaluation.verify()))
    }

    @Test
    fun `a shape a claim reads is met by the reading`() {
        val evaluation = loadOne("#s: { a: 1 & 2 }\nx: #s")
        assertEquals(codesAndPaths(evaluation.verify()), codesAndPaths(evaluation.found))
    }

    @Test
    fun `a read no one can tell apart is said by verification`() {
        val evaluation = loadOne("x: (*1 | 2) & (1 | *2)")
        assertEquals(emptyList(), evaluation.found)
        assertEquals(listOf(ErrorCode.AMBIGUOUS_DEFAULT to "x"), codesAndPaths(evaluation.verify()))
    }

    @Test
    fun `two defaults written in one disjunction are met by the reading`() {
        assertEquals(listOf(ErrorCode.AMBIGUOUS_DEFAULT), loadOne("x: *1 | *2").found.map { it.code })
    }

    @Test
    fun `what a host's meet reads before the load is verified leaves the load's demands to its verification`() {
        val evaluation = loadOf("main" to "#pair: { c: _, n: 1 }\na: { d: c }", "zzz" to "a = #pair")
        evaluation.meet(fromHost(1), fromHost(2))
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED to "a.c"), codesAndPaths(evaluation.verify()))
    }

    @Test
    fun `reflection before the load is verified says nothing to its verification`() {
        val evaluation = loadOf(
            "main" to "#order: { gift?: #bool, wrapping?: { paper?: #string, lining?: #string }, " +
                "?gift: { wrapping: { lining: paper } } }\nada: #order & { gift: true, wrapping: { paper: \"gold\" } }",
            standardLibrary = true,
        )
        describeDefinitions(evaluation)
        assertEquals(emptyList(), evaluation.verify())
    }

    @Test
    fun `what only verification reports is left to it, on the load's budget`() {
        val unused = (0 until 3_000).joinToString("\n") { "#d$it: { a: #int, b: a + 1, c: { d: b * 2 } }" }
        val evaluation = loadOne("x: 1\n$unused", options = LoadOptions(budgets = Budgets(steps = 60_000)))
        assertEquals(emptyList(), evaluation.found)
        assertEquals(mapOf("x" to 1L), evaluation.toHost())
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.verify().map { it.code })
        assertIs<Bottom>(evaluation.root)
    }

    @Test
    fun `a load is verified once`() {
        val evaluation = loadOne("#s: { a: #int }\nx: #s & {}")
        assertSame(evaluation.verify(), evaluation.verify())
    }

    @Test
    fun `a host's question asks the same before and after the load is verified`() {
        fun asked(verifiedFirst: Boolean): List<Any> {
            val evaluation = loadOne("#r: { a: #int }\n#s: { b: 1 & 2 }\n#c: { d: { e: 1 & 2 } }\n\$site: #c\nx: #r & {}")
            if (verifiedFirst) evaluation.verify()
            val definitions = evaluation.definitions
            return listOf(
                codesAndPaths(evaluation.meet(definitions.getValue("s").value, fromHost(emptyMap<String, Any>())).errors),
                codesAndPaths(evaluation.unansweredDemands((evaluation.root as KeyedValue).fields.getValue("x").value)),
                describeContracts(evaluation).toString(),
            )
        }
        assertEquals(asked(verifiedFirst = true), asked(verifiedFirst = false))
    }
}
