package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.color
import dev.everydaythings.treadle.exact
import dev.everydaythings.treadle.formula
import dev.everydaythings.treadle.fromHost
import dev.everydaythings.treadle.load
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.StructValue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Plain JVM data handed in as a treadle value, `fromHost` (SPEC §12.6). */
class FromHostTest {
    @Test
    fun `a host value comes in as it says it is`() {
        assertEquals(3L, fromHost(3).toHost())
        assertTrue(assertIs<NumberValue>(fromHost(3.0)).isFloat)
        assertEquals("1/4", fromHost(BigDecimal("0.25")).toHost())
        assertEquals(BigInteger.TWO.pow(128), fromHost(BigInteger.TWO.pow(128)).toHost())
        assertIs<InstantValue>(fromHost(Instant.ofEpochMilli(1_000)))
        assertEquals(listOf("b", "a"), assertIs<StructValue>(fromHost(linkedMapOf("b" to 1, "a" to 2))).fields.keys.toList())
        assertIs<ListValue>(fromHost(listOf(1, 2)))
        assertIs<NullValue>(fromHost(null))
        val evaluation = loadOf(
            "main" to "\$order: { guests: #int, kitchen: #string, oven?: { temp: #float } }\n\$mine: { n: #number }\n" +
                "g: \$order.guests\nt: \$order.oven.temp / 2\nu: \$mine.n / 2",
            standardLibrary = true,
        ).assertClean()
        fun ran(name: String, answers: Map<String, Any?>) = Run(evaluation, answers).evaluate(evaluation.formula(name))
        val oven = mapOf(
            "order" to mapOf("guests" to 4096, "kitchen" to "main", "oven" to mapOf("temp" to 51.0)),
            "mine" to mapOf("n" to 51),
        )
        assertEquals(4096L, ran("g", oven).value.toHost(), "the exact integer")
        assertEquals(25.5, ran("t", oven).value.toHost(), "a Double is a float")
        assertEquals("51/2", ran("u", oven).value.toHost(), "an Int is exact, under #number")
        assertEquals(
            listOf("\$order.oven.temp: the host's answer does not satisfy `\$order` — 51 is not a #float"),
            ran("t", mapOf("order" to mapOf("guests" to 1, "kitchen" to "main", "oven" to mapOf("temp" to 51)))).errors.map { it.message },
            "an Int is an #int, whatever its contract asks (SPEC §12.6)",
        )
        assertEquals(
            listOf("\$order.guests: the host's answer does not satisfy `\$order` — 1.5 is not an #int"),
            ran("g", mapOf("order" to mapOf("guests" to 1.5, "kitchen" to "main"))).errors.map { it.message },
            "a Double is a float, and no #int",
        )
    }

    @Test
    fun `what has no treadle meaning, and a structure holding itself, are ⊥, never a hang`() {
        assertIs<Bottom>(fromHost(Any()))
        val loop = hashMapOf<String, Any?>().also { it["self"] = it }
        assertIs<Bottom>(assertIs<StructValue>(fromHost(loop)).fields.getValue("self").value)
    }

    @Test
    fun `host data nested past the depth budget is ⊥, never a stack overflow`() {
        var deep: Any = 1
        repeat(5_000) { level -> deep = if (level % 2 == 0) mapOf("a" to deep) else listOf(deep) }
        val evaluation = loadOf("main" to "x: \$c", options = LoadOptions(constants = mapOf("c" to deep)))
        assertEquals(listOf(ErrorCode.BUDGET_DEPTH), evaluation.verify().map { it.code })
        assertIs<Bottom>(evaluation.root)
        assertEquals(ErrorCode.BUDGET_DEPTH, assertIs<Bottom>(fromHost(deep)).error.code)
        assertIs<ListValue>(fromHost(deep, Budgets(depth = 10_000)), "within a host's raised depth")
    }

    @Test
    fun `a host map with a key that is no string is no struct`() {
        for (map in listOf(mapOf(1 to 1), linkedMapOf<Any, Int>("a" to 1, 'b' to 2))) {
            val refusal = assertIs<Bottom>(fromHost(map)).error
            assertEquals(ErrorCode.TYPE_MISMATCH, refusal.code)
            assertEquals("the host's answer, a Map, holds a key that is not a string", refusal.message)
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = [Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY])
    fun `a host number that is not finite has no treadle meaning`(number: Double) {
        // No value is ever an infinity or a NaN (SPEC §5.3, §12.6): refused at the boundary, never exported.
        assertEquals(ErrorCode.TYPE_MISMATCH, assertIs<Bottom>(fromHost(number)).error.code)
        assertEquals(ErrorCode.TYPE_MISMATCH, assertIs<Bottom>(fromHost(number.toFloat())).error.code)
    }

    @Test
    fun `a host number with a huge scale is refused by its digits before it is built`() {
        // Exact, its denominator would be ten to the billionth.
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(fromHost(BigDecimal("1E-1000000000"), Budgets.GENEROUS)).error.code)
        val refused = assertIs<Bottom>(fromHost(BigDecimal("1E-2000"))).error
        assertEquals("the host's number 1E-2000 is past the number budget of 4,096 bits", refused.message)
    }

    @Test
    fun `a host integer is held to the number budget, whatever type carries it`() {
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(fromHost(BigInteger.TWO.pow(100_000))).error.code)
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(fromHost(1L shl 40, Budgets.DEFAULT.withNumberBits(32))).error.code)
        assertEquals(1L shl 20, fromHost(1L shl 20, Budgets.DEFAULT.withNumberBits(32)).toHost())
    }

    @Test
    fun `an exact number a host builds is in lowest terms, out of range for a zero denominator, and held to the number budget`() {
        fun ratio(numerator: Long, denominator: Long) = exact(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator))
        assertEquals(listOf<Any?>("1/2", "-3/2", 2L), listOf(ratio(2, 4), ratio(6, -4), ratio(4, 2)).map { it.toHost() })
        assertEquals("1/3", ratio(1, 3).toString())
        val byZero = assertIs<Bottom>(ratio(1, 0)).error
        assertEquals(ErrorCode.OUT_OF_RANGE to "division by zero", byZero.code to byZero.message)
        assertEquals(ErrorCode.BUDGET_NUMBER_BITS, assertIs<Bottom>(exact(BigInteger.TWO.pow(5_000), BigInteger.valueOf(3))).error.code)
        val third = assertIs<NumberValue>(ratio(1, 3)).exact
        val handed = loadOf("main" to "x: \$c", options = LoadOptions(constants = mapOf("c" to third))).assertClean()
        assertEquals(mapOf("x" to "1/3"), handed.toHost(), "a Ratio crosses back as the number it is")
    }

    @Test
    fun `a host instant is whole milliseconds, and one between them is refused rather than rounded`() {
        // An instant counts whole milliseconds (SPEC §8.3).
        val refusal = assertIs<Bottom>(fromHost(Instant.ofEpochSecond(0, 1_500_000))).error
        assertEquals(
            ErrorCode.TYPE_MISMATCH to "the host's instant, 1.5 ms, is not a whole number of milliseconds",
            refusal.code to refusal.message,
        )
    }

    @Test
    fun `only an ordered collection is a list, so a set has no treadle meaning`() {
        // A list's positions are its meaning (SPEC §2.4, §12.6).
        val refusal = assertIs<Bottom>(fromHost(hashSetOf(1, 2))).error
        assertEquals(ErrorCode.TYPE_MISMATCH to "the host's answer, a set, has no treadle meaning", refusal.code to refusal.message)
        assertIs<ListValue>(fromHost(arrayOf(1, 2)))
    }

    @Test
    fun `a host string holding a lone surrogate has no treadle meaning`() {
        val refusal = assertIs<Bottom>(fromHost("a\uD800b")).error
        assertEquals(
            ErrorCode.TYPE_MISMATCH to "the host's string holds a lone surrogate, which no treadle text can write",
            refusal.code to refusal.message,
        )
        assertEquals("a\uD83D\uDE00b", fromHost("a\uD83D\uDE00b").toHost())
    }

    @Test
    fun `a refused datum in a constant is said where it is read, named by its path from the constant`() {
        val constants = mapOf("c" to linkedMapOf("a" to Double.NaN, "b" to 1))
        val whole = load(listOf(Fragment("main", "x: \$c")), LoadOptions(constants = constants))
        val part = load(listOf(Fragment("main", "x: \$c.a")), LoadOptions(constants = constants))
        for (evaluation in listOf(whole, part)) {
            val error = evaluation.verify().single()
            assertEquals("\$c.a: the host's answer NaN is not finite, and treadle has no infinity or NaN", error.message)
            assertEquals(4, error.span.column, "at the read")
        }
        val locked = mapOf("c" to mapOf("a" to Supplier<Any> { throw IllegalStateException("the cellar is locked") }))
        val refused = load(listOf(Fragment("main", "x: \$c.a")), LoadOptions(constants = locked)).verify().single()
        assertEquals(
            listOf(ErrorCode.HOST_FAILURE, "\$c.a: the host could not answer — the cellar is locked", 4),
            listOf(refused.code, refused.message, refused.span.column),
        )
    }

    @Test
    fun `a refused field or item in what fromHost reads is ⊥ holding its error, named by its path`() {
        val host = assertIs<StructValue>(fromHost(mapOf("site" to mapOf("port" to Double.NaN))))
        val port = assertIs<StructValue>(host.fields.getValue("site").value).fields.getValue("port").value
        assertEquals(
            "site.port: the host's answer NaN is not finite, and treadle has no infinity or NaN",
            assertIs<Bottom>(port).error.message,
        )
        val item = assertIs<ListValue>(fromHost(listOf(Double.NaN))).items.single()
        assertEquals("[0]: the host's answer NaN is not finite, and treadle has no infinity or NaN", assertIs<Bottom>(item).error.message)
    }

    @Test
    fun `a refused datum a fromHost value holds is said where a load or a run reads it, named by its path from the constant or answer`() {
        val made = fromHost(linkedMapOf("site" to mapOf("port" to Double.NaN), "ok" to 1))
        val read = load(listOf(Fragment("main", "x: \$c.site.port\nz: \$c.ok")), LoadOptions(constants = mapOf("c" to made)))
        assertEquals(listOf("\$c.site.port: the host's answer NaN is not finite, and treadle has no infinity or NaN"), read.messages())
        assertEquals(mapOf("z" to 1L), read.toHost())
        val byZero = mapOf("s" to mapOf("x" to exact(BigInteger.ONE, BigInteger.ZERO)))
        assertEquals(
            listOf("\$s.x: division by zero"),
            load(listOf(Fragment("main", "x: \$s.x")), LoadOptions(constants = byZero)).messages(),
        )
        val held = loadOf("main" to "\$site: { port: #int }\nx: \$site.port + 1").assertClean()
        val run = Run(held, mapOf("site" to fromHost(mapOf("port" to Double.NaN)))).evaluate(held.formula("x"))
        val said = run.errors.map { it.message }
        assertEquals(listOf("\$site.port: the host's answer NaN is not finite, and treadle has no infinity or NaN"), said)
    }

    @Test
    fun `a host builds a colour from its text, and its string stays a string`() {
        fun handed(value: Any) =
            load(listOf(Fragment("main", "\$s: { c: #color }\na: \$s.c")), LoadOptions(constants = mapOf("s" to mapOf("c" to value))))
        assertEquals(mapOf("a" to "#aabbcc"), handed(color("#ABC")).assertClean().toHost())
        assertEquals("color`#00000088`", color("#0008").toString())
        assertEquals(
            listOf(
                "\$s.c: the host's text \"orange\" is not a colour — write `#` and three, four, six or eight hex digits: `#f28c00`, or `#f28c0080` with alpha",
            ),
            handed(color("orange")).messages(),
        )
        assertEquals(listOf("\$s.c: the host's answer does not satisfy `\$s` — \"#aabbcc\" is not a #color"), handed("#aabbcc").messages())
    }

    @Test
    fun `a host's number past the number budget stops the load, as one a document writes does`() {
        val past = BigInteger.TWO.pow(5_000)
        for (number in listOf<Any>(past, exact(past, BigInteger.ONE))) {
            val evaluation = load(listOf(Fragment("main", "y: \$s.x * 1")), LoadOptions(constants = mapOf("s" to mapOf("x" to number))))
            assertEquals(listOf(ErrorCode.BUDGET_NUMBER_BITS), evaluation.codes())
            assertIs<Bottom>(evaluation.root)
        }
    }

    @Test
    fun `a host value that contains itself, under a contract, is said at the contract, named by its path`() {
        val self = linkedMapOf<String, Any?>("a" to 1).also { it["me"] = it }
        val options = LoadOptions(constants = mapOf("s" to mapOf("x" to self)))
        val evaluation = load(listOf(Fragment("a", "\$s: { x: _ }"), Fragment("b", "y: \$s.x")), options)
        val error = evaluation.verify().single()
        assertEquals(listOf("\$s.x.me: the host's answer contains itself", "a:1:1"), listOf(error.message, error.span.toString()))
        assertEquals(mapOf("y" to mapOf("a" to 1L)), evaluation.toHost())
    }
}
