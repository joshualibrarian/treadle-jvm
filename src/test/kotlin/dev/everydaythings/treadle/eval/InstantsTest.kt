package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.instant
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.value.InstantValue
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Instants as a host reads them (SPEC §8.3): the value a computation gives, and what each refusal says. */
class InstantsTest {
    private val start = "instant`2000-01-01T00:00:00Z`"
    private val startMillis = 946_684_800_000L

    /** The one message [source] gets, with the standard library's `~duration` in front. */
    private fun refusal(source: String): String = loadOne(source, standardLibrary = true).verify().single().message

    @Test
    fun `an instant is written in ASCII digits, whatever the host's locale`() {
        val hosts = Locale.getDefault()
        try {
            for (tag in listOf("fa-IR", "ar-EG", "th-TH-u-nu-thai")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals("instant`2000-01-01T00:00:00.500Z`", instant(startMillis + 500).toString(), tag)
                assertTrue("instant`2000-01-02T00:00:00Z`" in refusal("t: $start & instant`2000-01-02T00:00:00Z`"), tag)
            }
        } finally {
            Locale.setDefault(hosts)
        }
    }

    @Test
    fun `an instant moves by whole milliseconds, its axis's scales read in decimal`() {
        // An axis based on the second still moves by whole ms.
        val seconds = loadOne("~duration: { s: 1, ms: 0.001 }\nt: $start + 5s").assertClean()
        assertEquals(startMillis + 5_000, assertIs<InstantValue>(seconds.field("t")).epochMillis)
    }

    @Test
    fun `an instant counts milliseconds, so the duration axis must spell them`() {
        val moves = listOf(
            "~duration: { h: 1, min: 1/60 }" to "$start + 1h",
            "~duration: { s: 1 }" to "$start - instant`1999-12-31T00:00:00Z`",
        )
        for ((axis, moved) in moves) {
            assertEquals(
                listOf(ErrorCode.TYPE_MISMATCH to "an #instant counts milliseconds, and the `~duration` axis declares no `ms`"),
                loadOne("$axis\nt: $moved").verify().map { it.code to it.message },
                axis,
            )
        }
    }
}
