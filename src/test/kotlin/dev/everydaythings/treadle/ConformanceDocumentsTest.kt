package dev.everydaythings.treadle

import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The conformance suite's documents, each case a bundle (SPEC §2.7) beside its `expected.json`, and a test of its own. */
class ConformanceDocumentsTest {
    @TestFactory
    fun `every case comes out as the conformance suite expects`(): List<DynamicTest> {
        val cases = DocumentCorpus.cases()
        // A checkout without the spec submodule fails rather than skips: the suite is the claim of conformance.
        assertTrue(cases.isNotEmpty(), "the conformance suite has no cases")
        return cases.map { case ->
            DynamicTest.dynamicTest(case.name) {
                for ((expected, actual) in DocumentCorpus.disagreements(case)) assertEquals(expected, actual)
            }
        }
    }

    @TestFactory
    fun `verifying a case reports all its load met, and spends none of the load's steps`(): List<DynamicTest> =
        DocumentCorpus.cases().map { case ->
            DynamicTest.dynamicTest(case.name) {
                val loaded = DocumentCorpus.loadCase(case)
                val steps = loaded.budget.stepsTaken
                val said = loaded.verify()
                assertEquals(steps, loaded.budget.stepsTaken, "verification spent the load's steps")
                val verified = said.map { it.format() }
                val unsaid = loaded.found.map { it.format() }.filterNot(verified::contains)
                assertEquals(emptyList(), unsaid)
                assertEquals(steps, loaded.budget.stepsTaken, "reading what it said spent the load's steps")
            }
        }
}
