package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.annotationsOf
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.describeAxes
import dev.everydaythings.treadle.describeContracts
import dev.everydaythings.treadle.describeDefinitions
import dev.everydaythings.treadle.describeType
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.schema.SchemaAxis
import dev.everydaythings.treadle.schema.SchemaField
import dev.everydaythings.treadle.schema.SchemaShape
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.schema.UnknownNote
import dev.everydaythings.treadle.shape
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.PrimitiveType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How a shape reads back as treadle-jvm's own [SchemaType]s, beyond what the conformance suite's reflect cases pin. */
class ReflectTest {
    @Test
    fun `a struct definition reads back its fields, types, conditionals, key rules and annotations`() {
        val evaluation = loadOne(
            """
            #tag: { full?: #string }
            #base: { @name?: #string, @summary?: #string }
            #order: #base & {
              @name: "Order"
              @summary: "What a guest asks for"
              gift?: #bool | #string
              message?: #string
              wrapping?: #string
              count: #int
              label?: #tag
              ?gift: { message: _, wrapping: _ }
              pattern`[a-z][a-z0-9]*`: #tag
              _: _
            }
            """.trimIndent(),
            standardLibrary = true,
        ).assertClean()
        val definition = describeDefinitions(evaluation).getValue("#order")
        val order = definition.shape

        assertTrue(order.isClosed)
        assertEquals(
            listOf("gift" to false, "message" to false, "wrapping" to false, "count" to true, "label" to false),
            order.fields.map { it.name to it.isRequired },
        )
        assertEquals(SchemaType.Scalar(PrimitiveType.INT), order.fields.single { it.name == "count" }.type)
        assertEquals(SchemaType.Reference("#tag"), order.fields.single { it.name == "label" }.type)
        val gift = assertIs<SchemaType.Union>(order.fields.single { it.name == "gift" }.type)
        assertEquals(listOf(SchemaType.Reference("#bool"), SchemaType.Scalar(PrimitiveType.STRING)), gift.arms)
        assertEquals(listOf("gift"), order.conditionals.map { it.whenPresent })
        assertEquals(listOf("message", "wrapping"), order.conditionals.single().requires.map { it.name })
        assertEquals(listOf("[a-z][a-z0-9]*", null), order.keyRules.map { it.pattern })
        assertEquals(listOf(SchemaType.Reference("#tag"), SchemaType.AnyValue), order.keyRules.map { it.type })
        assertEquals(mapOf("name" to "Order", "summary" to "What a guest asks for"), definition.annotations)
        assertEquals(emptyMap(), order.annotations, "a definition's own annotations are the definition's")
        assertEquals(
            emptyMap(),
            describeDefinitions(evaluation).getValue("#base").annotations,
            "a declared slot is vocabulary, not a label",
        )
    }

    @Test
    fun `a constraint reads back as data, a pattern, a range, a default or a literal, whether a definition or a field holds it`() {
        val evaluation = loadOne(
            """
            #reach:  ~length
            #wait:   90s
            #serves: 1..12
            #count:  0..
            #most:   ..10
            #size:   *"m" | "l"
            #settings: { tag: pattern`[a-z]{2}`, percent: #int & 0..100, theme: *"light" | "dark", course: "main" }
            """.trimIndent(),
            standardLibrary = true,
        ).assertClean()
        val definitions = describeDefinitions(evaluation)
        assertEquals(SchemaType.Measure("length"), definitions.getValue("#reach").type)
        assertEquals(SchemaType.Quantity(90L, "s"), definitions.getValue("#wait").type)
        assertEquals(SchemaType.Range(1L, 12L), definitions.getValue("#serves").type)
        assertEquals(SchemaType.Range(0L, null), definitions.getValue("#count").type)
        assertEquals(SchemaType.Range(null, 10L), definitions.getValue("#most").type)
        assertEquals(SchemaType.Union(listOf(SchemaType.Literal("m"), SchemaType.Literal("l")), 0), definitions.getValue("#size").type)
        val settings = definitions.getValue("#settings").shape.fields.associate { it.name to it.type }
        assertEquals(SchemaType.Pattern("[a-z]{2}"), settings["tag"])
        assertEquals(SchemaType.Literal("main"), settings["course"])
        assertEquals(SchemaType.All(listOf(SchemaType.Scalar(PrimitiveType.INT), SchemaType.Range(0L, 100L))), settings["percent"])
        assertEquals(0, assertIs<SchemaType.Union>(settings["theme"]).defaultIndex, "the editor can preselect the default")
    }

    @Test
    fun `a definition reads back its doc comments, the first fragment's that has any, and a formula describes as a formula`() {
        val evaluation = loadOne(
            "\$host: { n: #int }\n/// A portion of food.\n#portion: { grams: #int, live?: _ }\nx: \$host.n",
        ).assertClean()
        assertEquals(listOf("A portion of food."), describeDefinitions(evaluation).getValue("#portion").docs)
        assertEquals(SchemaType.Formula, describeType(evaluation.field("x")))
        val composed = loadOf("a" to "#d: { x?: 1 }", "b" to "/// Two.\n#d: { y?: 2 }", "c" to "/// Three.\n#d: { z?: 3 }").assertClean()
        assertEquals(listOf("Two."), describeDefinitions(composed).getValue("#d").docs, "the first fragment's that has any")
    }

    @Test
    fun `a sequence reads back in order as a struct does, a number range by its bounds, and a quantity range as unknown`() {
        val evaluation = loadOne(
            """
            #method: [
              /// The first step.
              mix: #int
              fry?: #int
              _: #string
            ]
            #matched: [ pattern`[a-z]+`: #int ]
            #recipe: { method: #method, steps: [ mix: #int, rest?: #int ], serves: 1..12, prep: 1min..2h }
            """.trimIndent(),
            standardLibrary = true,
        ).assertClean()
        val definitions = describeDefinitions(evaluation)
        val method = assertIs<SchemaType.Sequence>(definitions.getValue("#method").type).shape
        assertTrue(method.isClosed)
        assertEquals(listOf("mix" to true, "fry" to false), method.fields.map { it.name to it.isRequired })
        assertEquals(listOf("The first step."), method.fields.first().docs)
        assertEquals(listOf(null to SchemaType.Scalar(PrimitiveType.STRING)), method.keyRules.map { it.pattern to it.type })
        val matched = assertIs<SchemaType.Sequence>(definitions.getValue("#matched").type).shape
        assertEquals(listOf("[a-z]+" to SchemaType.Scalar(PrimitiveType.INT)), matched.keyRules.map { it.pattern to it.type })

        val recipe = definitions.getValue("#recipe").shape.fields.associate { it.name to it.type }
        assertEquals(SchemaType.Reference("#method"), recipe["method"])
        val steps = assertIs<SchemaType.Sequence>(recipe["steps"]).shape
        assertEquals(listOf("mix" to true, "rest" to false), steps.fields.map { it.name to it.isRequired })
        assertEquals(SchemaType.Range(1L, 12L), recipe["serves"])
        assertEquals(SchemaType.Unknown(UnknownNote.RANGE), recipe["prep"])
    }

    @Test
    fun `a literal in a shape describes as a literal type`() {
        // As it exports, exact at the host boundary, so the two compare equal.
        val shape = describeDefinitions(loadOne("#t: { kind: \"circle\", third: 1/3, count: 12, ratio: 0.5 }")).getValue("#t").shape
        assertEquals(
            listOf(SchemaType.Literal("circle"), SchemaType.Literal("1/3"), SchemaType.Literal(12L), SchemaType.Literal(0.5)),
            shape.fields.map { it.type },
        )
    }

    @Test
    fun `a quantity a shape fixes reflects as it exports, exact`() {
        val evaluation = loadOne("#u: { span: 1h + 30min, rest: 90s }", standardLibrary = true).assertClean()
        val shape = describeDefinitions(evaluation).getValue("#u").shape
        assertEquals(listOf(SchemaType.Quantity("3/2", "h"), SchemaType.Quantity(90L, "s")), shape.fields.map { it.type })
    }

    @Test
    fun `the axes come in declaration order, the library's first`() {
        val evaluation = loadOne("~mood: [\"calm\", \"loud\"]", standardLibrary = true).assertClean()
        val facets = describeAxes(evaluation).filterIsInstance<SchemaAxis.Facet>().map { it.name }
        assertEquals(listOf("size", "locale", "mood"), facets)
    }

    @Test
    fun `a load a budget stopped reflects no definition, contract, axis or annotation, and declares nothing`() {
        val evaluation = loadOne(
            "#recipe: { @name: \"Recipe\", serves: #int }\n\$site: { menu: #recipe }\n~m: { u: 1 }\nx: [each i in 1..100000: i * 2]",
            options = LoadOptions(budgets = Budgets(steps = 2000)),
        )
        assertIs<Bottom>(evaluation.root)
        assertEquals(emptyMap(), describeDefinitions(evaluation))
        assertEquals(emptyMap(), describeContracts(evaluation))
        assertEquals(emptyList(), describeAxes(evaluation))
        assertNull(annotationsOf(evaluation, "#recipe"))
        assertEquals(emptyList(), evaluation.declarations.axes)
        assertEquals(emptyMap(), evaluation.definitions)
    }

    @Test
    fun `a field written against a definition reflects as a reference to it only where it asks nothing more`() {
        val evaluation = loadOne("#a: { x: #int }\n#c: { y: #a & { x: 1..5 }, z: #a & {} }").assertClean()
        val fields = describeDefinitions(evaluation).getValue("#c").shape.fields.associate { it.name to it.type }
        val narrowed = assertIs<SchemaType.Struct>(fields["y"]).shape
        assertEquals(
            SchemaType.All(listOf(SchemaType.Scalar(PrimitiveType.INT), SchemaType.Range(1L, 5L))),
            narrowed.fields.single().type,
        )
        assertEquals(SchemaType.Reference("#a"), fields["z"])
    }

    @Test
    fun `a union holds by its path each definition it is written with whose arms it holds, the longest first`() {
        val definitions = describeDefinitions(
            loadOne(
                """
                #portion: #number & 0..1
                #key:     #string
                #stage:   (#key | #instant | { at: #int })
                #rest:    (~duration | #portion | #stage)
                #wider:   (#rest | #bool)
                #size:    *"m" | "l"
                #fit:     ("s" | #size | "xl")
                #spelt:   ("s" | "m" | "l")
                """.trimIndent(),
                standardLibrary = true,
            ).assertClean(),
        )
        fun union(path: String) = assertIs<SchemaType.Union>(definitions.getValue(path).type)
        assertEquals(
            listOf(SchemaType.Measure("duration"), SchemaType.Reference("#portion"), SchemaType.Reference("#stage")),
            union("#rest").arms,
        )
        assertEquals(SchemaType.Reference("#key"), union("#stage").arms[0])
        assertEquals(listOf(SchemaType.Reference("#rest"), SchemaType.Reference("#bool")), union("#wider").arms)
        assertEquals(
            listOf(SchemaType.Literal("s"), SchemaType.Reference("#size"), SchemaType.Literal("xl")) to 1,
            union("#fit").arms to union("#fit").defaultIndex,
            "a definition's default is the union's where it is the only one",
        )
        assertEquals(
            listOf(SchemaType.Literal("s"), SchemaType.Literal("m"), SchemaType.Literal("l")),
            union("#spelt").arms,
            "arms written anew are not a definition's",
        )
    }

    @Test
    fun `a union holds by its path a definition another fragment meets, as one it is written with`() {
        val definitions = describeDefinitions(
            loadOf(
                "schema" to
                    "#target: (#least | #best)\n#least: ~duration & 0s..\n#best: \"best\"\n#span: ~duration\n#within: (#span | #best)",
                "locale/en" to "#least: { @name: { full: \"At least\" } }",
                "more" to "#span: 0s..",
                standardLibrary = true,
            ).assertClean(),
        )
        fun arms(path: String) = assertIs<SchemaType.Union>(definitions.getValue(path).type).arms
        assertEquals(listOf(SchemaType.Reference("#least"), SchemaType.Reference("#best")), arms("#target"), "annotated in a locale")
        assertEquals(listOf(SchemaType.Reference("#span"), SchemaType.Reference("#best")), arms("#within"), "narrowed in another fragment")
    }

    @Test
    fun `a value that is a definition but for what annotations say reflects as that definition, what they say beside it`() {
        val definitions = describeDefinitions(
            loadOne(
                """
                #tag: { full?: #string, abbrev?: #string }
                #node: {
                  plain?:  #tag
                  told?:   #tag & { @prominence: "simple" }
                  name?:   #tag & { @prominence: "simple" } & {
                    /// Its short form.
                    abbrev?: { @prominence: "advanced" }
                  }
                  more?:   #tag & { full: #string }
                  either?: (#tag & { @prominence: "advanced", full?: { @prominence: "simple" } } | #int)
                }
                """.trimIndent(),
                standardLibrary = true,
            ).assertClean(),
        )
        val node = definitions.getValue("#node").shape.fields.associate { it.name to it.type }
        fun described(type: SchemaType?): Pair<SchemaType, SchemaShape> {
            val (reference, beside) = assertIs<SchemaType.All>(type).parts
            return reference to assertIs<SchemaType.Struct>(beside).shape
        }
        val tag = SchemaType.Reference("#tag")
        val simple = mapOf("prominence" to "simple")
        assertEquals(tag, node["plain"])
        assertEquals(tag to SchemaShape(emptyList(), emptyList(), false, emptyList(), simple), described(node["told"]))
        val abbrev = SchemaField("abbrev", SchemaType.AnyValue, false, listOf("Its short form."), mapOf("prominence" to "advanced"))
        assertEquals(tag to SchemaShape(listOf(abbrev), emptyList(), false, emptyList(), simple), described(node["name"]))
        assertIs<SchemaType.Struct>(node["more"], "a value that asks more than the definition is not it")
        assertEquals(
            mapOf("prominence" to "advanced"),
            described(assertIs<SchemaType.Union>(node["either"]).arms[0]).second.annotations,
            "an arm's braces that describe a field may describe the arm",
        )
    }

    @Test
    fun `a definition written inside a container reflects once, at the path it is written at, and a value that is one by that path`() {
        val evaluation = loadOne(
            """
            #o: { #i: 1..9, a?: #i }
            x: #o & { a: 5 }
            y: #o & { #i: 5..6, a: 5 }
            menu: {
              /// A course on the menu.
              #course: { @name: "Course", name: #string }
              #meal: { main: #course }
            }
            """.trimIndent(),
        ).assertClean()
        val definitions = describeDefinitions(evaluation)
        assertEquals(
            listOf(
                listOf("#o.#i", "#o", "i"),
                listOf("y.#i", "y", "i"),
                listOf("menu.#course", "menu", "course"),
                listOf("menu.#meal", "menu", "meal"),
            ),
            definitions.values.filter { it.scope.isNotEmpty() }.map { listOf(it.path, it.scope, it.name) },
        )
        assertEquals(SchemaType.Reference("#o.#i"), definitions.getValue("#o").shape.fields.single().type)
        assertEquals(SchemaType.Reference("menu.#course"), definitions.getValue("menu.#meal").shape.fields.single().type)
        val course = definitions.getValue("menu.#course")
        assertEquals(listOf("A course on the menu.") to mapOf("name" to "Course"), course.docs to course.annotations)
        assertEquals(mapOf("name" to "Course"), annotationsOf(evaluation, "menu.#course")?.toHost())
    }

    @Test
    fun `a contract several fragments compose reads back whole, each field as the parts give it`() {
        val evaluation = loadOf("a" to "\$site: { name: #string, port: #int }", "b" to "\$site: { port: 1..65535, admins?: [...#string] }")
        val site = assertIs<SchemaType.Struct>(describeContracts(evaluation.assertClean()).getValue("site")).shape
        assertEquals(listOf("name", "port", "admins"), site.fields.map { it.name })
        assertIs<SchemaType.Scalar>(site.fields[0].type)
        assertIs<SchemaType.All>(site.fields[1].type)
        assertIs<SchemaType.ListOf>(site.fields[2].type)
    }

    @Test
    fun `annotations cross as toHost exports them, an instant among them`() {
        val evaluation = loadOne(
            "#a: { @name: \"A\", @at: instant`2020-01-01T00:00:00Z`, @span: 1h + 30min, x: #int }",
            standardLibrary = true,
        ).assertClean()
        assertEquals(
            mapOf("name" to "A", "at" to 1577836800000L, "span" to mapOf("value" to "3/2", "unit" to "h")),
            describeDefinitions(evaluation).getValue("#a").annotations,
        )
    }

    @Test
    fun `a shape that holds itself through a meet reflects, naming itself where it recurs`() {
        val definitions = describeDefinitions(loadOne("#note: { text?: #string, reply?: #note & {} }\n#thread: { notes?: [#thread & {}] }"))
        assertEquals(SchemaType.Reference("#note"), definitions.getValue("#note").shape.fields[1].type)
        assertEquals(SchemaType.ListOf(listOf(SchemaType.Reference("#thread")), null), definitions.getValue("#thread").shape.fields[0].type)
    }

    @Test
    fun `a self-naming shape resolves to a reference, so the tree is always finite`() {
        val shape = describeDefinitions(loadOne("#shape: ({ radius: #string } | { inner: #shape, margin: #int })")).getValue("#shape").type
        val nested = assertIs<SchemaType.Struct>(assertIs<SchemaType.Union>(shape).arms[1]).shape
        assertEquals(SchemaType.Reference("#shape"), nested.fields.single { it.name == "inner" }.type)
    }

    @Test
    fun `a value a host holds reads back as the type it is, a definition of its evaluation by path`() {
        val evaluation = loadOne("#recipe: { serves: #int }\n#x: { p: #recipe, q: _ }").assertClean()
        val x = evaluation.definitions.getValue("x").value
        val held = assertIs<SchemaType.Struct>(describeType(x, evaluation)).shape
        assertEquals(listOf(SchemaType.Reference("#recipe"), SchemaType.AnyValue), held.fields.map { it.type })
        val inlined = assertIs<SchemaType.Struct>(describeType(x)).shape
        assertIs<SchemaType.Struct>(inlined.fields.first().type, "with no evaluation, a definition is described as its shape")
    }

    @Test
    fun `the device's contract is among the contracts, with every field a host answers`() {
        val device = describeContracts(loadOne("x: 1", standardLibrary = true)).getValue("device")
        assertEquals(
            listOf("now", "zone", "locale", "region"),
            assertIs<SchemaType.Struct>(device).shape.fields.map { it.name },
        )
    }

    @Test
    fun `a field computed from what its shape leaves open keeps what every fragment says of it, in either order`() {
        val computed = "#portion: { grams: #int, kcal: grams * 4 & { @label: \"Energy\" } }"
        val described = "#portion: { kcal: { @help: \"per portion\" } }"
        for ((first, second) in listOf(computed to described, described to computed)) {
            val portion = describeDefinitions(loadOf("a" to first, "b" to second).assertClean()).getValue("#portion")
            assertEquals(mapOf("label" to "Energy", "help" to "per portion"), portion.shape.fields.single { it.name == "kcal" }.annotations)
        }
    }

    @Test
    fun `an edit that replaces a struct takes what described it, and a scalar's description outlives an edit of its value`() {
        val evaluation = loadOf(
            "a" to "r: { title: { full: \"T\" } & { @name: \"Title\" }, serves: 2 & { @name: \"Serves\" } }",
            "b" to "r: { title = { full: \"U\" }, serves = 3 }",
        ).assertClean()
        val recipe = evaluation.field("r")
        assertNull(annotationsOf(recipe, "title"))
        assertEquals(mapOf("name" to "Serves"), annotationsOf(recipe, "serves")?.toHost())
    }
}
