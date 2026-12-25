package dev.everydaythings.treadle.eval

private val COLOR_PAYLOAD = Regex("#(?:[0-9A-Fa-f]{3,4}|[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")

/** What a message says to write in place of text that is no colour. */
internal const val COLOR_HINT: String = "write `#` and three, four, six or eight hex digits: `#f28c00`, or `#f28c0080` with alpha"

/** A colour's payload read as SPEC §8.4 reads it: its canonical text, or null where it is no colour. */
internal fun canonicalColor(payload: String): String? {
    if (!COLOR_PAYLOAD.matches(payload)) return null
    val digits = payload.substring(1).lowercase()
    val full = if (digits.length <= 4) digits.map { "$it$it" }.joinToString("") else digits
    return "#" + if (full.length == 8 && full.endsWith("ff")) full.take(6) else full
}
