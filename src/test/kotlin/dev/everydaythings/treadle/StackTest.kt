package dev.everydaythings.treadle

import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.pattern.PatternException
import dev.everydaythings.treadle.pattern.PatternOptions
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.value.Judgements
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Walk
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Whatever its thread's stack, a host gets the answer a document within its budgets has, and nothing thrown (SPEC §11). */
class StackTest {
    private val levels = 2_000
    private val generous = Budgets(depth = 20_000)

    /** [inner] in structs [levels] deep, each `{ a: … }`. */
    private fun nested(inner: String): String = "{ a: ".repeat(levels) + inner + " }".repeat(levels)

    private val structs = nested("1")

    /** A document [levels] deep every way one nests: structs, lists, a sum, arms, calls, a function's body, references, definitions. */
    private val document = buildString {
        appendLine("\$tick: #int")
        appendLine("f(x): x")
        appendLine("#shape: $structs")
        appendLine("structs: $structs")
        appendLine("lists: " + "[".repeat(levels) + "1" + "]".repeat(levels))
        appendLine("sum: " + "(1 + ".repeat(levels) + "\$tick" + ")".repeat(levels))
        appendLine("arms: " + "(*{ a: ".repeat(levels) + "1" + " } | 0)".repeat(levels))
        appendLine("calls: " + "f(".repeat(levels) + "1" + ")".repeat(levels))
        appendLine("nests(x): " + "f(".repeat(levels) + "x + \$tick" + ")".repeat(levels))
        appendLine("r0: 1")
        for (level in 1..levels) appendLine("r$level: r${level - 1}")
        appendLine("#d0: #int")
        for (level in 1..levels) appendLine("#d$level: { a: #d${level - 1} }")
        appendLine("worn: #d$levels & $structs")
    }

    init {
        // Classes load on the stack that first uses them, and loading one deep in a cold JVM can itself overflow.
        load(listOf(Fragment("t", "use lib\nf: \$device.now\nx: { a: 1 }")), LoadOptions(imports = { listOf(Fragment("lib", "s: 1")) }))
            .root.toHost(ExportOptions(formula = { "later" }))
    }

    /** What a host reads of [document] through every entry point, and every value printed. */
    private fun readings(): List<Any?> {
        val fragment = Fragment("t", document)
        val evaluation = load(listOf(fragment), LoadOptions(budgets = generous))
        return listOf(
            evaluation.verify().map { it.format() },
            parse(fragment, ParseOptions(generous)).errors,
            evaluation.toHost(),
            Run(evaluation, mapOf("tick" to 1)).evaluate(evaluation.formula("sum")).value.toHost(),
            Run(evaluation, mapOf("tick" to 1)).call(evaluation.field("nests"), listOf(2)).value.toHost(),
            describeDefinitions(evaluation).keys,
            describeContracts(evaluation).keys,
            describeAxes(evaluation).size,
            describeType(evaluation.field("structs")) is SchemaType.Struct,
            describeType(evaluation.field("worn")) is SchemaType.Struct,
            annotationsOf(evaluation.field("structs")),
            Pattern.compile("(".repeat(levels) + "a" + ")".repeat(levels), PatternOptions(generous)).matches("a"),
            evaluation.formulas().map { it.path },
            (evaluation.root as KeyedValue).fields.mapValues { (_, binding) -> binding.value.toString() },
        )
    }

    @Test
    fun `every entry point gives on a small stack what it gives on a large one`() {
        val onALargeStack = readings()
        assertEquals(emptyList<String>(), onALargeStack.first(), "the document is within its budgets")
        for (kilobytes in listOf(128L, 256L)) {
            assertEquals(
                onALargeStack,
                onStack(kilobytes * 1024) { readings() },
                "on $kilobytes KiB",
            )
        }
    }

    @Test
    fun `a read the stack cuts short leaves this thread's walk as the read found it`() {
        val found = Walk.here().mark()
        var first = true
        val read = withinHostStack({
            if (first) {
                first = false
                // What the frames near the stack's end fail to take back, where an overflow leaves them no room to.
                with(Walk.here()) {
                    building.addLast(Thunk.lazy(name = "sum") { NumberValue.integer(1) })
                    comparisons.addLast(0)
                    provisional.addLast(null)
                    asked = Judgements(onCycle = false)
                    writing[this] = writing.size
                }
                throw StackOverflowError()
            }
            "read"
        }, overflowed = { "overflowed" })
        assertEquals("read", read)
        assertEquals(found, Walk.here().mark())
        val evaluation = load(listOf(Fragment("t", "x: (*1 | 2) & (1 | *2)")))
        assertEquals(listOf(ErrorCode.AMBIGUOUS_DEFAULT to "x"), evaluation.verify().map { it.code to it.path })
    }

    @Test
    fun `a value nested past this thread's stack prints`() {
        var nested: Any = 1L
        repeat(20_000) { nested = listOf(nested) }
        val value = fromHost(nested, generous)
        assertEquals("[".repeat(20_000) + "1" + "]".repeat(20_000), onStack { value.toString() })
    }

    @Test
    fun `a load retried on a wide stack asks its host for each import and each constant once`() {
        var resolved = 0
        var read = 0
        val options = LoadOptions(
            budgets = generous,
            imports = {
                resolved++
                listOf(Fragment("lib", "shared: 1"))
            },
            constants = mapOf(
                "site" to Supplier {
                    read++
                    mapOf("port" to 80)
                },
            ),
        )
        val evaluation = onStack { load(listOf(Fragment("t", "use lib\nx: $structs\np: \$site.port")), options) }
        assertEquals(emptyList(), evaluation.verify())
        assertEquals(1 to 1, resolved to read)
    }

    @Test
    fun `an export retried on a wide stack answers from the host functions it already asked`() {
        val evaluation = load(listOf(Fragment("t", "f: \$device.now\nx: $structs")), LoadOptions(budgets = generous))
        var asked = 0
        onStack {
            evaluation.root.toHost(
                ExportOptions(
                    formula = {
                        asked++
                        "later"
                    },
                ),
            )
        }
        assertEquals(1, asked)
    }

    @Test
    fun `the host's code runs on the thread that called treadle, though the work is retried on the wide stack`() {
        val askedOn = mutableSetOf<String>()
        fun <T> asked(answer: T): T {
            askedOn += Thread.currentThread().name
            return answer
        }
        val options = LoadOptions(
            budgets = generous,
            imports = { asked(listOf(Fragment("lib", "shared: 1"))) },
            constants = mapOf("site" to Supplier { asked(mapOf("port" to 80)) }),
        )
        val caller = onStack {
            val evaluation = load(listOf(Fragment("t", "use lib\nf: \$device.now\nx: ${nested("\$site.port")}")), options)
            evaluation.root.toHost(ExportOptions(formula = { asked("later") }))
            Thread.currentThread().name
        }
        assertEquals(setOf(caller), askedOn)
    }

    @Test
    fun `a pattern nested past this host's stack under a raised depth is budget-depth, never overflowed`() {
        val groups = "(".repeat(2_000_000) + "a" + ")".repeat(2_000_000)
        val pastAnyStack = Budgets(depth = 1_000_000_000)
        val refusal = ErrorCode.BUDGET_DEPTH to "this pattern nests deeper than this host's stack allows"
        val refused = assertFailsWith<PatternException> { Pattern.compile(groups, PatternOptions(pastAnyStack)) }
        assertEquals(refusal, refused.code to refused.message)
        val evaluation = load(listOf(Fragment("main", "p: pattern`$groups`\nq: 1")), LoadOptions(budgets = pastAnyStack))
        assertEquals(listOf(refusal), evaluation.verify().map { it.code to it.message })
        assertEquals(mapOf("q" to 1L), evaluation.toHost(), "the load says it at the pattern and reads on")
    }

    @Test
    fun `an interrupted host's load gives the host its interruption back once the wide stack has finished, and keeps its interrupt`() {
        val constants = mapOf(
            "site" to Supplier {
                Thread.currentThread().interrupt()
                mapOf("port" to 80)
            },
        )
        val (thrown, interrupted) = onStack {
            runCatching {
                load(listOf(Fragment("t", "x: ${nested("\$site.port")}")), LoadOptions(budgets = generous, constants = constants))
            }.exceptionOrNull() to Thread.interrupted()
        }
        assertIs<InterruptedException>(thrown, "the host's own act, which no document said")
        assertTrue(interrupted, "the interrupt is the host's to see")
        assertFalse(Thread.getAllStackTraces().keys.any { it.name == "treadle-wide-stack" && it.isAlive }, "the wide stack has finished")
    }

    @Test
    fun `what the host's code throws on the wide stack is its failure to answer, with its reason`() {
        val constants = mapOf(
            "site" to Supplier<Any> { throw IllegalStateException("the site is down") },
            "fx" to mapOf("rate" to HostFunction { throw IllegalStateException("no rate today") }),
        )
        val evaluation = onStack {
            load(
                listOf(Fragment("t", "x: ${nested("\$site.port")}\ny: ${nested("\$fx.rate(1)")}")),
                LoadOptions(budgets = generous, constants = constants),
            )
        }
        assertEquals(
            listOf(
                ErrorCode.HOST_FAILURE to "\$site: the host could not answer — the site is down",
                ErrorCode.HOST_FAILURE to "the host could not answer — no rate today",
            ),
            evaluation.verify().map { it.code to it.message },
        )
    }

    @Test
    fun `a host's cancellation is asked as a load spends its steps, and what it throws cancels the load, on any stack`() {
        val rounds = "x: { for i in 0..5000 { (\"k\${i}\"): i } }"
        var asked = 0
        load(listOf(Fragment("t", rounds)), LoadOptions().withCancellation { asked++ }).assertClean()
        assertTrue(asked > 0)

        class Cancelled : RuntimeException()
        val cancelling = LoadOptions().withCancellation { throw Cancelled() }
        assertFailsWith<Cancelled> { load(listOf(Fragment("t", rounds)), cancelling) }
        val deep = "x: " + "{ a: ".repeat(300) + "1" + " }".repeat(300) + "\n" + rounds.replace("x:", "y:")
        assertFailsWith<Cancelled> { onStack { load(listOf(Fragment("t", deep)), cancelling) } }
    }
}
