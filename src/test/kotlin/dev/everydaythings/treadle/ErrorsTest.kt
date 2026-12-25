package dev.everydaythings.treadle

import dev.everydaythings.treadle.schema.SchemaVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Errors as a host reads them (SPEC §12.2): where each is said, what it relates, how it formats and renders. */
class ErrorsTest {
    @Test
    fun `an error formats on one line, its code first, then its place where it has one`() {
        val duplicate = load(listOf(Fragment("kitchen", "serves = 4\nserves = 5"))).verify().single()
        assertEquals("duplicate-name: kitchen:2:1: `serves` is edited twice in one literal — keep one edit", duplicate.format())
        assertTrue("--> kitchen:2:1" in duplicate.render(), duplicate.render())
        // A budget exhausted by evaluation, and a missing @schema, belong to the whole load (SPEC §12.2).
        val steps = LoadOptions(budgets = Budgets(steps = 1_000))
        val exhausted = loadOf("main" to "x: { for i in 1..100000 { (\"k\${i}\"): i } }\n", options = steps).verify().single()
        assertEquals("budget-steps: a comprehension's range of 100,000 integers is longer than the steps left", exhausted.format())
        assertEquals("error[budget-steps]: ${exhausted.message}", exhausted.render())
        val unmarked = checkSchema(loadOf("main" to "a: 1\n"), SchemaVersion("example", 1)).single()
        assertEquals("schema-mismatch: this bundle has no `@schema` — add `@schema: { id: \"example\", version: 1 }`", unmarked.format())
    }

    @Test
    fun `a pattern's refusal is the character it refuses where the payload is the source read, else the literal`() {
        for (written in listOf(
            "p: pattern`ab(?:c)`",
            "p: pattern`a\\`b(?:c)`",
            "p: pattern`x\\\\(?:c)`",
            "p: pattern`a\r\nb(?:c)`",
            "p: (pattern`ab(?:c)`)",
        )) {
            val span = loadOne(written).verify().single().span
            assertEquals(written.indexOf("(?:") to written.indexOf("(?:") + 1, span.start to span.end, written)
        }
        // Interpolated, the payload's offsets are not the source's.
        val interpolated = "s: \"${"a".repeat(50)}\"\np: pattern`\${s}(?:x)`"
        val span = loadOne(interpolated).verify().single().span
        assertEquals(interpolated.indexOf("pattern`") to interpolated.length, span.start to span.end)
    }

    @Test
    fun `a conflict between fragments is said at the later one, and names the earlier`() {
        val error = loadOf("en" to "dish: { name: \"Soup\" }", "es" to "dish: { name: \"Sopa\" }").verify().single()
        assertEquals("es", error.span.fragment?.name)
        assertEquals("en", error.related.single().span.fragment?.name)
        assertTrue(error.format().startsWith("conflict: es:1:"), error.format())
        assertTrue("dish: { name: \"Sopa\" }" in error.render(), error.render())
    }

    @Test
    fun `a rendered error's caret stands under the columns its text takes on the screen, two for a wide character`() {
        val error = loadOne("名字: \"面条\" & \"米饭\"").verify().single()
        assertEquals(listOf("  |", "1 | 名字: \"面条\" & \"米饭\"", "  | ${" ".repeat(15)}^^^^^^"), error.render().lines().subList(2, 5))
    }

    @Test
    fun `a column counts code points, so a character outside the BMP is one column`() {
        val error = loadOne("🍕: 1 & 2").verify().single()
        assertEquals(8, error.span.column)
        assertEquals(listOf("1 | 🍕: 1 & 2", "  | ${" ".repeat(8)}^"), error.render().lines().subList(3, 5))
    }

    @Test
    fun `a load's errors come in the order of their places, fragment by fragment in load order`() {
        val evaluation = loadOf(
            "a" to """
                #recipe: { name: #string, serves: #int }
                pancakes: #recipe & {
                  name: "Pancakes"
                  srves: 4
                }
            """.trimIndent(),
            "b" to "x: 1 & 2",
        )
        assertEquals(
            listOf("missing-required: a:2:1", "field-not-allowed: a:4:3", "conflict: b:1:8"),
            evaluation.verify().map { "${it.code}: ${it.span}" },
        )
    }

    @Test
    fun `a rendered line shows each tab as four spaces, and the caret stands under them`() {
        val error = loadOne("a: {\n\tb: 1 & 2\n}").verify().single()
        assertEquals(listOf("2 |     b: 1 & 2", "  | ${" ".repeat(11)}^"), error.render().lines().subList(3, 5))
    }

    @Test
    fun `a span names the fragment the host gave, so two loads of one text say equal errors`() {
        val given = Fragment("m", "x: 1 & 2")
        val first = loadOf("m" to "x: 1 & 2").verify()
        assertSame(given, load(listOf(given)).verify().single().span.fragment)
        assertEquals(first, load(listOf(given)).verify())
        assertEquals(first, loadOf("m" to "x: 1 & 2").verify())
        assertTrue(first != loadOf("n" to "x: 1 & 2").verify())
    }

    @Test
    fun `an error in a fragment of an imported bundle is placed by the bundle's name and the fragment's`() {
        val imported = listOf(Fragment("main", "y: 1 & 2"))
        val options = LoadOptions(imports = { if (it == "pantry") imported else null })
        val evaluation = loadOf("main" to "use pantry\nx: 1", options = options)
        val error = evaluation.verify().single()
        assertEquals("pantry", error.span.bundle)
        assertEquals("pantry:main", error.span.placeName)
        assertSame(imported[0], error.span.fragment)
        assertSame(imported[0], evaluation.fragments[checkNotNull(error.span.fragmentIndex)])
        assertEquals("conflict: pantry:main:1:8: y: 2 and 1 are different values", error.format())
        assertTrue("--> pantry:main:1:8\n" in error.render(), error.render())
    }

    @Test
    fun `a rendered error shows a character no one can see by its escape, and lines the caret up under that`() {
        val error = loadOf("kitchen" to "label: \"a\u202Eb\" & 2\n").verify().single()
        assertEquals(listOf("1 | label: \"a\\u{202E}b\" & 2", "  | ${" ".repeat(22)}^"), error.render().lines().subList(3, 5))
    }

    @Test
    fun `a rendered error shows the line it points at, with a caret under it`() {
        val error = loadOf("kitchen" to "serves: 4${"\n".repeat(9)}prep: 10 & 20\n").verify().single()
        assertEquals(
            listOf(
                "error[conflict]: prep: 20 and 10 are different values",
                "  --> kitchen:10:12",
                "   |",
                "10 | prep: 10 & 20",
                "   |            ^^",
                "  note: the other value (kitchen:10:7)",
            ).joinToString("\n"),
            error.render(),
        )
    }

    @Test
    fun `two edits of one field in one literal are said at the later, naming the earlier`() {
        val source = "x: { a = 1, a = 2, @n = 1, @n = 2, \"q r\" = 1, \"q r\" = 2, (\"s\") = 1, (\"s\") = 2 }"
        assertEquals(
            listOf(
                "duplicate-name | a = 2 | a = 1",
                "duplicate-name | @n = 2 | @n = 1",
                "duplicate-name | \"q r\" = 2 | \"q r\" = 1",
                "duplicate-name | (\"s\") = 2 | (\"s\") = 1",
            ),
            loadOne(source).verify().map { error ->
                (listOf(error.code.text, source.at(error.span)) + error.related.map { source.at(it.span) }).joinToString(" | ")
            },
        )
    }

    @Test
    fun `every code in the vocabulary is one the conformance suite reports, and the suite reports no other`() {
        // A code nothing reports is dead, and one the vocabulary lacks disagrees with SPEC Appendix C.
        val reported = DocumentCorpus.cases().flatMapTo(sortedSetOf()) { case ->
            (DocumentCorpus.expectedOf(case).errors + case.runs.flatMap { it.expected.errors }).map { it.code }
        }
        assertEquals(ErrorCode.entries.mapTo(sortedSetOf()) { it.text }, reported)
    }
}
