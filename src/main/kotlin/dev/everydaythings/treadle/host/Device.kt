package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** The one oracle every implementation answers itself (SPEC §10.5). */
internal const val DEVICE = "device"

/** The device's settings, the platform's laid under a host's own; its region's code follows the locale it answers, and the
 * region's conventions its code (SPEC §10.5). */
internal fun deviceAtLoad(host: Value?): Value = laidOver(host, own = setOf("region")) { hostFields ->
    val locale by lazy { (hostFields["locale"]?.thunk?.force() as? StringValue)?.value ?: platformLocale() }
    mapOf(
        "zone" to Thunk.lazy { StringValue(platformZone()) },
        "locale" to Thunk.lazy { StringValue(platformLocale()) },
        "region" to Thunk.lazy { regionOver(hostFields["region"]?.thunk?.force()) { locale } },
    )
}

/** The device's region, the host's parts laid over its code's conventions (SPEC §10.5). */
private fun regionOver(host: Value?, locale: () -> String): Value = laidOver(host) { hostFields ->
    val code by lazy { (hostFields["code"]?.thunk?.force() as? StringValue)?.value ?: regionOf(locale()) }
    val conventions by lazy { conventionsOf(code) }
    mapOf(
        "code" to Thunk.lazy { StringValue(code) },
        "firstDay" to Thunk.lazy { NumberValue.integer(conventions.firstDay) },
        "weekend" to Thunk.lazy { ListValue(conventions.weekend.map { Thunk.of(NumberValue.integer(it)) }) },
        "hours" to Thunk.lazy { NumberValue.integer(conventions.hours) },
    )
}

/** The device's time, read from the platform's clock when a run first asks, a host's own laid over it (SPEC §10.5). */
internal fun deviceAtRun(host: Value?): Value = laidOver(host) { mapOf("now" to Thunk.lazy { InstantValue(System.currentTimeMillis()) }) }

/** What [answer] gives a struct's fields, the host's laid over them but those [own], which [answer] lays itself; a host's answer that
 * is no struct, as it is, for its contract to refuse. */
private fun laidOver(host: Value?, own: Set<String> = emptySet(), answer: (hostFields: Map<String, Binding>) -> Map<String, Thunk>): Value {
    if (host != null && host !is StructValue) return host
    val hostFields = host?.fields.orEmpty()
    val fields = LinkedHashMap<String, Binding>()
    for ((key, thunk) in answer(hostFields)) fields[key] = Binding(thunk)
    for ((key, binding) in hostFields) if (key !in own) fields[key] = binding
    return StructValue(fields, role = Role.CLAIM)
}

/** The platform's zone by its IANA name, or "UTC" where it names it by no IANA name, as by an offset alone (SPEC §10.5). */
private fun platformZone(): String {
    val zone = ZoneId.systemDefault()
    return if (zone is ZoneOffset || OFFSET_ZONE.matches(zone.id)) "UTC" else zone.id
}

/** A zone java.time names by an offset from UTC, GMT or UT: `GMT+05:00`, `UTC-03:00`. */
private val OFFSET_ZONE = Regex("(?:UTC|GMT|UT)[+-].*")

/** The platform's locale as a `#localeTag`: its language, script and region, and its variants where well-formed, lower-cased, with no
 * extension or private use; "und" where it gives no language (SPEC §10.5). */
private fun platformLocale(): String {
    val locale = Locale.getDefault(Locale.Category.FORMAT)
    val language = locale.language.takeIf(LANGUAGE::matches) ?: "und"
    val variants = locale.variant.lowercase(Locale.ROOT).split('_', '-').filter(VARIANT::matches)
    return (listOf(language, locale.script, locale.country.takeIf(REGION::matches).orEmpty()) + variants).filter { it.isNotEmpty() }
        .joinToString("-")
}

private val LANGUAGE = Regex("[a-z]{2,3}")

private val VARIANT = Regex("[a-z0-9]{5,8}|[0-9][a-z0-9]{3}")

private class Conventions(val firstDay: Long, val weekend: List<Long>, val hours: Long)

/** A locale's region: the first subtag past its language that is two letters or three digits, or "" (SPEC §10.5). */
private fun regionOf(locale: String): String = locale.split('-').drop(1).firstOrNull(REGION::matches)?.uppercase(Locale.ROOT).orEmpty()

/** A region's week and hours, as CLDR 48 records them, or the world's (SPEC §10.5). */
private fun conventionsOf(region: String): Conventions =
    Conventions(FIRST_DAY[region] ?: 1, WEEKEND[region] ?: listOf(6, 7), if (region in TWELVE_HOURS) 12 else 24)

private val REGION = Regex("[A-Za-z]{2}|[0-9]{3}")

private fun <T> byRegion(table: Map<String, String>, read: (String) -> T): Map<String, T> =
    table.entries.flatMap { (key, regions) -> regions.split(' ').map { it to read(key) } }.toMap()

/** CLDR 48's week data, where a region's is not the world's: Monday first, a Saturday and Sunday weekend. */
private val FIRST_DAY = byRegion(
    mapOf(
        "5" to "MV",
        "6" to "AF BH DJ DZ EG IQ IR JO KW LY OM QA SD SY",
        "7" to
            "AG AS BD BR BS BT BW BZ CA CO DM DO ET GT GU HK HN ID IL IN IS JM JP KE KH KR LA MH MM MO MT MX MZ NI NP PA PE PH PK PR PT" +
            " PY SA SG SV TH TT TW UM US VE VI WS YE ZA ZW",
    ),
    String::toLong,
)
private val WEEKEND = byRegion(
    mapOf("5" to "IR", "7" to "IN UG", "4 5" to "AF", "5 6" to "BH DZ EG IL IQ JO KW LY OM QA SA SD SY YE"),
) { key -> key.split(' ').map(String::toLong) }

/** The regions whose preferred hour cycle, in CLDR 48's time data, is 12 hours. */
private val TWELVE_HOURS = listOf(
    "AE AG AL AR AS AU BB BD BH BM BN BO BS BT CA CL CO CR CU CY DJ DM DO DZ EC EG EH ER ET FJ FM GD GH GM GR GT GU GY HK HN IN IQ JM JO",
    "KH KI KN KP KR KW KY LB LC LR LS LY MH MO MP MR MW MX MY NA NI NZ OM PA PE PG PH PK PR PS PW PY QA SA SB SD SG SL SO SS SV SY SZ",
    "TC TD TN TO TT TW UM US UY VC VE VG VI VU WS YE ZM",
).flatMap { it.split(' ') }.toSet()
