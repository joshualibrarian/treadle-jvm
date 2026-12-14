package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.ImportResolver
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Locales
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.int
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.string
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.ListValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** Importing a bundle (SPEC §2.8): treadle has no filesystem, so the host resolves its name ([LoadOptions.imports]). */
class UseTest {
    private val shelf: Map<String, List<Fragment>> = mapOf(
        "styles" to listOf(Fragment("colours", "use fonts\ncolours: 12\nlogo: { icon: \"🎨\" }")),
        "fonts" to listOf(Fragment("faces", "faces: [\"serif\"]")),
        // A cycle: each imports the other.
        "ping" to listOf(Fragment("ping", "use pong\nping: 1")),
        "pong" to listOf(Fragment("pong", "use ping\npong: 2")),
    )

    /** The shelf, each bundle it is asked for noted in [asked]. */
    private fun shelfAsked(asked: MutableList<String>, shelf: Map<String, List<Fragment>> = this.shelf) = ImportResolver { name ->
        asked += name
        shelf[name]
    }

    @Test
    fun `an edit of a function an import's locale wrote replaces that language's alone`() {
        val cookbook = listOf(
            Fragment("dish", "dish: { serves: 4, batches(guests): math.ceil(guests / serves) }"),
            Fragment("locale/en", "dish: { caption(guests): \"\${batches(guests)} batches for \${guests}\" }"),
            Fragment("locale/es", "dish: { caption(guests): \"\${batches(guests)} tandas para \${guests}\" }"),
        )
        val evaluation = loadOf(
            "main" to "use cookbook",
            "locale/en" to "dish: { caption(guests) = \"\${batches(guests)} rounds for \${guests}\" }",
            standardLibrary = true,
            options = LoadOptions(imports = { if (it == "cookbook") cookbook else null }),
        ).assertClean()
        val run = Run(evaluation)
        fun caption(tag: String) =
            run.call(assertNotNull(Locales.resolveLocalized(evaluation.field("dish.caption"), tag)), listOf(10)).value.toHost()
        assertEquals(listOf("3 rounds for 10", "3 tandas para 10"), listOf(caption("en"), caption("es")))
        assertEquals(mapOf("dish" to mapOf("serves" to 4L)), evaluation.toHost())
    }

    @Test
    fun `a use the shelf does not have is an unresolved-import error`() {
        val error = loadOf("t" to "use brandkit\na: 1", options = LoadOptions(imports = { shelf[it] })).verify().single()
        assertEquals(ErrorCode.UNRESOLVED_IMPORT to "this host has no bundle named `brandkit`", error.code to error.message)
    }

    @Test
    fun `an import splices its fragments in, recursively, before the importer's own`() {
        val evaluation = loadOf("t" to "use styles\nlogo = { icon: \"🖌\" }", options = LoadOptions(imports = { shelf[it] })).assertClean()
        assertEquals(12L, evaluation.int("colours"))
        // fonts arrived through styles's own `use`.
        assertIs<ListValue>(evaluation.field("faces"))
        // The importer's `=` edit replaces the import's, which it can only because the import came first.
        assertEquals("🖌", evaluation.string("logo.icon"))
    }

    @Test
    fun `a cycle terminates and each bundle arrives once`() {
        val asked = mutableListOf<String>()
        val evaluation = loadOf("t" to "use ping\nuse ping\nroot: 0", options = LoadOptions(imports = shelfAsked(asked))).assertClean()
        assertEquals(listOf("ping", "pong"), asked, "each asked for once, by name, and the cycle ends")
        assertEquals(1L, evaluation.int("ping"))
        assertEquals(2L, evaluation.int("pong"))
    }

    @Test
    fun `a host that splices an import itself says so with an empty answer`() {
        // The host put styles's fragment in by hand; `emptyList()` says so, and nothing doubles.
        val evaluation = loadOf(
            "colours" to "colours: 12",
            "t" to "use styles\na: 1",
            options = LoadOptions(imports = { emptyList() }),
        ).assertClean()
        assertEquals(12L, evaluation.int("colours"))
    }

    @Test
    fun `a bundle's use of itself never reaches the shelf`() {
        val asked = mutableListOf<String>()
        val evaluation = loadOf("recipes" to "use cookbook", options = LoadOptions(imports = shelfAsked(asked), bundleName = "cookbook"))
        assertEquals(listOf(ErrorCode.SELF_IMPORT), evaluation.verify().map { it.code })
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a use binds no field of its own`() {
        val evaluation = loadOf("main" to "use house_style\nn: 1", options = LoadOptions(imports = { emptyList() })).assertClean()
        assertEquals(mapOf("n" to 1L), evaluation.toHost())
    }

    @Test
    fun `an imported bundle that names itself is told so at its own line, and the rest of it arrives`() {
        val narcissus = mapOf("narcissus" to listOf(Fragment("narcissus", "use narcissus\nx: 1")))
        val evaluation = loadOf("t" to "use narcissus", options = LoadOptions(imports = { narcissus[it] }))
        val error = evaluation.verify().single()
        assertEquals(ErrorCode.SELF_IMPORT, error.code)
        assertEquals("`use narcissus` names the bundle it is in — delete it: its names are already in scope", error.message)
        assertEquals("narcissus:narcissus:1:1", error.span.toString())
        assertEquals(1L, evaluation.int("x"))
    }

    @Test
    fun `an imported bundle that holds two fragments of one name binds the first, and the later is a duplicate-name`() {
        val shelf = mapOf("E" to listOf(Fragment("m", "a: 1"), Fragment("m", "b: 2")))
        val evaluation = loadOf("t" to "use E", options = LoadOptions(imports = { shelf[it] }))
        val error = evaluation.verify().single()
        assertEquals(ErrorCode.DUPLICATE_NAME to "E:m:1:1", error.code to error.span.toString())
        assertEquals(mapOf("a" to 1L), evaluation.toHost())
    }

    @Test
    fun `a cycle back to the root is no self-import, and the root arrives once`() {
        val asked = mutableListOf<String>()
        val shelf = mapOf("b" to listOf(Fragment("b", "use a\ntheirs: 2")))
        val evaluation = loadOf(
            "a" to "use b\nmine: 1",
            options = LoadOptions(imports = shelfAsked(asked, shelf), bundleName = "a"),
        ).assertClean()
        assertEquals(listOf("b"), asked, "the root is never looked up on the shelf")
        assertEquals(1L, evaluation.int("mine"))
        assertEquals(2L, evaluation.int("theirs"))
    }
}
