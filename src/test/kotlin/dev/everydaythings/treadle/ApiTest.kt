package dev.everydaythings.treadle

import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.TokenKind
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.StructValue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The public surface a host builds on, where the conformance suite does not reach it. */
class ApiTest {
    private val environments =
        loadOf("environments" to "~environment: [\"dev\", \"staging\", \"prod\"]\n\$site: { port: #int }").assertClean().declarations

    @Test
    fun `a host's declarations hold the oracles' contracts too`() {
        val options = LoadOptions(declarations = environments)
        assertIs<FormulaValue>(loadOne("p: \$site.port", options = options).assertClean().field("p"))
        val refused = loadOne("p: \$site.port", options = options.withConstants(mapOf("site" to mapOf("port" to "eighty"))))
        assertEquals(listOf(ErrorCode.TYPE_MISMATCH), refused.codes())
    }

    @Test
    fun `a declared axis that the bundle declares again is a duplicate`() {
        val evaluation = loadOne("~environment: [\"a\"]", options = LoadOptions(declarations = environments))
        assertEquals(listOf(ErrorCode.DUPLICATE_NAME), evaluation.codes())
    }

    @Test
    fun `formulas lists each formula export reaches once, at the first path in field order, each step a name or an index`() {
        val evaluation =
            loadOne(
                "x: { t: \$device.now }\ny: x\nz: [1, \$device.now]\na: { b: \$device.now }\n\"a.b\": \$device.now",
                standardLibrary = true,
            )
        assertEquals(
            listOf(listOf("x", "t"), listOf("z", 1), listOf("a", "b"), listOf("a.b")),
            evaluation.formulas().map { it.path },
        )
        // A disjunction's default is listed at the disjunction's path, and an arm export leaves is not.
        assertEquals(listOf(listOf("t")), loadOne("t: *\$device.now | 0", standardLibrary = true).formulas().map { it.path })
        assertEquals(emptyList(), loadOne("t: \$device.now | *0\n#d: { f: \$device.now }", standardLibrary = true).formulas())
    }

    @Test
    fun `an instant is built from POSIX milliseconds within an instant's range`() {
        assertEquals(1_000L, assertIs<InstantValue>(instant(1_000)).epochMillis)
        assertEquals(ErrorCode.OUT_OF_RANGE, assertIs<Bottom>(instant(Long.MAX_VALUE)).error.code)
    }

    @Test
    fun `a span leads to the very fragment the host gave, though another is equal to it`() {
        val red = Fragment("common", "c: 1 & 2")
        val blue = Fragment("common", "c: 1 & 2")
        val main = Fragment("main", "use red\nuse blue")
        val evaluation = load(listOf(main), LoadOptions(imports = { bundle -> listOf(if (bundle == "red") red else blue) }))
        val given = STANDARD_LIBRARY + listOf(red, blue, main)
        assertEquals(given.size, evaluation.fragments.size)
        given.zip(evaluation.fragments).forEach { (fragment, loaded) -> assertSame(fragment, loaded) }
        val reached = evaluation.verify().map { error -> evaluation.fragments[checkNotNull(error.span.fragmentIndex)] }
        assertEquals(2, reached.size)
        assertSame(red, reached[0])
        assertSame(blue, reached[1])
    }

    @Test
    fun `a host tells a field no claim fills from one the claim states`() {
        val evaluation = loadOne("#recipe: { name: #string, serves?: #int }\npancakes: #recipe & { name: \"Pancakes\" }")
        val pancakes = assertIs<StructValue>(evaluation.field("pancakes"))
        assertFalse(pancakes.fields.getValue("name").isUnfilled)
        assertTrue(pancakes.fields.getValue("serves").isUnfilled)
    }

    @Test
    fun `a host tells a field a definition writes empty from one no definition writes`() {
        val evaluation =
            loadOne(
                "#course: { note?: #string }\n#dish: { starter?: #course, side?: #course, dessert?: #course }\n" +
                    "#soup: #dish & { starter: {}, side: { @doc: \"none\" } }\n#broth: #soup & { dessert: { note: \"pear\" } }\n" +
                    "broth: #broth & {}",
            )
        val broth = assertIs<StructValue>(evaluation.field("broth"))
        fun course(key: String) = assertIs<StructValue>(broth.fields.getValue(key).value)
        assertTrue(broth.fields.getValue("starter").isUnfilled)
        assertTrue(course("starter").isWrittenEmpty)
        assertFalse(course("side").isWrittenEmpty)
        assertFalse(course("dessert").isWrittenEmpty)
    }

    @Test
    fun `the bundle's definitions are read as a struct's are, each with its name, its value and where it is written`() {
        val evaluation = loadOne("#recipe: { serves: #int }\nbook: { #page: { n: 1 } }")
        val recipe = evaluation.definitions.getValue("recipe")
        assertEquals("recipe" to 1, recipe.name to recipe.span.line)
        assertIs<StructValue>(recipe.value)
        val page = assertIs<StructValue>(evaluation.field("book")).definitions.getValue("page")
        assertEquals("page" to 2, page.name to page.span.line)
    }

    @Test
    fun `a fragment is equal to another of the same name and source only`() {
        assertEquals(Fragment("a", "x: 1"), Fragment("a", "x: 1"))
        assertNotEquals(Fragment("a", "x: 1"), Fragment("a", "x: 2"))
    }

    @Test
    fun `a parse leaves its syntax errors on the document, and lex gives the tokens it reads, in order`() {
        val fragment = Fragment("t", "a: 1\nb: (2")
        val document = parse(fragment)
        assertEquals(listOf("a", "b"), document.entries.map { assertIs<NameKey>(assertIs<Field>(it).key).name })
        assertEquals(listOf(ErrorCode.SYNTAX), document.errors.map { it.code })
        assertEquals(
            "NAME COLON NUMBER NEWLINE NAME COLON OPEN_PAREN NUMBER END".split(" ").map(TokenKind::valueOf),
            lex(fragment).map { it.kind },
        )
    }

    @Test
    fun `a fragment's name is read in NFC, so two spellings of one name are one name, and a duplicate`() {
        val composed = Fragment("caf\u00e9", "a: 1")
        val decomposed = Fragment("cafe\u0301", "b: 2")
        assertEquals(composed.name, decomposed.name)
        assertEquals(listOf(ErrorCode.DUPLICATE_NAME), load(listOf(composed, decomposed), LoadOptions(standardLibrary = false)).codes())
    }

    @Test
    fun `a path from the root is written as an error writes one`() {
        assertEquals("steps[2].time", pathText(listOf("steps", 2, "time")))
        assertEquals("label.\"en-us\"", pathText(listOf("label", "en-us")))
    }

    @Test
    fun `VERSION is the version the build gives this jar, and LANGUAGE_VERSION the version SPEC specifies`() {
        val properties = File(System.getProperty("user.dir"), "gradle.properties").readText()
        assertEquals(Regex("""(?m)^version=(.+)$""").find(properties)?.groupValues?.get(1), VERSION)
        val spec = File(examplesDir().parentFile, "SPEC.md").readText()
        assertEquals(Regex("""This document specifies \*\*treadle ([0-9.]+)\*\*""").find(spec)?.groupValues?.get(1), LANGUAGE_VERSION)
    }

    @Test
    fun `a fragment named as another is a duplicate, said at the one kept`() {
        val first = Fragment("math", "a: 1")
        val second = Fragment("math", "b: 2")
        val evaluation = load(listOf(first, second))
        assertEquals(
            listOf(ErrorCode.DUPLICATE_NAME to first),
            evaluation.verify().map { it.code to evaluation.fragments[checkNotNull(it.span.fragmentIndex)] },
            "the host's first `math`, not the standard library's",
        )
    }

    @Test
    fun `what reads a field a shape leaves open awaits the names it reads`() {
        val evaluation = loadOne("#d: { k: #int, v: k * 2 }")
        val shape = assertIs<StructValue>(evaluation.definitions.getValue("d").value)
        assertEquals(setOf("k"), assertIs<Awaiting>(shape.fields.getValue("v").value).names)
    }

    @Test
    fun `a field carries its doc comment's text, a line each, for a host to read beside its value`() {
        val evaluation = loadOne("/// How many people one batch feeds.\n/// Four, unless doubled.\nserves: 4")
        val root = assertIs<StructValue>(evaluation.root)
        assertEquals(listOf("How many people one batch feeds.", "Four, unless doubled."), root.fields.getValue("serves").docs)
    }
}
