package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.ExportOptions
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.instant
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.toHost
import java.math.BigInteger
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Export (SPEC §12.1): a value as ordinary host data, and the functions by which a host says how each kind crosses. */
class ExportTest {
    private fun Evaluation.exported(options: ExportOptions = ExportOptions()): Map<String, Any?> = assertNotNull(toHost(options))

    @Test
    fun `a value comes out as ordinary host data`() {
        val data = loadOne(
            """
            id: "pancakes"
            count: 12
            ratio: 0.5
            keeps: true
            nothing: null
            steps: [ mix: { minutes: 5 }, fry: { minutes: 10 } ]
            list: [1, 2, 3]
            """.trimIndent(),
        ).exported()
        assertEquals("pancakes", data["id"])
        assertEquals(12L, data["count"])
        assertEquals(0.5, data["ratio"])
        assertEquals(true, data["keeps"], "a boolean crosses as one")
        assertTrue(data.containsKey("nothing"))
        assertNull(data["nothing"])
        assertEquals(listOf(1L, 2L, 3L), data["list"])
        // A sequence's order is data, so the map carrying it keeps it.
        assertEquals(listOf("mix", "fry"), (data["steps"] as Map<*, *>).keys.toList())
    }

    @Test
    fun `an integer past a Long's range crosses as a BigInteger, never wrapped`() {
        // `toLong()` would keep the low 64 bits, crossing 2^64 as 0.
        val data = loadOne(
            """
            fits: 9_223_372_036_854_775_807
            big: 100_000_000 * 100_000_000 * 100_000_000 * 100_000_000
            two64: 4_294_967_296 * 4_294_967_296
            """.trimIndent(),
        ).exported()
        assertEquals(Long.MAX_VALUE, data["fits"])
        assertEquals(BigInteger.TEN.pow(32), data["big"])
        assertEquals(BigInteger.TWO.pow(64), data["two64"])
    }

    @Test
    fun `an exact function receives every exact number, and an instant function every instant`() {
        val options = ExportOptions(
            exact = { numerator, denominator -> if (denominator == BigInteger.ONE) numerator else listOf(numerator, denominator) },
            instant = { Instant.ofEpochMilli(it) },
        )
        val data = loadOne("small: 42\nthird: 1/3\nhalf: 0.5\nat: instant`2000-01-01T00:00:00Z`").exported(options)
        assertEquals(BigInteger.valueOf(42), data["small"])
        assertEquals(listOf(BigInteger.ONE, BigInteger.valueOf(3)), data["third"])
        assertEquals(0.5, data["half"], "a float is not exact, and never reaches the function")
        assertEquals(Instant.parse("2000-01-01T00:00:00Z"), data["at"])
    }

    @Test
    fun `an exact quantity crosses through the host's exact function`() {
        val evaluation = loadOne("span: 1h + 30min", standardLibrary = true).assertClean()
        val data = evaluation.exported(ExportOptions(exact = { numerator, denominator -> "$numerator over $denominator" }))
        assertEquals(mapOf("value" to "3 over 2", "unit" to "h"), data["span"])
    }

    @Test
    fun `a quantity function receives the quantity, its magnitude on the base unit exact`() {
        val evaluation = loadOne("span: 90s\nlong: 1h + 30min\nplain: 3", standardLibrary = true).assertClean()
        assertEquals(
            mapOf("span" to mapOf("value" to 90L, "unit" to "s"), "long" to mapOf("value" to "3/2", "unit" to "h"), "plain" to 3L),
            evaluation.exported(),
        )
        // Only the host knows whether it wants milliseconds, a Duration, or the pair (SPEC §6.2).
        assertEquals(
            mapOf("span" to 90_000L, "long" to 5_400_000L, "plain" to 3L),
            evaluation.exported(ExportOptions(quantity = { quantity, _ -> evaluation.inBaseUnits(quantity)?.toHost() })),
            "a host with a duration type of its own maps it here",
        )
    }

    @Test
    fun `a host's quantity function gets the powers, and a sequence may cross through its own`() {
        val evaluation = loadOne("pace: 90km/h\nsteps: [ mix: 5, \"10\": 2 ]", standardLibrary = true).assertClean()
        val data = evaluation.exported(
            ExportOptions(
                quantity = { quantity, powers -> "${quantity.number}|$powers" },
                sequence = { entries -> entries.map { it.key } },
            ),
        )
        assertEquals("90|{km=1, h=-1}", data["pace"])
        assertEquals(listOf("mix", "10"), data["steps"])
    }

    @Test
    fun `a formula function values each formula, and a struct holding one keeps its place`() {
        val evaluation = loadOne("\$meter: { t: #int }\nlen: \$meter.t + 1\nlater: { at: \$meter.t }\nfixed: 2")
        // Left out by default; stubbed, or run, by a function.
        assertEquals(mapOf("fixed" to 2L), evaluation.toHost())
        val stubbed = evaluation.exported(ExportOptions(formula = { "<computed at a run>" }))
        assertEquals("<computed at a run>", stubbed["len"])
        assertEquals(mapOf("at" to "<computed at a run>"), stubbed["later"])
    }

    @Test
    fun `an export can carry each container's annotations under a key of the host's`() {
        val evaluation = loadOne("dish: { @name: \"Pancakes\", serves: 4 }").assertClean()
        assertEquals(
            mapOf("serves" to 4L, "@" to mapOf("name" to "Pancakes")),
            evaluation.exported(ExportOptions(annotationsUnder = "@"))["dish"],
        )
    }

    @Test
    fun `annotations crossing under a key take the place of a field of that key, which a function receives once`() {
        val evaluation = loadOne(
            """
            dish: { @name: "Pancakes", "@": 5, serves: 4 }
            steps: [ @name: "Batter", "@": 5, mix: 4 ]
            """.trimIndent(),
        ).assertClean()
        val dish = assertIs<Map<*, *>>(evaluation.exported(ExportOptions(annotationsUnder = "@"))["dish"])
        assertEquals(mapOf("@" to mapOf("name" to "Pancakes"), "serves" to 4L), dish)
        assertEquals(listOf("@", "serves"), dish.keys.toList())
        val inOrder = ExportOptions(annotationsUnder = "@", sequence = { entries -> entries.map { it.key to it.value } })
        assertEquals(listOf("@" to mapOf("name" to "Batter"), "mix" to 4L), evaluation.exported(inOrder)["steps"])
    }
}
