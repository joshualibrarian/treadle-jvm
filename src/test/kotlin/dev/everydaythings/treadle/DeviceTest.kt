package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.InstantValue
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The device (SPEC §10.5): its settings, the platform's at load, its time at a run, and a host's own in their place. */
class DeviceTest {
    private val soon = "soon: \$device.now + 1s"
    private val week =
        "first: \$device.region.firstDay\nweekend: \$device.region.weekend\n" +
            "hours: \$device.region.hours\ncode: \$device.region.code"

    /** [source] loaded behind the standard library, with [device] the host's answer for the device at load. */
    private fun withDevice(source: String, device: Map<String, Any?>): Evaluation =
        loadOne(source, standardLibrary = true, options = LoadOptions(constants = mapOf("device" to device))).assertClean()

    /** What [source] exports, loaded behind the standard library with the platform's zone and locale set to [zone] and [locale]. */
    private fun onPlatform(source: String, zone: ZoneId = ZoneId.of("Asia/Tokyo"), locale: Locale = Locale.US): Any? {
        val givenZone = TimeZone.getDefault()
        val givenLocale = Locale.getDefault(Locale.Category.FORMAT)
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        Locale.setDefault(Locale.Category.FORMAT, locale)
        try {
            return loadedClean(source).root.toHost()
        } finally {
            TimeZone.setDefault(givenZone)
            Locale.setDefault(Locale.Category.FORMAT, givenLocale)
        }
    }

    @Test
    fun `with no host time the built-in answers now with the current instant`() {
        val evaluation = loadOne(soon, standardLibrary = true).assertClean()
        val before = System.currentTimeMillis()
        val soonAtRun = assertIs<InstantValue>(evaluation.runField("soon").value).epochMillis
        val after = System.currentTimeMillis()
        assertTrue(soonAtRun in (before + 1000)..(after + 1000), "expected ≈ now + 1s, got $soonAtRun")
    }

    @Test
    fun `the device's zone and locale are the platform's, read at load, and a host may answer others`() {
        val settings = "zone: \$device.zone\nlocale: \$device.locale"
        assertEquals(mapOf("zone" to "Asia/Tokyo", "locale" to "en-US"), onPlatform(settings))
        val buddhist = Locale.forLanguageTag("th-TH-u-ca-buddhist")
        assertEquals(mapOf("zone" to "Asia/Tokyo", "locale" to "th-TH"), onPlatform(settings, locale = buddhist), "less its extension")
        assertEquals(
            mapOf("zone" to "Asia/Tokyo", "locale" to "und"),
            onPlatform(settings, locale = Locale.ROOT),
            "or und where it gives none",
        )
        assertEquals("Europe/Paris", withDevice("zone: \$device.zone", mapOf("zone" to "Europe/Paris")).string("zone"))
    }

    @Test
    fun `the device's locale is the platform's as a locale tag, its variants lower-cased and its private use left out`() {
        assertEquals(mapOf("locale" to "en-US-posix"), onPlatform("locale: \$device.locale", locale = Locale.of("en", "US", "POSIX")))
        assertEquals(mapOf("locale" to "ja-JP"), onPlatform("locale: \$device.locale", locale = Locale.of("ja", "JP", "JP")))
    }

    @Test
    fun `the device's zone is UTC where the platform names its zone by no IANA name`() {
        for (platform in listOf("GMT+05:00", "UTC+3", "UT-01:30", "+02:00", "Z")) {
            assertEquals(mapOf("zone" to "UTC"), onPlatform("zone: \$device.zone", ZoneId.of(platform)), platform)
        }
        assertEquals(mapOf("zone" to "Etc/GMT+5"), onPlatform("zone: \$device.zone", ZoneId.of("Etc/GMT+5")), "an IANA name of an offset")
    }

    @Test
    fun `the device's region is its locale's, its week and hours the region's, the world's where it names none`() {
        fun conventions(locale: String) = withDevice(week, mapOf("locale" to locale)).root.toHost()
        fun week(first: Long, weekend: List<Long>, hours: Long, code: String) =
            mapOf("first" to first, "weekend" to weekend, "hours" to hours, "code" to code)
        assertEquals(week(7, listOf(6, 7), 12, "US"), conventions("en-US"))
        assertEquals(week(1, listOf(6, 7), 24, "DE"), conventions("de-DE"))
        assertEquals(week(6, listOf(5, 6), 12, "EG"), conventions("ar-EG"))
        assertEquals(week(6, listOf(5), 24, "IR"), conventions("fa-IR"))
        assertEquals(week(7, listOf(7), 12, "IN"), conventions("hi-IN"))
        assertEquals(week(7, listOf(6, 7), 12, "TW"), conventions("zh-Hant-TW"))
        assertEquals(week(1, listOf(6, 7), 24, "419"), conventions("es-419"))
        assertEquals(week(1, listOf(6, 7), 24, ""), conventions("fr"))
        assertEquals(week(7, listOf(6, 7), 12, "US"), onPlatform(week), "the platform's locale's, where the host answers none")
    }

    @Test
    fun `a host answers any setting itself, its region's code too, and the implementation answers the rest`() {
        val monday = withDevice(week, mapOf("locale" to "en-US", "region" to mapOf("firstDay" to 1)))
        assertEquals(mapOf("first" to 1L, "weekend" to listOf(6L, 7L), "hours" to 12L, "code" to "US"), monday.root.toHost())
        val israel = withDevice(week, mapOf("locale" to "en-US", "region" to mapOf("code" to "IL")))
        assertEquals(mapOf("first" to 7L, "weekend" to listOf(5L, 6L), "hours" to 24L, "code" to "IL"), israel.root.toHost())
        val refused =
            loadOne(
                "first: \$device.region.firstDay",
                standardLibrary = true,
                options = LoadOptions(constants = mapOf("device" to mapOf("region" to mapOf("firstDay" to 0)))),
            )
        assertEquals(listOf(ErrorCode.OUT_OF_RANGE), refused.codes())
    }

    @Test
    fun `a host's own time is an instant, the platform's own among them, and a quantity is refused at the contract`() {
        val evaluation = loadOne(soon, standardLibrary = true).assertClean()
        for (now in listOf(instant(1_700_000_000_000), Instant.ofEpochMilli(1_700_000_000_000))) {
            val ran = evaluation.runField("soon", mapOf("device" to mapOf("now" to now)))
            assertEquals(1_700_000_001_000L, assertIs<InstantValue>(ran.value).epochMillis, "$now")
        }
        val stamped = evaluation.runField("soon", mapOf("device" to mapOf("now" to evaluation.quantity(1_700_000_000L, "s"))))
        assertEquals(
            listOf("\$device.now: the host's answer does not satisfy `\$device` — 1700000000s is not an #instant"),
            stamped.errors.map { it.message },
        )
        assertIs<Bottom>(stamped.value, "the run's answer is the refusal, not a sum computed from it")
    }

    @Test
    fun `a host's time is read only where a run reads it, and once in a run`() {
        val evaluation = loadedClean("\$tick: #int\nnext: \$tick + 1\n$soon\nlate: \$device.now + 1h")
        var reads = 0
        val device = mapOf(
            "now" to Supplier {
                reads++
                instant(1_000)
            },
        )
        val run = Run(evaluation, mapOf("tick" to 1, "device" to device))
        assertEquals(0, reads, "making the run reads nothing")
        assertEquals(2L, run.evaluate(evaluation.formula("next")).value.toHost())
        assertEquals(0, reads, "nor does a formula that reads no time")
        val read = listOf("soon", "late").map { assertIs<InstantValue>(run.evaluate(evaluation.formula(it)).value).epochMillis }
        assertEquals(listOf(2_000L, 3_601_000L), read)
        assertEquals(1, reads, "and the time is read once in a run")
    }

    @Test
    fun `a run answers the time and nothing else`() {
        val evaluation = withDevice("zone: \$device.zone\n$soon", mapOf("zone" to "Europe/Paris"))
        val run = Run(evaluation, mapOf("device" to mapOf("now" to instant(0), "zone" to "Asia/Tokyo")))
        assertEquals(1_000L, assertIs<InstantValue>(run.evaluate(evaluation.formula("soon")).value).epochMillis)
        assertEquals("Europe/Paris", evaluation.string("zone"))
    }

    @Test
    fun `the time a host hands over at load is read at load`() {
        val evaluation = withDevice(soon, mapOf("now" to instant(1_000)))
        assertEquals(2_000L, assertIs<InstantValue>(evaluation.field("soon")).epochMillis)
    }

    @Test
    fun `a host's device at a run may be a treadle value, one fromHost made, or a struct another load gave`() {
        val evaluation = loadOne("t: \$device.now", standardLibrary = true).assertClean()
        val other = loadOne("c: { now: instant`1970-01-01T00:00:00Z` }", standardLibrary = true).assertClean()
        for (device in listOf(fromHost(mapOf("now" to Instant.EPOCH)), other.field("c"))) {
            assertEquals(0L, evaluation.runField("t", mapOf("device" to device)).value.toHost())
        }
    }

    @Test
    fun `a run's answer for the device that is no struct holds no time`() {
        val evaluation = loadOne("t: \$device.now", standardLibrary = true).assertClean()
        val ran = evaluation.runField("t", mapOf("device" to "noon"))
        assertIs<Bottom>(ran.value)
        assertEquals(
            listOf("\$device: the host's answer does not satisfy `\$device` — \"noon\" is not a struct"),
            ran.errors.map {
                it.message
            },
        )
    }
}
