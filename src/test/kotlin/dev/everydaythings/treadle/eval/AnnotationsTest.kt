package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Locales
import dev.everydaythings.treadle.annotationsOf
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.describeDefinitions
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.loadedClean
import dev.everydaythings.treadle.provenanceOf
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.shape
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TypeValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a host reads of annotations (SPEC §4.4): what each describes, and how a locale translates it. */
class AnnotationsTest {
    private val translated = arrayOf(
        "schema" to "#recipe: { serves?: #int }",
        "locale/en" to "#recipe: { serves?: { @name: { full: \"Serves\" } } }",
        "locale/es" to "#recipe: { serves?: { @name: { full: \"Raciones\" } } }",
        "main" to "x: #recipe & { serves: 1 }",
    )

    private val dish = """
        #source: { page: #int, @name: { full: "Source" } }
        #dish: {
          from?: #source & { @name: { full: "From" } }
          cook?: ~duration & { @name: { full: "Cooking time" } }
          diet?: ("vegan" | "vegetarian") & { @name: { full: "Suitable for" } }
        }
    """.trimIndent()

    private fun named(full: Any) = mapOf("name" to mapOf("full" to full))

    @Test
    fun `annotations met into a field describe it, in every locale they were written in`() {
        val evaluation = loadOf(*translated, standardLibrary = true).assertClean()
        assertEquals(
            named(mapOf("en" to "Serves", "es" to "Raciones")),
            annotationsOf(evaluation.definitions.getValue("recipe").value, "serves")?.toHost(),
        )
        val serves = describeDefinitions(evaluation).getValue("#recipe").shape.fields.single { it.name == "serves" }
        assertEquals(mapOf("full" to mapOf("en" to "Serves", "es" to "Raciones")), serves.annotations["name"])
    }

    @Test
    fun `annotations translate, each locale fragment naming a shape or a field in its language, and the languages merge`() {
        val evaluation = loadOf(
            "schema" to "#dish: { _: _ }\n#recipe: #dish & { course?: \"main\", _: _ }",
            "locale/en" to "#recipe: { @name: { full: \"Recipe\", abbrev: \"Rec\" } }",
            "locale/es" to "#recipe: { @name: { full: \"Receta\" } }",
            standardLibrary = true,
        ).assertClean()
        val recipe = assertIs<StructValue>(evaluation.definitions.getValue("recipe").value)
        val name = assertIs<StructValue>(assertNotNull(annotationsOf(recipe)).fields.getValue("name").value)
        assertEquals(mapOf("full" to mapOf("en" to "Recipe", "es" to "Receta"), "abbrev" to mapOf("en" to "Rec")), name.toHost())
        assertEquals("Receta", Locales.resolveText(name.fields.getValue("full").value, "es"))
        assertEquals(
            "main",
            assertIs<StringValue>(recipe.fields.getValue("course").value).value,
            "braces holding only annotations close none of the base's fields",
        )
        val meal = loadOf(
            "locale/en" to "#meal: { cook?: ~duration & { @name: { full: \"Cooking time\" } } }",
            "locale/es" to "#meal: { cook?: { @name: { full: \"Cocción\" } } }",
            "main" to "m: #meal & { cook: 30min }",
            standardLibrary = true,
        ).assertClean()
        assertEquals(
            named(mapOf("en" to "Cooking time", "es" to "Cocción")),
            annotationsOf(meal.definitions.getValue("meal").value, "cook")?.toHost(),
        )
        assertEquals(mapOf("m" to mapOf("cook" to mapOf("value" to 30L, "unit" to "min"))), meal.toHost(), "the type is not translated")
    }

    @Test
    fun `a shape's annotations are separate from its fields, name for name`() {
        val evaluation = loadedClean("#m: { @name: \"the shape\", name?: #string, _: _ }")
        val shape = assertIs<StructValue>(evaluation.definitions.getValue("m").value)
        assertEquals(mapOf("name" to "the shape"), annotationsOf(shape)?.toHost())
        val field = assertIs<TypeValue>(shape.fields.getValue("name").value)
        assertEquals(PrimitiveType.STRING, field.type, "the field of the same name is untouched")
    }

    @Test
    fun `two fragments may each annotate one shape, and their annotations meet`() {
        val evaluation = loadOf("a" to "#m: { @a: 1, _: _ }", "b" to "#m: { @b: 2, _: _ }", standardLibrary = true).assertClean()
        assertEquals(mapOf("a" to 1L, "b" to 2L), annotationsOf(evaluation.definitions.getValue("m").value)?.toHost())
    }

    @Test
    fun `a locale names a shape's field that reads a name, or a definition, as it names any other`() {
        val evaluation = loadOf(
            "schema" to "#size: #int | { across: #int }\n#recipe: { serves?: #int, portions?: { count: serves }, tin?: #size }",
            "locale/en" to "#recipe: { portions?: { @name: { full: \"Portions\" } }, tin?: { @name: { full: \"Tin\" } } }",
            standardLibrary = true,
        ).assertClean()
        val recipe = evaluation.definitions.getValue("recipe").value
        assertEquals(named(mapOf("en" to "Portions")), annotationsOf(recipe, "portions")?.toHost())
        assertEquals(named(mapOf("en" to "Tin")), annotationsOf(recipe, "tin")?.toHost())
    }

    @Test
    fun `a field of any type is described, and a named shape's field keeps that shape`() {
        val evaluation = loadOne(dish, standardLibrary = true).assertClean()
        val shape = evaluation.definitions.getValue("dish").value
        assertEquals(named("From"), annotationsOf(shape, "from")?.toHost())
        assertEquals(named("Cooking time"), annotationsOf(shape, "cook")?.toHost())
        assertEquals(named("Suitable for"), annotationsOf(shape, "diet")?.toHost())

        val fields = describeDefinitions(evaluation).getValue("#dish").shape.fields.associateBy { it.name }
        val from = fields.getValue("from")
        val (reference, described) = assertIs<SchemaType.All>(from.type).parts
        assertEquals(SchemaType.Reference("#source"), reference)
        assertEquals(
            listOf(setOf("name"), setOf("name")),
            listOf(assertIs<SchemaType.Struct>(described).shape.annotations.keys, from.annotations.keys),
            "what the field's value says of itself is beside the reference, and the field's",
        )
        assertEquals(
            named("Source"),
            annotationsOf(evaluation.definitions.getValue("source").value)?.toHost(),
            "#source keeps its own name",
        )
    }

    @Test
    fun `a struct-valued field's annotations are its value's own`() {
        val evaluation = loadOne(dish, standardLibrary = true).assertClean()
        val from = assertIs<StructValue>(evaluation.definitions.getValue("dish").value).fields.getValue("from")
        assertEquals(named("From"), annotationsOf(from.value)?.toHost(), "not the source's name: the field's")
    }

    @Test
    fun `a reference brings its shape, not its name, a derived definition names itself, and one that names nothing inherits nothing`() {
        val evaluation = loadedClean(
            """
            #info:   { a?: #int & { @name: { full: "A" } }, @name: { full: "Info" } }
            #author: #info & { @name: { full: "Author" } }
            #plain:  #info & { b?: #int }
            #dish:   { serves: #int, @name: { full: "Dish" } }
            #entree: #dish & { @name: { full: "Entrée" } }
            #menu:   { main?: #dish, sweet?: #entree }
            e: #entree & { serves: 4 }
            """.trimIndent(),
        )
        fun described(name: String, field: String? = null) = annotationsOf(evaluation.definitions.getValue(name).value, field)?.toHost()
        assertEquals(
            listOf("Info", "Author", "Dish", "Entrée").map { named(it) },
            listOf("info", "author", "dish", "entree").map { described(it) },
        )
        assertNull(described("plain"), "a definition that says nothing about itself inherits nothing")
        assertEquals(named("A"), described("plain", "a"), "what describes a field is the shape's")
        val shapes = describeDefinitions(evaluation)
        assertEquals(named("Author"), shapes.getValue("#author").annotations)
        assertEquals(emptyMap(), shapes.getValue("#plain").annotations)
        val menu = shapes.getValue("#menu").shape.fields.map { it.name to it.type }
        assertEquals(
            listOf("main" to SchemaType.Reference("#dish"), "sweet" to SchemaType.Reference("#entree")),
            menu,
            "the same fields as #dish, and still #entree",
        )
        // The base's name is one step away, through provenance (SPEC §4.5).
        assertEquals(listOf("#entree"), provenanceOf(evaluation.field("e")))
        assertEquals(listOf("#dish"), provenanceOf(evaluation.definitions.getValue("entree").value))
        assertNull(annotationsOf(evaluation.field("e")))
    }

    @Test
    fun `a definition of annotations alone names itself, and its name stays off the value`() {
        val evaluation = loadOne(
            """
            #curry: { heat?: #int, @name: { full: "Curry" } }
            #vegan: { @name: { full: "Vegan" } }
            tofu: #curry & #vegan & { heat: 3 }
            """.trimIndent(),
        ).assertClean()
        assertEquals(named("Vegan"), annotationsOf(evaluation.definitions.getValue("vegan").value)?.toHost())
        assertEquals(setOf("name"), describeDefinitions(evaluation).getValue("#vegan").annotations.keys)
        assertNull(annotationsOf(evaluation.field("tofu")), "neither name lands on the value written against both")
    }

    @Test
    fun `a claim inherits no annotations from the shape it satisfies`() {
        val evaluation = loadOne(
            """
            #p: { a?: #int & { @name: { full: "A" } }, o?: { k?: #int } & { @name: { full: "O" } }, @name: { full: "P" } }
            x: #p & { a: 1, o: { k: 2 } }
            """.trimIndent(),
        ).assertClean()
        assertEquals(mapOf("a" to 1L, "o" to mapOf("k" to 2L)), evaluation.field("x").toHost())
        assertNull(annotationsOf(evaluation.field("x"), "a"), "what describes a field stays with the shape")
        assertNull(annotationsOf(evaluation.field("x"), "o"))
        assertNull(annotationsOf(evaluation.field("x")), "and so does the shape's own")
        assertEquals(named("P"), annotationsOf(evaluation.definitions.getValue("p").value)?.toHost())
        assertEquals(named("O"), annotationsOf(evaluation.definitions.getValue("p").value, "o")?.toHost())
    }

    @Test
    fun `a container names itself wherever its annotation is written in it, and a locale translates it`() {
        for (source in listOf("steps: [ @name: { full: \"Steps\" }, mix: 1 ]", "steps: [ mix: 1, @name: { full: \"Steps\" } ]")) {
            val evaluation = loadOne(source, standardLibrary = true).assertClean()
            assertEquals(mapOf("steps" to mapOf("mix" to 1L)), evaluation.toHost(), source)
            assertEquals(named("Steps"), annotationsOf(evaluation.field("steps"))?.toHost(), source)
        }
        // A sequence names itself in brackets or is described by braces; a struct, by braces.
        val cases = listOf(
            "steps: [ mix: 1, fry: 2 ]" to "steps: [ @name: { full: \"%s\" } ]",
            "steps: [ mix: 1, fry: 2 ]" to "steps: { @name: { full: \"%s\" } }",
            "steps: { mix: 1, fry: 2 }" to "steps: { @name: { full: \"%s\" } }",
        )
        for ((main, locale) in cases) {
            val evaluation = loadOf(
                "main" to main,
                "locale/en" to locale.format("Steps"),
                "locale/es" to locale.format("Pasos"),
                // The standard library declares ~locale, the facet the directory names.
                standardLibrary = true,
            ).assertClean()
            assertEquals(named(mapOf("en" to "Steps", "es" to "Pasos")), annotationsOf(evaluation.field("steps"))?.toHost(), locale)
            assertEquals(named(mapOf("en" to "Steps", "es" to "Pasos")), annotationsOf(evaluation.root, "steps")?.toHost(), locale)
        }
    }

    @Test
    fun `a shape is not translated, and its annotations are`() {
        val evaluation = loadOf("locale/es" to "#recipe: { serves: #int, @name: \"Receta\" }", standardLibrary = true).assertClean()
        val recipe = assertIs<StructValue>(evaluation.definitions.getValue("recipe").value)
        assertIs<TypeValue>(recipe.fields.getValue("serves").value)
        val name = assertIs<StructValue>(recipe.annotations.getValue("name").value)
        assertEquals("Receta", assertIs<StringValue>(name.fields.getValue("es").value).value)
    }

    @Test
    fun `a shape that writes no annotation has none, and a refused edit in it is no annotation`() {
        val evaluation = loadOne("#d: { a: 1, b = 2 }", standardLibrary = true)
        assertEquals(listOf(ErrorCode.SYNTAX), evaluation.codes())
        assertNull(annotationsOf(evaluation.definitions.getValue("d").value))
    }
}
