package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.taggedText
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset

/** SPEC §8.3's `instant_payload`, read strictly but for the fraction's length, which is refused with its own reason. */
private val INSTANT_PAYLOAD = Regex(
    """(\d{4}|[+-]\d{6})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|([+-])(\d{2}):(\d{2}))""",
)

/** An instant's payload as read (SPEC §8.3): the moment it names, or why it names none. */
internal sealed interface InstantReading {
    /** POSIX milliseconds, leap-lossy; null for a real moment past what a millisecond count holds. */
    class Read(val epochMillis: Long?) : InstantReading

    class Refused(val why: String) : InstantReading
}

/** [payload] read strictly, every field checked before java.time sees it: a lenient reader would make one document mean two moments. */
internal fun readInstant(payload: String): InstantReading {
    val parts = INSTANT_PAYLOAD.matchEntire(payload)?.groupValues
        ?: return InstantReading.Refused(
            "${taggedText("instant", payload)} is not an instant — " +
                "write a date, a time and an offset: `2000-01-01T00:00:00Z`, or `+05:30` for the `Z`",
        )
    val yearText = parts[1]
    val monthText = parts[2]
    val dayText = parts[3]
    val hourText = parts[4]
    val minuteText = parts[5]
    val secondText = parts[6]
    val fraction = parts[7]
    if (yearText == "-000000") return InstantReading.Refused("${taggedText("instant", payload)} has no year `-000000` — write `0000`")
    val year = yearText.toInt()
    val month = monthText.toInt()
    val day = dayText.toInt()
    if (month !in 1..12 || day !in 1..YearMonth.of(year, month).lengthOfMonth()) {
        return InstantReading.Refused("${quoted("$yearText-$monthText-$dayText")} is not a date")
    }
    val hour = hourText.toInt()
    val minute = minuteText.toInt()
    val second = secondText.toInt()
    if (hour > 23 || minute > 59 || second > 59) {
        val time = quoted("$hourText:$minuteText:$secondText")
        return InstantReading.Refused("$time is not a time of day — the last second of a day is `23:59:59`")
    }
    if (fraction.length > 3) {
        return InstantReading.Refused("${quoted(".$fraction")} is finer than a millisecond — write at most three digits")
    }
    val millis = fraction.padEnd(3, '0').toInt()
    val offsetSeconds = if (parts[8] == "Z") {
        0
    } else {
        val offsetHours = parts[10].toInt()
        val offsetMinutes = parts[11].toInt()
        if (offsetHours > 23 || offsetMinutes > 59) {
            return InstantReading.Refused("${quoted("${parts[9]}${parts[10]}:${parts[11]}")} is not an offset — an offset runs to `±23:59`")
        }
        (if (parts[9] == "-") -1 else 1) * (offsetHours * 3600 + offsetMinutes * 60)
    }
    return InstantReading.Read(
        try {
            // By hand: an offset runs to ±23:59 (SPEC §8.3), and java.time's ZoneOffset stops at ±18:00.
            LocalDateTime.of(year, month, day, hour, minute, second)
                .toEpochSecond(ZoneOffset.UTC)
                .let { Math.subtractExact(it, offsetSeconds.toLong()) }
                .let { Math.addExact(Math.multiplyExact(it, 1000L), millis.toLong()) }
        } catch (_: DateTimeException) {
            null
        } catch (_: ArithmeticException) {
            // A real moment, past the millisecond count's range.
            null
        },
    )
}
