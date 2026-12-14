package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.annotationsOf
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.int
import dev.everydaythings.treadle.loadMany
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.provenanceOf
import dev.everydaythings.treadle.string
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** Provenance (SPEC §4.5): the definitions named where a struct was written, a host's route to their annotations. */
class ProvenanceTest {
    private val recipes = """
        #info: { name?: #string, _: _ }
        #recipe: #info & { @name: "Recipe", serves: #int }
        menu: { pancakes: #recipe & { serves: 4 }, waffles: #recipe & { serves: 2 } }
    """.trimIndent()

    @Test
    fun `a struct remembers the definition it was written against, and reaches its name through it`() {
        val evaluation = loadOne(recipes).assertClean()
        val pancakes = evaluation.field("menu.pancakes")
        assertEquals(listOf("#recipe"), provenanceOf(pancakes))
        assertEquals(emptyMap(), assertIs<StructValue>(pancakes).annotations, "the shape's annotations are not the value's")
        val kind = assertNotNull(annotationsOf(evaluation, provenanceOf(pancakes).single()))
        assertEquals("Recipe", assertIs<StringValue>(kind.fields.getValue("name").value).value, "it reaches them through its provenance")
    }

    @Test
    fun `a definition records what it names directly, not what those name`() {
        val evaluation = loadOne(recipes).assertClean()
        assertEquals(listOf("#recipe"), provenanceOf(evaluation.field("menu.pancakes")), "not [info, recipe]")
        assertEquals(listOf("#info"), provenanceOf(evaluation.definitions.getValue("recipe").value))
    }

    @Test
    fun `a mixin is recorded where it is worn, beside the shape it was worn with`() {
        val evaluation = loadOne(
            """
            #dish: { price: #int, _: _ }
            #spicy: { heat: "hot", _: _ }
            #mild: { heat: "mild", _: _ }
            curry: #dish & #spicy & { price: 9 }
            soup: #mild & #dish & { price: 5 }
            """.trimIndent(),
        ).assertClean()
        assertEquals(listOf("#dish", "#spicy"), provenanceOf(evaluation.field("curry")))
        assertEquals(listOf("#mild", "#dish"), provenanceOf(evaluation.field("soup")), "in the meet's order")
    }

    @Test
    fun `a definition of annotations alone is recorded where it is worn`() {
        val evaluation = loadOne(
            """
            #curry: { heat?: #int }
            #vegan: { @name: { full: "Vegan" } }
            tofu: #curry & #vegan & { heat: 3 }
            """.trimIndent(),
        ).assertClean()
        assertEquals(listOf("#curry", "#vegan"), provenanceOf(evaluation.field("tofu")))
    }

    @Test
    fun `co-authoring fragments each contribute theirs, and an edit keeps the base's`() {
        val evaluation = loadMany(
            recipes,
            """menu: { pancakes: { name: "Pancakes" } }""",
            "menu: { pancakes: { serves = 6 } }",
        ).assertClean()
        assertEquals("Pancakes", evaluation.string("menu.pancakes.name"))
        assertEquals(6L, evaluation.int("menu.pancakes.serves"))
        assertEquals(listOf("#recipe"), provenanceOf(evaluation.field("menu.pancakes")))
    }

    @Test
    fun `a narrowed disjunction keeps its surviving arm's`() {
        val evaluation = loadOne(
            """
            #circle: { radius: #int }
            #square: { side: #int }
            shape: (#circle | #square) & { side: 2 }
            """.trimIndent(),
        ).assertClean()
        assertEquals(listOf("#square"), provenanceOf(evaluation.field("shape")))
    }

    @Test
    fun `comprehension output is written against what its body names`() {
        val evaluation = loadOne(
            """
            #step: { n: #int }
            steps: { for i in [0, 1, 2] { ("s${'$'}{i}"): #step & { n: i } } }
            """.trimIndent(),
        ).assertClean()
        for (step in listOf("s0", "s1", "s2")) assertEquals(listOf("#step"), provenanceOf(evaluation.field("steps.$step")), step)
    }

    @Test
    fun `two values that differ only in provenance meet as one, and nothing reads it`() {
        val evaluation = loadMany(
            """
            #a: { v: #int }
            #b: { v: #int }
            x: #a & { v: 1 }
            """.trimIndent(),
            "x: #b & { v: 1 }",
        ).assertClean()
        assertEquals(1L, evaluation.int("x.v"))
        assertEquals(listOf("#a", "#b"), provenanceOf(evaluation.field("x")))
        val a = assertIs<StructValue>(evaluation.definitions.getValue("a").value)
        assertEquals(a, a.copy(provenance = listOf(evaluation.definitions.getValue("b"))), "provenance takes no part in equality")
    }

    @Test
    fun `only a struct carries it, and a constraint or a predeclared type records nothing`() {
        val evaluation = loadOne(
            """
            #small: 0..9
            n: #small & 3
            s: #string & "x"
            """.trimIndent(),
        ).assertClean()
        assertEquals(emptyList(), provenanceOf(evaluation.field("n")))
        assertEquals(emptyList(), provenanceOf(evaluation.field("s")))
    }

    @Test
    fun `a recursive definition meets itself, recording one value per definition`() {
        val evaluation = loadOne(
            """
            #node: { name?: #string, kids?: [ _: #node ] }
            tree: #node & { name: "a", kids: [ b: { name: "b", kids: [ c: { name: "c" } ] } ] }
            """.trimIndent(),
        ).assertClean()
        assertEquals(listOf("#node"), provenanceOf(evaluation.field("tree")))
        assertEquals(
            listOf("#node"),
            provenanceOf(evaluation.field("tree.kids.b")),
            "the entries an any-key rule admits are written against its shape",
        )
    }

    @Test
    fun `a definition written inside a container is named by the path it is written at`() {
        val evaluation = loadOne("menu: {\n  #course: { name: #string }\n  soup: #course & { name: \"Soup\" }\n}").assertClean()
        assertEquals(listOf("menu.#course"), provenanceOf(evaluation.field("menu.soup")))
    }
}
