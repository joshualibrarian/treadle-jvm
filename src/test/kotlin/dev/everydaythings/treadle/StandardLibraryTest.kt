package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.PatternValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** The standard library this jar carries (SPEC §12.5): it loads clean, and a host can leave it out. */
class StandardLibraryTest {
    @Test
    fun `the standard library is its four fragments, in load order`() {
        assertEquals(listOf("types", "math", "measures", "device"), STANDARD_LIBRARY.map { it.name })
    }

    @Test
    fun `the standard library loads clean, its facets in nesting order`() {
        val library = load(STANDARD_LIBRARY, LoadOptions(standardLibrary = false)).assertClean()
        assertEquals(setOf("bool", "number", "text", "image", "label", "localeTag"), library.definitions.keys)
        assertEquals(listOf("size", "locale"), library.declarations.facets.map { it.name })
    }

    @Test
    fun `a host reads a locale tag by the library's own #localeTag`() {
        val library = load(STANDARD_LIBRARY, LoadOptions(standardLibrary = false)).assertClean()
        assertEquals(assertIs<PatternValue>(library.definitions.getValue("localeTag").value).pattern.source, Locales.LOCALE_TAG.source)
        for (tag in listOf("en", "zh-Hant", "es-419", "de-DE-1996", "sl-rozaj", "EN", "e", "en_US", "x-pirate", "en-")) {
            val accepted = load(listOf(Fragment("main", "t: #localeTag & \"$tag\""))).verify().isEmpty()
            val written = loadMany("name: { \"$tag\": \"x\" }").assertClean().field("name")
            assertEquals(if (accepted) listOf(tag) else emptyList(), localeTags(written), tag)
        }
    }

    @Test
    fun `a bundle of exactly the library's fragments is the library, and loads with nothing ahead of it`() {
        for (standardLibrary in listOf(true, false)) {
            val library = load(readBundle(coreDir().toPath()), LoadOptions(standardLibrary = standardLibrary)).assertClean()
            assertEquals(listOf("device", "math", "measures", "types"), library.fragments.map { it.name })
            assertEquals(0.0, Run(library).call(library.field("math.ln"), listOf(1)).value.toHost(), "its math holds the primitives")
        }
    }

    @Test
    fun `a bundle that holds the library's fragments beside one more loads behind the library`() {
        val evaluation = load(readBundle(coreDir().toPath()) + Fragment("main", "x: 1"))
        assertEquals(STANDARD_LIBRARY.size * 2 + 1, evaluation.fragments.size)
        assertEquals(setOf(ErrorCode.CONFLICT, ErrorCode.DUPLICATE_NAME), evaluation.codes().toSet())
    }

    @Test
    fun `the library loaded as the bundle spends one budget whether a host hands it over parsed or as its text`() {
        val options = LoadOptions(standardLibrary = false, budgets = Budgets.DEFAULT.withSteps(300))
        val asText = STANDARD_LIBRARY.map { Fragment(it.name, it.source) }
        val (given, written) = listOf(STANDARD_LIBRARY, asText).map { load(it, options).assertClean() }
        assertEquals(given.budget.stepsTaken, written.budget.stepsTaken)
    }

    @Test
    fun `a fragment is the library's where its name and its text are, never by its name alone`() {
        val options = LoadOptions(budgets = Budgets.DEFAULT.withSteps(1000))
        val named = Fragment("types", "x: [each i in 1..5000: i * 2]")
        val beside = listOf("math", "measures", "device").map { Fragment(it, "") }
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), load(listOf(named) + beside, options).codes())
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), load(listOf(named), options).codes())
    }

    @Test
    fun `a host that loads the library itself gets it whole, its primitives included`() {
        val document = Fragment("main", "x: math.ln(1.0)\ny: math.sum([1, 2])")
        val evaluation = load(STANDARD_LIBRARY + document, LoadOptions(standardLibrary = false)).assertClean()
        assertEquals(mapOf("x" to 0.0, "y" to 3L), evaluation.toHost())
    }

    @Test
    fun `only the library's own math holds the primitives, whatever a host names its fragments`() {
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), loadOf("math" to "math: { half(x): x / 2 }\ny: math.ln(1)").codes())
    }

    @Test
    fun `the library is read and checked once, under the default budgets, whatever budgets a host gives`() {
        assertSame(StandardLibrary.parsed(), StandardLibrary.parsed())
        val small = listOf(1, 2, 3).map { Budgets.DEFAULT.withDepth(it) } +
            listOf(1, 8).map { Budgets.DEFAULT.withNumberBits(it) } + Budgets.DEFAULT.withPatternProgram(1) + Budgets.DEFAULT.withFields(1)
        for (budgets in small) {
            val evaluation = loadOf("main" to "x: 1", standardLibrary = true, options = LoadOptions(budgets = budgets))
            assertEquals(emptyList(), evaluation.verify().map { it.format() }, budgets.toString())
            assertSame(STANDARD_LIBRARY[0], evaluation.fragments[0], "every load holds the library as it was read once")
        }
        val shallow = LoadOptions(budgets = Budgets.DEFAULT.withDepth(1))
        val own = loadOf("main" to "p: pattern`((a))`", standardLibrary = true, options = shallow)
        assertEquals(listOf("this pattern nests groups deeper than 1 level"), own.messages())
        fun spent(standardLibrary: Boolean) = loadOf("main" to "x: 1", standardLibrary = standardLibrary).budget.stepsTaken
        assertEquals(spent(standardLibrary = false), spent(standardLibrary = true))
    }

    @Test
    fun `what a document evaluates of the library spends the document's budgets`() {
        fun codesUnder(source: String, budgets: Budgets) =
            loadOf("main" to source, standardLibrary = true, options = LoadOptions(budgets = budgets)).codes()
        assertEquals(listOf(ErrorCode.BUDGET_FIELDS), codesUnder("x: { a: 1, b: 2 }", Budgets.DEFAULT.withFields(2)))
        assertEquals(listOf(ErrorCode.BUDGET_NUMBER_BITS), codesUnder("x: 1ns + 1s", Budgets.DEFAULT.withNumberBits(8)))
        assertEquals(listOf(ErrorCode.BUDGET_PATTERN_STEPS), codesUnder("x: #localeTag & \"en\"", Budgets.DEFAULT.withPatternSteps(1)))
    }

    @Test
    fun `a load puts the standard library in front unless told not to`() {
        val text = listOf(Fragment("main", "x: #text & \"a\""))
        load(text).assertClean()
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), load(text, LoadOptions(standardLibrary = false)).codes())
    }
}
