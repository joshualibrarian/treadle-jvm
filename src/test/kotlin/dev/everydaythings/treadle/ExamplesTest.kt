package dev.everydaythings.treadle

import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/** The language's examples (its `examples/`), loaded as its README runs them: each clean at load and at a run. */
class ExamplesTest {
    /** An example's [paths], loaded as one bundle in the order given, and the file of [constants] answered at load. */
    private class Bundle(val paths: List<String>, val constants: String? = null)

    private val bundles = listOf(
        Bundle(listOf("bookshop")),
        Bundle(listOf("build-matrix")),
        Bundle(listOf("game/base")),
        Bundle(listOf("game/base", "game/mods/balance.treadle")),
        Bundle(listOf("game/base", "game/mods/undead.treadle")),
        Bundle(listOf("labels")),
        Bundle(listOf("radio")),
        Bundle(listOf("recipes"), constants = "recipes/guests.json"),
        Bundle(listOf("service"), constants = "service/cluster.json"),
        Bundle(listOf("units")),
    )

    /** The paths as the `treadle` command loads them: a directory in the directory form, a file named by its stem. */
    private fun loadedAt(paths: List<String>, constants: String? = null): Evaluation {
        val fragments = paths.flatMap { path ->
            val at = examplesDir().resolve(path)
            if (at.isDirectory) readBundle(at.toPath()) else listOf(Fragment(fragmentName(at.name), at.readText()))
        }
        return DocumentCorpus.loadWithConstants(fragments, constants?.let { Json.parseObject(examplesDir().resolve(it).readText()) })
    }

    /** What one run of every formula in the bundle says, the device's time the platform's. */
    private fun saidAtARun(evaluation: Evaluation): List<TreadleError> = buildList {
        val run = Run(evaluation)
        evaluation.toHost(
            ExportOptions(formula = { formula ->
                addAll(run.evaluate(formula).errors)
                ExportOptions.OMIT
            }),
        )
    }

    @Test
    fun `every example is one the suite loads`() {
        val examples = examplesDir().listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted()
        val loaded = bundles.flatMap { bundle -> bundle.paths.map { it.substringBefore('/') } }.toSet()
        assertEquals(emptyList(), examples.filter { it !in loaded })
    }

    @TestFactory
    fun `each example loads clean, and its formulas run clean`(): List<DynamicTest> = bundles.map { bundle ->
        DynamicTest.dynamicTest(bundle.paths.joinToString(" + ")) {
            val evaluation = loadedAt(bundle.paths, bundle.constants)
            assertEquals(emptyList(), evaluation.verify().map { it.format() })
            assertEquals(emptyList(), saidAtARun(evaluation).map { it.format() })
        }
    }

    @Test
    fun `the game's horde mod is refused, as its README says, for a function that calls itself and a loop past its budget`() {
        assertEquals(listOf(ErrorCode.RECURSION, ErrorCode.BUDGET_STEPS), loadedAt(listOf("game/base", "game/mods/horde.treadle")).codes())
    }
}
