package dev.everydaythings.treadle

import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.StructValue
import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Whatever a stranger writes, a load answers promptly with errors, never a throw or a hang (SPEC §11). */
@Timeout(10)
class HostileInputTest {
    @Test
    fun `a range longer than the budget is refused before its first round`() {
        // Built whole, this range would hold every one of its integers at once.
        val evaluation = loadOne("x: { for i in 0..50000000 { } }")
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.codes())
        assertTrue("50,000,001 integers" in evaluation.verify().single().message)
    }

    @Test
    fun `patterns nested past the depth budget are refused, not overflowed`() {
        val deep = "(".repeat(20_000) + "a" + ")".repeat(20_000)
        val evaluation = loadOne("p: pattern`$deep`")
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), evaluation.codes())
        assertTrue("nests groups deeper than 400 levels" in evaluation.verify().single().message)
    }

    @Test
    fun `every brace nests the source, a conditional requirement's and a template's as a field's`() {
        for (level in listOf("?a: { ", "if true { ")) {
            assertEquals(listOf("this text nests deeper than 400 levels"), messagesOf("x: { " + level.repeat(20_000)), level)
        }
    }

    @Test
    fun `brackets nested deep parse in linear time, the lookahead does not rescan each level`() {
        val document = parse(Fragment("t", "a: " + "[".repeat(20_000) + "]".repeat(20_000)))
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), document.errors.map { it.code })
    }

    @Test
    fun `exporting half a million structs nested a thousand deep comes back promptly`() {
        // Each line wraps the line before in one more struct.
        val lines = (1..1_000).joinToString("\n") { "x$it: { for v in [x${it - 1}] { a: v } }" }
        assertEquals(1_001, loadedClean("x0: 1\n$lines").toHost()?.size)
    }

    @Test
    fun `conditional requirements that overlap are applied in time proportional to their count`() {
        val count = 24
        val fields = (0..count).map { "a$it?: #int" }
        val rules = (0 until count).map { index -> "?a$index: { b: #int, ${(index + 1..count).joinToString(", ") { "a$it: #int" }} }" }
        val values = (0..count).joinToString(", ") { "a$it: $it" }
        loadedClean("#s: {\n  b?: #int\n  ${(fields + rules).joinToString("\n  ")}\n}\nx: #s & { b: 1, $values }\ny: x.b")
    }

    @Test
    fun `a chain of disjunctions whose arms all differ is the steps budget's to stop, written in one expression or across fragments`() {
        fun arms(index: Int) = "({ a$index: 1 } | { b$index: 1 })"
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOne("x: " + (0 until 16).joinToString(" & ", transform = ::arms)).codes())
        val fragments = (0 until 26).map { "f$it" to "x: ${arms(it)}" }
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOf(*fragments.toTypedArray()).codes())
    }

    @Test
    fun `thousands of conditional requirements a claim arms are applied in time proportional to their count`() {
        val shape = (0 until 2_000).joinToString(", ") { "f$it?: #int, g$it?: #int, ?f$it: { g$it: #int }" }
        val claim = (0 until 2_000).joinToString(", ") { "f$it: $it, g$it: $it" }
        loadedClean("#d: { $shape }\nx: #d & { $claim }")
    }

    @Test
    fun `sixteen thousand cycles at the root are each said once, promptly`() {
        val evaluation = loadOne((0 until 16_000).joinToString("\n") { "a$it: b$it\nb$it: a$it" })
        assertEquals(List(16_000) { ErrorCode.REFERENCE_CYCLE }, evaluation.codes())
    }

    @Test
    fun `a required shape whose thirty thousand fields wait on each other is said missing once, promptly`() {
        val fields = (1 until 32_000).joinToString(", ") { "k$it: k${it - 1} + 1" }
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED), loadOne("#inner: { $fields, k0: #int }\n#d: { b: #inner }\ny: #d & {}").codes())
    }

    @Test
    fun `sixty thousand claims that contain themselves are each said once, promptly`() {
        val evaluation = loadOne((0 until 64_000).joinToString("\n") { "x$it: { a: x$it }" })
        assertEquals(List(64_000) { ErrorCode.REFERENCE_CYCLE }, evaluation.codes())
    }

    @Test
    fun `functions nested thousands deep are walked without the stack, and a long cycle is told in a few names`() {
        val count = 5_000
        val nested = (1..count).joinToString(", ") { "a$it(y): ${if (it == count) "f" else "a${it + 1}"}(y)" }
        val evaluation = loadOf("t" to "f(x): { $nested, r: a1(x) }.r\nv: f(1)", standardLibrary = true)
        assertEquals(listOf("`f` calls itself through `a1` → `a2` → `a3` → `a4` → `a5` → … → `a5000`"), evaluation.messages())
        val ring = (1..10_000).joinToString("\n") { "r$it(y): r${it % 10_000 + 1}(y)" }
        val said = loadOf("t" to ring, standardLibrary = true).messages()
        assertTrue(said.all { it.length < 200 }, said.joinToString("\n"))
    }

    @Test
    fun `a default arm read many times is searched for a ⊥ once, whatever reads it first`() {
        val big = "big: *{ ${(0 until 20_000).joinToString(", ") { "f$it: $it" }} } | { g: 1 }"
        val reads = "xs: math.sum([each i in 1..20000: big.f1])"
        val all = "all: math.sum([each k, v in big: v])"
        for (source in listOf("$big\n$reads", "$reads\n$big", "$all\n$reads\n$big")) loadedClean(source)
    }

    @Test
    fun `thousands of struct arms with the same keys are told apart in steps proportional to their count`() {
        // A claim left with several arms is decided by its default (SPEC §3.4).
        fun marked(arm: Int) = if (arm == 0) "*" else ""
        val arms = (0 until 5_000).joinToString(" | ") { "${marked(it)}{ a: ${it % 10}, b: $it }" }
        val lists = (0 until 5_000).joinToString(" | ") { "${marked(it)}[$it]" }
        for (source in listOf("x: $arms", "#x: $arms", "x: ($arms) & { c: 1 }", "x: $lists")) {
            val evaluation = loadOne(source).assertClean()
            assertTrue(evaluation.budget.stepsTaken < 200_000, "$source: ${evaluation.budget.stepsTaken} steps")
        }
    }

    @Test
    fun `thousands of generated fields join their container in time proportional to their count`() {
        loadedClean("#S: { for i in 1..40000 { (\"k\${i}\"): #int } }")
        val written = (0 until 10_000).joinToString(", ") { "w$it: $it" }
        loadedClean("s: { $written, for i in 1..10000 { (\"k\${i}\"): i } }")
    }

    @Test
    fun `a key rule's test the steps budget stops refuses no field, so the budget's error is said alone`() {
        val names = (0 until 60).joinToString(", ") { "k${"a".repeat(40)}$it: 1" }
        val source = "#s: { pattern`k(a|aa)*[0-9]+`: _ }\nx: #s & { $names }"
        val whole = loadOne(source).assertClean().budget.stepsTaken
        for (steps in whole / 3 until whole step (whole + 199) / 200) {
            val stopped = loadOne(source, options = LoadOptions(budgets = Budgets(steps = steps)))
            assertEquals(listOf(ErrorCode.BUDGET_STEPS), stopped.codes(), "steps: $steps")
        }
    }

    @Test
    fun `a message quotes the start of a long string or key, not all of it`() {
        val long = "a".repeat(30_000)
        val unread = listOf("x: 1 \"$long\"", "x: [1 \"$long\"]", "x $long", "for k in a$long {}", "x: instant`$long`")
        for (source in listOf("x: \"$long\" & pattern`b`", "x: \"$long\" & 1", "#d: { k?: #int }\nx: #d & { $long: 1 }") + unread) {
            val message = loadOne(source).verify().single().message
            assertTrue(message.length < 500, "${message.length} characters")
        }
    }

    @Test
    fun `a long meet chain is read without the stack`() {
        // Reading a value for its annotations (SPEC §4.4) walks an `&` chain, in a locale's facet transform too.
        val chain = List(50_000) { "1" }.joinToString(" & ")
        for ((name, source) in listOf(
            "t" to "a: $chain & { @name: { full: \"A\" } }",
            "locale/es" to "a: $chain & { @name: { full: \"A\" } }",
            "u" to "#s: { a?: $chain }",
            "locale/en" to "a: " + List(50_000) { "{ b: 1 }" }.joinToString(" & "),
        )) {
            val evaluation = loadOf(name to source, standardLibrary = name.startsWith("locale/"))
            assertTrue(
                evaluation.codes().all {
                    it == ErrorCode.BUDGET_DEPTH || it == ErrorCode.BUDGET_STEPS
                },
                "$name: ${evaluation.codes()}",
            )
        }
    }

    @Test
    fun `a dense call graph's cycles are the budget's to stop`() {
        val functions = 400
        val dense = (0 until functions).joinToString("\n") { caller ->
            "f$caller(x): [" + (0 until functions).joinToString(", ") { callee -> "f$callee(x)" } + "]"
        }
        val evaluation = loadOne(dense)
        assertTrue(ErrorCode.BUDGET_STEPS in evaluation.codes(), evaluation.codes().distinct().toString())
    }

    @Test
    fun `a doubling string is refused before it is built`() {
        // `a: b + b` down a page doubles: the source stays linear while the value does not.
        val doubling = "a0: \"xxxxxxxxxxxxxxxx\"\n" + (1..40).joinToString("\n") { "a$it: a${it - 1} + a${it - 1}" }
        assertTrue(doubling.length < 700, "the whole document is under 700 bytes")
        assertEquals(listOf(ErrorCode.BUDGET_STRING_LENGTH), loadOne(doubling).codes())
        // Interpolation builds strings too, and meets the same budget.
        val interpolated = (1..40).joinToString("\n") { "a$it: \"\${a${it - 1}}\${a${it - 1}}\"" }
        assertEquals(listOf(ErrorCode.BUDGET_STRING_LENGTH), loadOne("a0: \"xxxxxxxxxxxxxxxx\"\n$interpolated").codes())
    }

    @Test
    fun `interpolations nested past the depth budget are read in linear time and memory`() {
        // A level's text is lexed once.
        val levels = 150_000
        val evaluation = loadOne("a: " + "\"\${".repeat(levels) + "1" + "}\"".repeat(levels))
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), evaluation.codes())
    }

    @Test
    fun `ten thousand fragments of one field each load within the default budget`() {
        // A fragment meets only its own fields into the bundle, not the whole bundle so far.
        val fragments = (0 until 10_000).map { "f$it" to "f$it: $it" }
        val evaluation = loadOf(*fragments.toTypedArray())
        assertEquals(emptyList(), evaluation.codes())
        assertEquals(10_000, evaluation.toHost()?.size)
    }

    @Test
    fun `three thousand fragments each writing one entry of a struct load within the default budget`() {
        // The field's fragments are its operands, gathered at once, not met one into the meet of all before.
        val fragments = (0 until 3_000).map { "r$it" to "recipes: { r$it: { title: \"t\", serves: $it } }" }
        val evaluation = loadOf(*fragments.toTypedArray())
        assertEquals(emptyList(), evaluation.codes())
        assertEquals(3_000, (evaluation.toHost()?.get("recipes") as Map<*, *>).size)
    }

    @Test
    fun `a value shared along many paths is charged its export along each, so a clean load exports in bounded size`() {
        val levels = (1..40).joinToString("\n") { "l$it: { a: l${it - 1}, b: l${it - 1} }" }
        val evaluation = loadOne("l0: { f: 1 }\n$levels")
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.codes())
        assertIs<Bottom>(evaluation.root)
        assertSame(ExportOptions.OMIT, evaluation.root.toHost())
        val few = (1..8).joinToString("\n") { "l$it: { a: l${it - 1}, b: l${it - 1} }" }
        assertEquals(emptyList(), loadOne("l0: { f: 1 }\n$few").codes())
    }

    @Test
    fun `the definitions of a shape whose fields share their parts are described in proportion to its size`() {
        // Each part is described once and shared, never once for each path through the shape.
        val levels = (1..60).joinToString("\n") { "  l$it: { a: l${it - 1}, b: l${it - 1} }" }
        val evaluation = loadOne("#d: {\n  k: #int\n  l0: { a: k * 1, b: k * 2 }\n$levels\n}")
        val shape = assertIs<SchemaType.Struct>(describeDefinitions(evaluation).getValue("#d").type).shape
        val top = assertIs<SchemaType.Struct>(shape.fields.last().type).shape
        assertSame(top.fields[0].type, top.fields[1].type)
    }

    @Test
    fun `a large argument passed to a host function on many calls crosses once`() {
        var calls = 0
        val count = HostFunction { _ ->
            calls++
            1
        }
        val source = "big: { for i in 1..20000 { (\"k\${i}\"): i } }\nn: math.sum([each i in 1..4000: \$count(big)])"
        val evaluation = loadOne(source, standardLibrary = true, options = LoadOptions(constants = mapOf("count" to count))).assertClean()
        assertEquals(4_000L, evaluation.int("n"))
        assertEquals(1, calls, "one answer for the same arguments")
    }

    @Test
    fun `key rules that nest a definition a thousand deep are the depth budget's to stop`() {
        val chain = (0 until 1_000).joinToString("\n") { "#k$it: { _: #k${it + 1} }" }
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), loadOne("$chain\n#k1000: #int").codes())
    }

    @Test
    fun `a call that waits for a run on an argument many paths share loads promptly`() {
        val source = "\$fx: { f(x): #int }\ntwo(x): { a: x, b: x }\ny: \$fx.f(${doubled(22)})"
        assertIs<FormulaValue>(loadOne(source).assertClean().field("y"))
    }

    @Test
    fun `a definition's annotations many paths share reflect promptly, and past the steps budget as none`() {
        val evaluation = loadOne("two(x): { a: x, b: x }\n#d: { @x: ${doubled(22)}, @name: \"D\", v: #int }\ny: #d & { v: 1 }")
        assertEquals(emptyMap(), describeDefinitions(evaluation.assertClean()).getValue("#d").annotations)
        assertEquals(setOf("x", "name"), annotationsOf(evaluation, "#d")?.fields?.keys)
        val few = loadOne("two(x): { a: x, b: x }\n#d: { @x: ${doubled(8)}, @name: \"D\", v: #int }").assertClean()
        assertEquals(setOf("x", "name"), describeDefinitions(few).getValue("#d").annotations.keys)
    }

    @Test
    fun `defaults are taken of a shape many paths share in proportion to its size`() {
        val levels = (1..40).joinToString("\n") { "#n$it: { a: #n${it - 1}, b: #n${it - 1} }" }
        val evaluation = loadOne("#n0: { c: *1 | 2 }\n$levels").assertClean()
        assertIs<StructValue>(takeDefaults(evaluation.definitions.getValue("n40").value))
        // A claim that names it takes what it gives at each of its paths, which its export is charged for (SPEC §3.2, §11).
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOne("#n0: { c: *1 | 2 }\n$levels\ny: #n40").codes())
    }

    @Test
    fun `an export many paths share is charged before it is built, under any budgets`() {
        for (budgets in listOf(Budgets.DEFAULT, Budgets.GENEROUS)) {
            val evaluation = loadOne("two(x): { a: x, b: x }\ny: ${doubled(30)}", options = LoadOptions(budgets = budgets))
            assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.codes(), budgets.toString())
        }
    }

    /** `{ c: 1 }` doubled [times] over by `two`, which gives a struct holding its argument twice. */
    private fun doubled(times: Int): String = (1..times).fold("{ c: 1 }") { inner, _ -> "two($inner)" }

    @Test
    fun `two sequences of eighty thousand entries ordered differently are judged in linear time`() {
        val keys = (0 until 80_000).map { "k$it" }
        val swapped = keys.dropLast(2) + keys.takeLast(2).reversed()
        val evaluation = loadOne("a: [${keys.joinToString(", ") { "$it: 1" }}] & [${swapped.joinToString(", ") { "$it: 1" }}]")
        val expected = "a: `k79999` comes before `k79998` here, and after it in the other sequence — order them alike"
        assertEquals(listOf(expected), evaluation.messages())
    }

    @Test
    fun `a load its budget stops has no value`() {
        val evaluation = loadOne("small: 1\nbig: " + "9".repeat(2_000))
        assertEquals(listOf(ErrorCode.BUDGET_NUMBER_BITS), evaluation.codes())
        assertIs<Bottom>(evaluation.root)
        assertNull(evaluation.toHost())
        assertEquals(emptyList(), evaluation.formulas())
    }

    @Test
    fun `a run its budget stops gives no value`() {
        val evaluation = loadOne("\$n: #int\nx: \$n > 0 ? { a: \$n, b: [each i in 0..\$n: i] } : null").assertClean()
        val result = evaluation.runField("x", mapOf("n" to 50_000_000))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), result.errors.map { it.code })
        assertIs<Bottom>(result.value)
        assertSame(ExportOptions.OMIT, result.value.toHost())
    }

    @Test
    fun `a three-million-digit literal comes back promptly`() {
        val evaluation = loadOne("big: " + "9".repeat(3_000_000))
        assertEquals(listOf("a number literal of 3,000,000 digits is past the number budget of 4,096 bits"), evaluation.messages())
    }

    @Test
    fun `a refused key among long names costs little, and so do the long names it leaves missing`() {
        fun long(index: Int) = "f${index}_${"x".repeat(3_000)}"
        val shape = "#s: { ${(0 until 60).joinToString(", ") { "${long(it)}: #int" }} }"
        val evaluation = loadOne("$shape\nx: #s & { ${long(99).replaceFirst("x", "y")}: 1 }", standardLibrary = true)
        assertEquals(List(60) { ErrorCode.MISSING_REQUIRED } + ErrorCode.FIELD_NOT_ALLOWED, evaluation.codes())
    }

    @Test
    fun `a wide shape met by many misspelt claims is the budget's to stop`() {
        // The misspelt field waits for another shape to admit it (SPEC §3.3), so each claim walks the whole shape.
        val shape = (0 until 3_000).joinToString(", ") { "f$it?: #int" }
        val claims = (0 until 1_000).joinToString("\n") { "c$it: #s & { g$it: 1 }" }
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOne("#s: { $shape }\n$claims", standardLibrary = true).codes())
    }

    @Test
    fun `forty thousand conflicts are said promptly, each once`() {
        // Saying each once must not rescan every error so far, or n conflicts cost n².
        val evaluation = loadOne((1..40_000).joinToString("\n") { "a$it: 1 & 2" })
        assertEquals(40_000, evaluation.verify().size)
    }

    @Test
    fun `a shape that holds itself through a key rule across three fragments loads within the default budgets`() {
        // Each judging of a shape's data by the same key rule below the first holds the shapes' composition, not a new claim.
        val evaluation = loadOf(
            "a" to "#R: { f(p): p + 1, a: #S & { b: null, k: null, n?: 12 }, @note: \"N\" }\n#S: {}",
            "b" to "#R: { !pattern`k`: #R }\nx: \"s\"",
            "locale/es" to "#S: { b: [], if k { a: 1 }, a: {} }\nx: [n: n, a: 2]\n" +
                "y: #R & { k: y.k, if k { n: 1 }, b: true | 2, n: {} }",
            standardLibrary = true,
        )
        assertTrue(evaluation.codes().none { it.isBudget }, evaluation.codes().toString())
        assertEquals(mapOf("y" to mapOf("n" to emptyMap<String, Any?>())), evaluation.toHost())
    }

    @Test
    fun `an edit that reads itself in a selecting fragment is its cycle, said promptly`() {
        val evaluation = loadOf(
            "a" to "#T: { a?: { b: 1..12, c?: #string } }\ny: #T & { a: { b: 2 } }",
            "locale/es" to "y = y & { a: { b: y.a.b + 1 } }",
        )
        assertEquals(listOf(ErrorCode.REFERENCE_CYCLE), evaluation.codes())
    }

    /** `#t0` to `#t<links>`, each composing the one before, written from the last, met by [items] claims that each read the last. */
    private fun composedChain(links: Int, items: Int): String {
        val chain = (links downTo 1).map { "#t$it: #t${it - 1} & { a?: #int }" }
        return (chain + listOf("#t0: { a?: #int }", "#u: { b?: #int }", "x: [each i in 1..$items: (#t$links & #u) & {}]"))
            .joinToString("\n")
    }

    @Test
    fun `checking what a load holds is charged to its steps, however many shapes each field composes`() {
        // treadle-jvm's evaluator reads definitions in written order, and nests a level for each link the first composes (SPEC §14, item 11).
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), loadOne(composedChain(2_000, 5_000)).codes())
        loadOne(composedChain(40, 20_000)).assertClean()
        val stopped = loadOne(composedChain(150, 100_000), options = LoadOptions(budgets = Budgets(steps = 200_000)))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), stopped.codes())
    }

    @Test
    fun `forty thousand missing fields are said promptly, each once`() {
        // Whether a missing field waits only on the others is judged once per value, not once per pair of fields.
        val shape = (1..40_000).joinToString(", ") { "f$it: #int" }
        val evaluation = loadOne("#d: { $shape }\nx: #d & {}")
        assertEquals(40_000, evaluation.codes().count { it == ErrorCode.MISSING_REQUIRED })
    }

    @Test
    fun `formulas lists each formula once, through what export reaches, however many paths share it`() {
        val arms = "x0: \$device.now\n" + (1..22).joinToString("\n") { "x$it: *0 | { a: x${it - 1}, b: x${it - 1} }" }
        assertEquals(listOf(listOf<Any>("x0")), loadOne(arms, standardLibrary = true).formulas().map { it.path })
        val shapes = "#d0: { f: \$device.now }\n" + (1..22).joinToString("\n") { "#d$it: { a: #d${it - 1}, b: #d${it - 1} }" } + "\ny: #d22"
        assertEquals(emptyList(), loadOne(shapes, standardLibrary = true).formulas())
    }

    @Test
    fun `annotations eight hundred fields share are reflected once, promptly`() {
        val fields = (0 until 800).joinToString("\n") { "  f$it: #int & { @note: big }" }
        val evaluation = loadOne("big: [each i in 1..20000: { k: i }]\n#d: {\n$fields\n}").assertClean()
        val shape = describeDefinitions(evaluation).getValue("#d").shape
        assertEquals(800, shape.fields.size)
        assertEquals(List(800) { 20_000 }, shape.fields.map { assertIs<List<*>>(it.annotations["note"]).size })
    }

    @Test
    fun `annotations are charged as annotationsUnder writes them, so a clean load exports them in bounded size`() {
        fun levels(count: Int): String = "#tagged: { @note: _, a: #int }\nl0: #tagged & { @note: 1, a: 0 }\n" +
            (1..count).joinToString("\n") { "l$it: #tagged & { @note: [l${it - 1}, l${it - 1}], a: $it }" }
        val many = loadOne(levels(40))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), many.codes())
        assertNull(many.toHost(ExportOptions(annotationsUnder = "@")))
        assertEquals(Budgets.DEFAULT.steps + 1, many.budget.stepsTaken, "an overrun is charged no further than the budget")
        val few = loadOne(levels(10)).assertClean()
        assertTrue(few.toHost(ExportOptions(annotationsUnder = "@")).toString().length > 10_000)
    }

    @Test
    fun `host data that holds one object twice at every level is read once, through fromHost, a constant and an answer`() {
        var shared: Map<String, Any?> = mapOf("c" to 1)
        repeat(22) { shared = mapOf("a" to shared, "b" to shared) }
        assertIs<StructValue>(fromHost(shared))
        fun read(through: String) = "\$s: _\nx: \$s.${"$through.".repeat(22)}c"
        val constant = loadOne(read("a"), options = LoadOptions(constants = mapOf("s" to shared))).assertClean()
        assertEquals(mapOf("x" to 1L), constant.toHost())
        val evaluation = loadOne(read("b"))
        val answered = Run(evaluation, mapOf("s" to shared)).evaluate(evaluation.formula("x"))
        assertEquals(1L to emptyList<TreadleError>(), answered.value.toHost() to answered.errors)
    }

    @Test
    fun `a read through a long chain of computed fields finds what it leaves missing once, promptly`() {
        val chain = listOf("x0: #int") + (1..6_000).map { "x$it: x${it - 1} + 1" }
        val evaluation = loadMany("#d: { ${chain.joinToString(", ")} }\ny: #d & {}\nz: y.x6000")
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED), evaluation.codes())
    }

    @Test
    fun `a long chain of computed fields waiting on one missing field is swept in linear time`() {
        val chain = listOf("x0: #int") + (1..100_000).map { "x$it: x${it - 1} + 1" }
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED), loadMany("#d: { ${chain.joinToString(", ")} }\ny: #d & {}").codes())
    }

    @Test
    fun `thousands of measures, and thousands of definitions each written against another, are reflected promptly`() {
        val measures = loadMany((0 until 4_000).joinToString("\n") { "~m$it: { u$it: 1, v$it: 2u$it }" })
        assertEquals(4_000, describeAxes(measures).size)
        val pairs = (0 until 25_000).joinToString("\n") { "#d$it: { a: $it, f: #e$it & {} }\n#e$it: { b?: #int }" }
        assertEquals(50_000, describeDefinitions(loadMany(pairs)).size)
    }

    @Test
    fun `a claim given shape data many paths share is swept and charged promptly`() {
        val levels = (1..22).joinToString("\n") { "#n$it: { a: #n${it - 1}, b: #n${it - 1} }" }
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), loadOne("#n0: { v: 1 }\n$levels\nx: #n22 & {}").codes())
    }

    @Test
    fun `an annotation against a chain of two thousand definitions is judged by the declaration at its end, without the host's stack`() {
        fun source(links: Int, label: String): String {
            val chain = (links downTo 1).joinToString("\n") { "#n$it: #n${it - 1}" }
            return "$chain\n#n0: _ & { @label?: #string }\nx: 5 & #n$links & { @label: $label }"
        }
        // treadle-jvm's evaluator reads definitions in written order, and nests a level for each one the first reads through (SPEC §14,
        // item 11).
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), loadOne(source(2_000, "\"a\"")).codes())
        loadOne(source(200, "\"a\"")).assertClean()
        assertEquals(listOf("x.@label: 7 is not a #string"), loadOne(source(200, "7")).messages())
    }
}
