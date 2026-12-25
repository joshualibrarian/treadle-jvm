package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.DocumentCorpus
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.MeetResult
import dev.everydaythings.treadle.REPLACE_WITH_EDIT
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.fromHost
import dev.everydaythings.treadle.loadMany
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.takeDefaults
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The meet, disjunctions and defaults as a host sees them (SPEC §3.2–3.4): a meet's role, a host's meet, a disjunction's arms. */
class MeetTest {
    @Test
    fun `a definition a claim names is a claim, as a meet with a claim is, and one a definition names is vocabulary`() {
        val evaluation = loadOne(
            "#dish: { course: \"main\", colour?: #string }\n#meal: { dish: #dish }\nnamed: #dish\ninstance: #dish & { colour: \"red\" }",
        )
            .assertClean()
        assertEquals(Role.CLAIM, evaluation.field("named").role)
        // A claim wins the meet's role (SPEC §3.2).
        assertEquals(Role.CLAIM, evaluation.field("instance").role)
        val meal = assertIs<StructValue>(evaluation.definitions.getValue("meal").value)
        assertEquals(Role.VOCABULARY, meal.fields.getValue("dish").value.role)
    }

    @Test
    fun `constraints meet to a constraint, types narrow by the tower, ranges intersect, a type and a range wait together`() {
        val evaluation = loadOne("a: #int & #rational\nb: 10..40 & 20..99\nc: #int & 0..99").assertClean()
        assertEquals("#int", evaluation.field("a").toString())
        assertEquals("20..40", evaluation.field("b").toString())
        assertEquals("#int & 0..99", assertIs<ConjunctionValue>(evaluation.field("c")).toString())
    }

    @Test
    fun `a choice of arms composes a shape an arm brings with every shape outside it, before or after it, a disjunction of them too`() {
        val shapes = "#A: { a: #int }\n#Z: { z: #int }\n#Y: { y: #int }\n"
        val arms = "({ z: 1 } | { w: 1 }) & ((#A & { a: 1 }) | { q: 1 })"
        for (chain in listOf("$arms & #A & #Z", "#Z & $arms & #A", "$arms & #A & (#Y | #Z)")) {
            val chosen = loadOne("${shapes}x: $chain").assertClean().toHost() as Map<*, *>
            assertEquals(mapOf("a" to 1L, "z" to 1L), chosen["x"], chain)
        }
    }

    @Test
    fun `a narrowed disjunction keeps its default mark until something reads it`() {
        val pick = assertIs<DisjunctionValue>(loadOne("pick: (*\"m\" | \"s\" | \"x\") & (\"m\" | \"s\")").assertClean().field("pick"))
        assertEquals(listOf("m" to true, "s" to false), pick.arms.map { it.value.toHost() to it.isDefault })
        assertEquals("m", takeDefaults(pick).toHost())
    }

    @Test
    fun `a host meets two values as the load does, and is told what is wrong in what the meet gives`() {
        val recipes = loadOne("#recipe: { name: #string, serves: 1..12 }").assertClean()
        val recipe = recipes.definitions.getValue("recipe").value
        val pancakes = recipes.meet(recipe, fromHost(mapOf("name" to "Pancakes", "serves" to 4)))
        assertEquals(emptyList(), pancakes.errors)
        assertEquals(mapOf("name" to "Pancakes", "serves" to 4L), pancakes.value.toHost())
        val banquet = recipes.meet(recipe, fromHost(mapOf("name" to "Banquet", "serves" to 13)))
        assertEquals(listOf("serves: 13 is outside 1..12"), banquet.errors.map { it.message })
        val misspelt = loadOne("#a: { name: #string }\nx: { name: \"n\", nmae: \"m\" }")
        val refused = misspelt.meet(misspelt.definitions.getValue("a").value, misspelt.field("x"))
        assertEquals(mapOf("name" to "n"), refused.value.toHost(), "a field the shape refuses is ⊥, and the claim stands")
        assertEquals(
            listOf("2:17: nmae: its shape has no such field — it admits only `name`"),
            refused.errors.map { "${it.span.line}:${it.span.column}: ${it.message}" },
        )
    }

    @Test
    fun `a host's meet says nothing a load said already`() {
        val conflict = loadOne("bad: { a: 1 } & { a: 2 }")
        assertEquals(listOf(ErrorCode.CONFLICT), conflict.codes())
        assertEquals(emptyList(), conflict.meet(conflict.root, fromHost(mapOf("more" to 1))).errors)
        // A field a closed shape refused and a claim that holds itself are re-derived by the meet's sweep, and said no more.
        val refused = loadOne("#s: { a: #int }\nx: #s & { a: 1, b: 2 }")
        assertEquals(listOf(ErrorCode.FIELD_NOT_ALLOWED), refused.codes())
        assertEquals(emptyList(), refused.meet(refused.root, fromHost(mapOf("more" to 1))).errors)
        assertEquals(emptyList(), refused.meet(refused.field("x"), fromHost(mapOf("a" to 1))).errors)
        val ring = loadOne("x: { q: x, r: 1 }")
        assertEquals(listOf(ErrorCode.REFERENCE_CYCLE), ring.codes())
        assertEquals(emptyList(), ring.meet(ring.root, fromHost(mapOf("more" to 1))).errors)
    }

    @Test
    fun `a host's meet of a loaded value with a shape it was written against is that value, and says nothing`() {
        val step = "#step: { note?: #string, time?: #int, pattern`[a-z]+`: (#step | #int) }"
        fun metAgain(source: String, written: Map<String, Any?>): Evaluation {
            val evaluation = loadOne(source)
            assertEquals(written, evaluation.field("pancakes").toHost(), source)
            assertWrittenAgainst(evaluation, "pancakes", "recipe")
            assertWrittenAgainst(evaluation, "pancakes", "step")
            return evaluation
        }
        // A field a later claim adds where a key rule's alternatives meet what an earlier claim gave.
        metAgain(
            "$step\n#recipe: #step & { serves?: #int }\n" +
                "pancakes: #recipe & { method: { mix: { time: 5 } } } & { method: { mix: { note: \"gently\" } } }",
            mapOf("method" to mapOf("mix" to mapOf("note" to "gently", "time" to 5L))),
        ).assertClean()
        // An edit of what the shape gives, beneath an alternative of a list or a struct.
        metAgain(
            listOf(
                "#note: { text?: #string }",
                "#step: { tip?: { says?: (#note | [...#note]) }, pattern`[a-z]+`: (#step | #int) }",
                "#recipe: #step & { method?: { mix: { tip: { says: { text: \"gently\" } } } } }",
                "pancakes: #recipe & { method: { mix: { tip = { says: { text: \"slowly\" } } } } }",
            ).joinToString("\n"),
            mapOf("method" to mapOf("mix" to mapOf("tip" to mapOf("says" to mapOf("text" to "slowly"))))),
        ).assertClean()
        // A field the shape gives that reads a name, where a later claim adds a field beside it.
        metAgain(
            "$step\ngently: \"gently\"\n#recipe: #step & { method: { mix: { note: gently } } }\npancakes: #recipe & { time: 5 }",
            mapOf("time" to 5L, "method" to mapOf("mix" to mapOf("note" to "gently"))),
        ).assertClean()
    }

    @Test
    fun `a host's meet with a definition of the same name is judged, where the value was written against another`() {
        val nested = loadOne("#S: { a: #int }\ninner: { #S: { a: #string }, x: #S & { a: \"hi\" } }").apply { assertClean() }
        val shadowed = nested.meet(nested.definitions.getValue("S").value, nested.field("inner.x"))
        assertEquals(listOf("a: \"hi\" is not an #int"), shadowed.errors.map { it.message })
        val other = loadOne("#S: { a: #string }\nx: #S & { a: \"hi\" }").apply { assertClean() }
        val host = loadOne("#S: { a: #int }")
        val acrossLoads = host.meet(host.definitions.getValue("S").value, other.field("x"))
        assertEquals(listOf("a: \"hi\" is not an #int"), acrossLoads.errors.map { it.message })
    }

    /** The claim at [path] met by the host with the definition [shape], each way round: itself, with nothing said and no demand left. */
    private fun assertWrittenAgainst(evaluation: Evaluation, path: String, shape: String) {
        val claim = evaluation.field(path)
        val definition = evaluation.definitions.getValue(shape).value
        for (met in listOf(evaluation.meet(definition, claim), evaluation.meet(claim, definition))) {
            assertSame(claim, met.value, "#$shape & $path")
            assertEquals(emptyList(), (met.errors + evaluation.unansweredDemands(met.value)).map { it.format() }, "#$shape & $path")
        }
    }

    @Test
    fun `an edit that replaces the data a shape gives is itself, met with that shape, and so is what a later fragment meets it with`() {
        val given = loadOf(
            "a" to "#pick: *1 | 2\n#four: 4\n#yes: true\npick: #pick & { a: 1 }\nfour: #four & { a: 1 }\nyes: #yes & { a: 1 }",
            "b" to "pick = _\nfour = _\nyes = { b: 1 }",
            "c" to "yes: { c: 2 }",
        )
        for (name in listOf("pick", "four", "yes")) assertWrittenAgainst(given, name, name)
        assertEquals(mapOf("b" to 1L, "c" to 2L), given.field("yes").toHost())
    }

    @Test
    fun `a claim that holds itself, met with its shape, is itself`() {
        val ring = loadOne("#r: { q: _ }\nx: #r & { q: x }")
        assertEquals(listOf(ErrorCode.REFERENCE_CYCLE), ring.codes())
        assertWrittenAgainst(ring, "x", "r")
    }

    @Test
    fun `a field a conditional requirement gives stays, met with the shape again`() {
        val order = loadOf(
            "main" to "#order: { gift?: #bool, wrapping?: { paper?: #string, lining?: #string },\n" +
                "?gift: { wrapping: { lining: paper } } }\nada: #order & { gift: true, wrapping: { paper: \"gold\" } }",
            standardLibrary = true,
        ).assertClean()
        assertEquals(mapOf("gift" to true, "wrapping" to mapOf("paper" to "gold", "lining" to "gold")), order.field("ada").toHost())
        assertWrittenAgainst(order, "ada", "order")
    }

    @Test
    fun `an arm the load dropped stays dropped, met with the shape again`() {
        val badge = loadOne(
            "#circle: { radius: #int, label?: #string }\n#tag: { label?: #string, colour?: #string }\n#badge: { face?: #circle | #tag }\n" +
                "y: #badge & { face: { label: \"b\" } }",
        ).assertClean()
        assertWrittenAgainst(badge, "y", "badge")
    }

    @Test
    fun `a claim stays itself, met with a disjunction it chose an arm of`() {
        val chosen = loadOne(
            "#a: { a: #int }\n#b: { b: #int }\n#ab: { a: #int, b: #int }\n#x: #a | #b\n#y: #a | #ab\nleft: (#x & #y) & { a: 1, b: 2 }",
        ).assertClean()
        assertWrittenAgainst(chosen, "left", "x")
        assertWrittenAgainst(chosen, "left", "y")
    }

    @Test
    fun `claims no arm admits stay refused, met with a shape the claims were written against`() {
        val split = loadOf(
            "a" to "#tin: { heat: #int, lid: null }\n#tray: { heat: 1..5 }\n#oven: { heat: 2 }\nsplit: #tin | #tray",
            "b" to "split: #oven & { heat: 2, colour: 1 }",
        )
        assertEquals(listOf(ErrorCode.NO_DISJUNCT), split.codes())
        assertWrittenAgainst(split, "split", "oven")
    }

    @Test
    fun `an edit's replacement stays as the edit leaves it, met with the shape again`() {
        val room = loadOf(
            "a" to "#room: { width: #int, plan: { area: width * 2 } }\nden: #room & { width: 3 }",
            "b" to "den = { width: 3, plan: {} }",
        )
        assertEquals(
            listOf("missing-required: b:1:19: den.plan.area: has no value — its shape requires a value"),
            room.verify().map { it.format() },
        )
        assertWrittenAgainst(room, "den", "room")
        val mug = loadOf(
            "a" to "#mug: { colour: \"white\", holds: #int & 100..500 }\nmine: #mug & { holds: 300 }",
            "b" to "mine = { colour: \"blue\", holds: 400 }",
        ).assertClean()
        assertWrittenAgainst(mug, "mine", "mug")
        val first = loadOf("a" to "#order: { label: #string }\nfirst: #order & { label: \"a\" }", "b" to "first = { label: 2 }")
        assertEquals(listOf("first.label: 2 is not a #string"), first.messages())
        assertWrittenAgainst(first, "first", "order")
        val computed = loadOf("a" to "#d: { a: k * 10, k: 2 }\nx: #d & {}", "b" to "x: { a = 7 }")
        assertWrittenAgainst(computed, "x", "d")
        val shelf = loadOf("a" to "#item: { weight: 12 }\n#shelf: { _: #item }\nb: #shelf & { k: {} }", "b" to "b: { k = { weight: 13 } }")
        assertWrittenAgainst(shelf, "b", "shelf")
        // An edit's replacement meets the shapes what it replaces was written against, whatever it is (SPEC §9, §12.6).
        val replaced = loadOf(
            "a" to "#S: { a: #int }\ntop: #S & { a: 1 }\nfour: #S & { a: 2 }\nwhole: #S & { a: 3 }\nfield: { a: 1 } & #S",
            "b" to "top = _\nfour = 4\nwhole = { a: 5 }\nfield: { a = 9 }",
        )
        for (path in listOf("top", "four", "whole", "field")) assertWrittenAgainst(replaced, path, "S")
    }

    @Test
    fun `a host's questions of a loaded value leave it as the load gave it`() {
        val order = loadOne("#R: { b?: { b: *\"m\" | \"s\", c: *1 | 2 } | { a: #int }, ?b: { b: \"t\" } }\nx: #R & { b= {} }")
        val x = order.field("x")
        val before = x.toHost()
        assertEquals(mapOf("b" to mapOf("b" to "m", "c" to 1L)), before)
        assertEquals(emptyList(), order.unansweredDemands(x))
        val met = order.meet(order.definitions.getValue("R").value, x)
        assertEquals(emptyList(), (met.errors + order.unansweredDemands(met.value)).map { it.format() })
        assertEquals(before, x.toHost())
    }

    @Test
    fun `a read of a field the claim leaves missing says nothing, met with the shape again`() {
        val supper = loadOne("#recipe: { label: serves, serves: #int }\nsupper: #recipe & {}")
        assertEquals(listOf("supper.serves: has no value — its shape requires #int"), supper.messages())
        assertWrittenAgainst(supper, "supper", "recipe")
        val guarded = loadOne("#S: { b: { ?k: { k: _ } }, k: null | {} }\ny: #S & { b: y.k }")
        assertWrittenAgainst(guarded, "y", "S")
    }

    @Test
    fun `a claim's data its shape refused is not offered to the shape again`() {
        val step = "#step: { note?: #string, time?: #int, pattern`[a-z]+`: (#step | #int) }"
        val refused = loadOne("$step\n#recipe: #step & { serves?: #int }\npancakes: #recipe & { garnish: { stir: \"x\" } }")
        assertEquals(listOf("pancakes.garnish: no arm of #step | #int admits { stir } — #step refuses `stir`"), refused.messages())
        assertWrittenAgainst(refused, "pancakes", "recipe")
        assertWrittenAgainst(refused, "pancakes", "step")
        val fields = loadOne("#s: { a: #int }\nx: #s & { a: 1, b: 2 }")
        assertEquals(listOf(ErrorCode.FIELD_NOT_ALLOWED), fields.codes())
        assertWrittenAgainst(fields, "x", "s")
    }

    @Test
    fun `shapes that hold each other through a disjunction meet a claim of theirs at once`() {
        val mutual = loadOne("#A: { a?: (#A | #B) & #A & #B }\n#B: { a?: (#A | #B) & #A & #B }\nx: #A & { a: {} }").assertClean()
        assertWrittenAgainst(mutual, "x", "A")
        assertWrittenAgainst(mutual, "x.a", "A")
        assertWrittenAgainst(mutual, "x.a", "B")
    }

    @Test
    fun `a disjunction the load decided is decided again, met with the shape`() {
        val order = loadOf(
            "main" to "#order: { gift?: #bool, message?: #string, ?gift: { message: #string } } | { gift?: #bool, message?: #string }\n" +
                "mine: #order & { gift: true }",
            standardLibrary = true,
        ).assertClean()
        val shape = order.definitions.getValue("order").value
        for (met in listOf(order.meet(shape, order.field("mine")), order.meet(order.field("mine"), shape))) {
            assertEquals(emptyList(), met.errors + order.unansweredDemands(met.value))
            assertEquals(mapOf("gift" to true), met.value.toHost())
        }
        val logo = loadOf("a" to "logo: #shape & {}", "b" to "#shape: { radius: #int } | { side: #int }\nlogo: { radius: 2 }").assertClean()
        val logoShape = logo.definitions.getValue("shape").value
        for (met in listOf(logo.meet(logoShape, logo.field("logo")), logo.meet(logo.field("logo"), logoShape))) {
            assertEquals(emptyList(), met.errors + logo.unansweredDemands(met.value))
            assertEquals(mapOf("radius" to 2L), met.value.toHost())
        }
    }

    @Test
    fun `a sequence entry the load said is ⊥ is no key to order, met with the shape again`() {
        val fried = loadOne("#fried: [mix: #int, fry: #int]\nt: #fried & [mix: 1, fry: nope]")
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), fried.codes())
        assertWrittenAgainst(fried, "t", "fried")
        val planned = loadOne(
            "#plan: { steps?: [ fry?: #int, _: #int ] }\n#fried: { steps?: [ fry: 2.0, _: #int ] }\n" +
                "t: { steps: [ mix: 1 ] } & #plan & #fried",
        )
        assertWrittenAgainst(planned, "t", "fried")
    }

    @Test
    fun `a function or a formula a shape declares meets the claim's copy as itself`() {
        val declared =
            loadOne(
                "#d: { k: #int, f(x): x + k }\np: #d & { k: 2 }\n\$site: { n: #int }\n#e: { n: #int, m: n + \$site.n }\ny: #e & { n: 1 }",
            )
                .assertClean()
        assertWrittenAgainst(declared, "p", "d")
        assertWrittenAgainst(declared, "y", "e")
    }

    @Test
    fun `a field a shape computes is the claim's as the load computed it, and is computed for the host's data`() {
        val computed = loadOne(
            "#batch: { pan: { eggs: size * 2, size: *1 | 2 } }\npancakes: #batch & { pan: { size: 2 } }\n" +
                "#rect: { width: #int, height: #int, area: width * height }\n#square: { side: #int, area: side * side }\n" +
                "door: (#rect | #square) & { width: 3, height: 2 }",
        ).assertClean()
        assertWrittenAgainst(computed, "pancakes", "batch")
        assertWrittenAgainst(computed, "door", "rect")
        val doubled = loadMany("#d: { k: #int, v: k * 2 }", "x: #d & { k: 5 }").assertClean()
        assertWrittenAgainst(doubled, "x", "d")
        assertEquals(mapOf("k" to 5L, "v" to 10L), doubled.field("x").toHost())
        val built = computed.meet(computed.definitions.getValue("rect").value, fromHost(mapOf("width" to 3, "height" to 2)))
        assertEquals(emptyList(), built.errors + computed.unansweredDemands(built.value))
        assertEquals(mapOf("width" to 3L, "height" to 2L, "area" to 6L), built.value.toHost())
        val label = loadOne("#r: { serves: #int, label: serves }\nx: #r & {}")
        val labelled = label.meet(label.field("x"), fromHost(mapOf("serves" to 2)))
        assertEquals(emptyList(), labelled.errors + label.unansweredDemands(labelled.value))
        assertEquals(mapOf("serves" to 2L, "label" to 2L), labelled.value.toHost())
    }

    @Test
    fun `a requirement's fault the load said is not said again`() {
        val source = "#order: { gift?: #bool, label?: #string, ?gift: { label: nope } }\nx: #order & { gift: true }"
        val order = loadOf("main" to source, standardLibrary = true)
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), order.codes())
        assertWrittenAgainst(order, "x", "order")
    }

    @Test
    fun `a host's meet merges two loaded values as fragments merge, and says their conflict at the later's value, offering no edit`() {
        val batters = loadMany("a: { batter: { tag: true, start: \"cue\" } }\nb: { batter: { title: { en: \"Batter\", es: \"Masa\" } } }")
            .assertClean()
        val merged = batters.meet(batters.field("a"), batters.field("b"))
        assertEquals(emptyList(), merged.errors)
        assertEquals(
            mapOf("batter" to mapOf("tag" to true, "start" to "cue", "title" to mapOf("en" to "Batter", "es" to "Masa"))),
            merged.value.toHost(),
        )
        val claims = loadOne("#S: { a: #int, b?: #string }\nx: #S & { b: \"s\" }\ny: { b: \"t\" }")
        val met = claims.meet(claims.field("x"), claims.field("y"))
        assertEquals(listOf("conflict: t:3:9: b: \"t\" and \"s\" are different values"), met.errors.map { it.format() })
        // The meet's container is the later claim's, and the demand it leaves is said there, as the load said `x.a` at `x`.
        assertEquals(
            listOf("missing-required: t:3:1: a: has no value — its shape requires #int"),
            claims.unansweredDemands(met.value).map { it.format() },
        )
        val swapped = claims.meet(claims.field("y"), claims.field("x"))
        assertEquals(listOf("conflict: t:2:14: b: \"s\" and \"t\" are different values"), swapped.errors.map { it.format() })
    }

    @Test
    fun `a demand the load said is not said again, and those a host's meet leaves are said where the claim wrote its container`() {
        val steps = loadOf(
            "shape" to "#step: { minutes: #int, note?: #string }\n#timed: { minutes: #int, extra: #int }",
            "written" to "stir: #step & {}\nvocab: { c: { note: \"x\" } }",
        )
        assertEquals(
            listOf("missing-required: written:1:1: stir.minutes: has no value — its shape requires #int"),
            steps.verify().map { it.format() },
        )
        assertEquals(emptyList(), steps.unansweredDemands(steps.field("stir")))
        assertWrittenAgainst(steps, "stir", "step")
        val timed = steps.meet(steps.definitions.getValue("timed").value, steps.field("stir"))
        assertEquals(
            listOf(
                "missing-required: written:1:1: minutes: has no value — its shape requires #int",
                "missing-required: written:1:1: extra: has no value — its shape requires #int",
            ),
            (timed.errors + steps.unansweredDemands(timed.value)).map { it.format() },
        )
        val met = steps.meet(steps.definitions.getValue("step").value, steps.field("vocab.c"))
        assertEquals(emptyList(), met.errors)
        assertEquals(
            listOf("missing-required: written:2:10: minutes: has no value — its shape requires #int"),
            steps.unansweredDemands(met.value).map { it.format() },
        )
    }

    @Test
    fun `shapes that describe each other through disjunctions compose once, in the load and in a host's meet`() {
        val shapes = loadOne(
            "#A: { a?: (#A | #B | #C) & #B }\n#B: { a?: (#A | #B | #C) & #C }\n#C: { a?: (#A | #B | #C) & #A }\ny: { a: {} }",
        ).assertClean()
        assertEquals(emptyList(), shapes.meet(shapes.definitions.getValue("A").value, shapes.field("y")).errors)
    }

    @Test
    fun `a host's meet spends the load's budgets on counters of its own, the load's untouched, and one a budget stops is ⊥, said once`() {
        val source = "#recipe: { name: #string, serves: 1..12 }\nr: #recipe & { name: \"a\", serves: 2 }"
        val taken = loadOne(source).assertClean().budget.stepsTaken
        val tight = loadOne(source, options = LoadOptions().withBudgets(Budgets.DEFAULT.withSteps(taken + 1))).assertClean()
        val recipe = tight.definitions.getValue("recipe").value
        repeat(3) {
            val met = tight.meet(recipe, fromHost(mapOf("name" to "b", "serves" to 3)))
            assertEquals(emptyList(), met.errors)
            assertEquals(mapOf("name" to "b", "serves" to 3L), met.value.toHost())
            assertSame(tight.field("r"), tight.meet(recipe, tight.field("r")).value)
        }
        val notes = (0 until 300).associate { "n$it" to it }
        val stopped = tight.meet(recipe, fromHost(mapOf("name" to "Toast", "serves" to 1, "notes" to notes)))
        assertIs<Bottom>(stopped.value)
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), stopped.errors.map { it.code })
        assertEquals(taken, tight.budget.stepsTaken)
        assertEquals(null, tight.budget.exhaustion)
    }

    @Test
    fun `a conflict a host's datum introduces is said at no place, offering no edit, and a ⊥ datum is said once, led by its path`() {
        val shaped = loadOne("#s: { a: #int }\nx: #s & { a: 1 }\n#recipe: { name: #string, serves: 1..12 }").assertClean()
        assertEquals(
            listOf("conflict: a: \"s\" and 1 are different values"),
            shaped.meet(shaped.field("x"), fromHost(mapOf("a" to "s"))).errors.map { it.format() },
        )
        assertEquals(
            listOf("conflict: a: 1 and \"s\" are different values"),
            shaped.meet(fromHost(mapOf("a" to "s")), shaped.field("x")).errors.map { it.format() },
        )
        assertEquals(
            listOf("type-mismatch: a: \"s\" is not an #int"),
            shaped.meet(shaped.definitions.getValue("s").value, fromHost(mapOf("a" to "s"))).errors.map { it.format() },
        )
        val toast = shaped.meet(shaped.definitions.getValue("recipe").value, fromHost(mapOf("name" to "Toast", "serves" to Double.NaN)))
        assertEquals(
            listOf("type-mismatch: serves: the host's answer NaN is not finite, and treadle has no infinity or NaN"),
            toast.errors.map { it.format() },
        )
        // Read by the shape again, and asked again by a later meet: said once in each, at no place; the shape's own fault the load's verification said.
        val reading = loadOne("#s: { a: #number, b: a }").also { it.verify() }
        val nan = fromHost(mapOf("a" to Double.NaN))
        repeat(2) {
            assertEquals(
                listOf("type-mismatch: a: the host's answer NaN is not finite, and treadle has no infinity or NaN"),
                reading.meet(reading.definitions.getValue("s").value, nan).errors.map { it.format() },
            )
        }
    }

    @Test
    fun `a host's meets of a schema document, as a host that checks one makes them, say what each meet introduces where it is written`() {
        val document = loadOf(
            "shape" to "#recipe: { name: #string, serves: #int & 1..12, meta?: { source?: #string }, steps?: [...{ minutes: #int }], " +
                "total?: serves * 2 }\n#step: { minutes: #int, note?: #string }",
            "doc" to "name: \"Pancakes\"\nserves: 20\nmeta: { sorce: \"book\" }\nsteps: [{ minutes: \"five\" }]\ntotal: 41",
            "written" to "mix: #step & { minutes: 3 }\nfry: #step & { minutes: 4, nate: \"hot\" }\nstir: #step & {}\n" +
                "vocab: { a: { minutes: \"x\" }, b: { minutes: 2, nate: 1 } }\nplan: [boil: #step & { minutes: 5, nate: 2 }]",
        )
        assertEquals(listOf(ErrorCode.FIELD_NOT_ALLOWED, ErrorCode.MISSING_REQUIRED, ErrorCode.FIELD_NOT_ALLOWED), document.codes())
        fun said(met: MeetResult) = (met.errors + document.unansweredDemands(met.value)).map { it.format() }
        val recipe = assertIs<StructValue>(document.definitions.getValue("recipe").value)
        val step = document.definitions.getValue("step").value
        // Each field the root's shape declares, met with the root's field: a schema document checked field by field.
        assertEquals(
            listOf(
                emptyList(),
                listOf("out-of-range: doc:2:9: 20 is outside 1..12"),
                listOf("field-not-allowed: doc:3:9: sorce: its shape has no such field — it admits only `source`"),
                listOf("type-mismatch: doc:4:20: [0].minutes: \"five\" is not an #int"),
                emptyList(),
            ),
            recipe.fields.map { (name, declared) -> said(document.meet(declared.value, document.field(name))) },
        )
        // A root child already written against the shape, bare or under a keyed sequence: the load said what is wrong in it.
        for (path in listOf("mix", "fry", "stir", "plan.boil")) {
            assertEquals(emptyList(), said(document.meet(step, document.field(path))), path)
        }
        // Vocabulary entries written against nothing: what the meet finds is new, and said at the entry.
        assertEquals(
            listOf("type-mismatch: written:4:24: minutes: \"x\" is not an #int"),
            said(document.meet(step, document.field("vocab.a"))),
        )
        assertEquals(
            listOf("field-not-allowed: written:4:48: nate: its shape has no such field — it admits only `minutes`, `note`"),
            said(document.meet(step, document.field("vocab.b"))),
        )
    }

    @Test
    fun `each named claim of the conformance suite, met with each definition it was written against, is itself, in either order`() {
        for (case in DocumentCorpus.cases()) {
            val evaluation = DocumentCorpus.loadWithConstants(case.fragments, case.constants, case.options)
            for ((path, claim) in namedClaims(evaluation.root)) {
                for (definition in (claim as? StructValue)?.provenance.orEmpty()) {
                    val shape = definition.value
                    val demands = evaluation.unansweredDemands(claim)
                    for (met in listOf(evaluation.meet(shape, claim), evaluation.meet(claim, shape))) {
                        val at = "${case.name}: #${definition.name} & $path"
                        assertSame(claim, met.value, at)
                        assertEquals(emptyList(), met.errors, at)
                        assertEquals(demands, evaluation.unansweredDemands(met.value), at)
                    }
                }
            }
        }
    }

    /** Each claim a field of [root] holds, at any depth, by its path, each once. */
    private fun namedClaims(root: Value): List<Pair<String, Value>> {
        val found = arrayListOf<Pair<String, Value>>()
        val seen = Collections.newSetFromMap(IdentityHashMap<Value, Boolean>())
        fun visit(value: Value, path: String) {
            if (value !is KeyedValue || value.role != Role.CLAIM || !seen.add(value)) return
            for ((key, field) in value.fields) {
                val held = field.value
                val at = if (path.isEmpty()) key else "$path.$key"
                found += at to held
                visit(held, at)
            }
        }
        visit(root, "")
        return found
    }

    @Test
    fun `the edit hint is offered against a literal of the field's own chain, never a value handed over`() {
        fun hinted(vararg sources: String) = loadMany(*sources).verify().single().message.endsWith(REPLACE_WITH_EDIT)
        assertTrue(hinted("x: 1", "x: 2"))
        assertTrue(hinted("x: { a: 1 }", "x: { a: 2 }"))
        assertFalse(hinted("e: 1\nx: e", "x: 2"))
        assertFalse(hinted("e: { a: 1 }\nx: e", "x: { a: 2 }"))
        assertFalse(hinted("f(n): n\nx: f(1)", "x: 2"))
        assertFalse(hinted("x: true ? 1 : 0", "x: 2"))
    }

    @Test
    fun `a host's meet of values the host built says a conflict at no place, and gives no edit hint`() {
        val met = loadOne("").meet(fromHost(mapOf("a" to 1)), fromHost(mapOf("a" to 2)))
        assertEquals(listOf("conflict: a: 2 and 1 are different values"), met.errors.map { it.format() })
    }

    @Test
    fun `a host's meet of two structs keeps the meet's order either way round, and a value met with itself is itself`() {
        val first = loadOne("x: { p: 1 }").assertClean()
        val second = loadOne("x: { q: 2 }").assertClean().root
        assertEquals(mapOf("x" to mapOf("p" to 1L, "q" to 2L)), first.meet(first.root, second).value.toHost())
        assertEquals(mapOf("x" to mapOf("q" to 2L, "p" to 1L)), first.meet(second, first.root).value.toHost())
        val same = first.meet(first.root, first.root)
        assertEquals(mapOf("x" to mapOf("p" to 1L)), same.value.toHost())
        assertEquals(emptyList(), same.errors)
    }

    @Test
    fun `a host's meet narrows a sequence in the larger one's order, and refuses one that orders it differently`() {
        fun meet(first: String, second: String): MeetResult {
            val evaluation = loadOne(first).assertClean()
            return evaluation.meet(evaluation.root, loadOne(second).assertClean().root)
        }
        fun stepKeys(met: MeetResult) = assertIs<SequenceValue>(assertIs<StructValue>(met.value).fields.getValue("steps").value).fields.keys
        val narrowed = meet("steps: [mix: 5, rest: #int]", "steps: [rest: 20]")
        assertEquals(emptyList(), narrowed.errors)
        assertEquals(listOf("mix", "rest"), stepKeys(narrowed).toList())
        assertEquals(mapOf("steps" to mapOf("mix" to 5L, "rest" to 20L)), narrowed.value.toHost())
        val subset = meet("steps: [mix: 5, rest: 10, fry: 15]", "steps: [mix: #int, fry: #int]")
        assertEquals(emptyList(), subset.errors)
        assertEquals(listOf("mix", "rest", "fry"), stepKeys(subset).toList())
        // The meet narrows and never replaces: two values are a conflict, at its path.
        assertEquals(
            listOf("steps.rest: 10 and 20 are different values"),
            meet("steps: [rest: 20]", "steps: [rest: 10]").errors.map { it.message },
        )
        // Shared keys in another order are refused, and two sides that each add a key have no one order (SPEC §3.7).
        fun differently(before: String, after: String) =
            "steps: `$before` comes before `$after` here, and after it in the other sequence — order them alike"
        assertEquals(
            listOf(differently("rest", "mix")),
            meet("steps: [mix: 5, rest: 10]", "steps: [rest: 10, mix: 5]").errors.map { it.message },
        )
        assertEquals(
            listOf(differently("mix", "rest")),
            meet("steps: [rest: 10, mix: 5]", "steps: [mix: 5, rest: 10]").errors.map { it.message },
        )
        assertEquals(
            listOf(differently("fry", "mix")),
            meet("steps: [mix: 5, rest: 10, fry: 15]", "steps: [fry: #int, mix: #int]").errors.map { it.message },
        )
        assertEquals(
            listOf("steps: this sequence adds `serve` and the other adds `fry`, and nothing orders the two — write them in one sequence"),
            meet("steps: [fry: 15]", "steps: [serve: 1]").errors.map { it.message },
        )
    }

    @Test
    fun `an undecided disjunction is a value, its arms in order, the default marked`() {
        val theme = assertIs<DisjunctionValue>(loadOne("theme: *\"light\" | \"dark\" | \"contrast\"").assertClean().field("theme"))
        assertEquals(listOf("light" to true, "dark" to false, "contrast" to false), theme.arms.map { it.value.toHost() to it.isDefault })
    }

    @Test
    fun `equal arms are one arm, a definition a claim's arm names among them, and arms apart in a mark or a rule are two`() {
        // A disjunction of one arm is that arm's value (SPEC §3.4), seen here since a shape is never exported.
        fun shape(source: String) = loadOne(source).assertClean().definitions.getValue("t").value
        assertIs<TypeValue>(shape("#t: #int | #int"))
        assertIs<RangeValue>(shape("#t: 0..5 | 0..5"))
        assertIs<DisjunctionValue>(shape("#t: { x?: #int } | { x: #int }"))
        assertIs<DisjunctionValue>(shape("#t: { a: #int } | { a: #int, _: _ }"))
        assertIs<StructValue>(loadOne("#s: { a: 1 }\nx: { a: 1 } | #s").assertClean().field("x"))
    }

    @Test
    fun `a disjunction of shapes a claim names is the claim's, held to its demands and decided by its default`() {
        val named = loadOne("#i: { k: #int, j: \"x\" } | { k: #int, j: \"y\" }\nb: #i\n#e: *{} | { a: 1 }\nz: #e")
        assertEquals(listOf(ErrorCode.NO_DISJUNCT), named.codes())
        assertEquals(mapOf("z" to emptyMap<String, Any?>()), named.toHost())
    }
}
