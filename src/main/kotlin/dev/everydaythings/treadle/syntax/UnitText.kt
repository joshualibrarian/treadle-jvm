package dev.everydaythings.treadle.syntax

/** Names to powers as a unit's text writes them (SPEC §6.2): `km/h`, `m²`, `kg·m/s²`, `s⁻¹`; no power is zero. */
internal fun powersText(terms: List<Pair<String, Int>>): String {
    fun term(name: String, power: Int) = name + if (power == 1) "" else superscript(power)
    val above = terms.filter { it.second > 0 }
    val below = terms.filter { it.second < 0 }
    if (above.isEmpty() || below.isEmpty()) return terms.joinToString("·") { (name, power) -> term(name, power) }
    return above.joinToString("·") { (name, power) -> term(name, power) } + "/" +
        below.joinToString("·") { (name, power) -> term(name, -power) }
}

/** `-12` as `⁻¹²`. */
private fun superscript(power: Int): String =
    power.toString().map { if (it == '-') '⁻' else SUPERSCRIPT_DIGIT_TEXT[it - '0'] }.joinToString("")

private const val SUPERSCRIPT_DIGIT_TEXT = "⁰¹²³⁴⁵⁶⁷⁸⁹"

/** Each superscript digit's code point, to the digit it writes. */
internal val SUPERSCRIPT_DIGITS: Map<Int, Int> =
    SUPERSCRIPT_DIGIT_TEXT.withIndex().associate { (digit, character) -> character.code to digit }

internal const val SUPERSCRIPT_MINUS: Int = '⁻'.code
