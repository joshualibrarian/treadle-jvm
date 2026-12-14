package dev.everydaythings.treadle

import dev.everydaythings.treadle.syntax.coversPoint

private const val ZERO_WIDTH_JOINER = 0x200D
private val EMOJI_MODIFIERS = 0x1F3FB..0x1F3FF

/** [text]'s monospace columns (UAX #11): two for a wide character, none for a mark, a format character or a joined emoji, else one. */
internal fun displayWidth(text: String): Int {
    var columns = 0
    var joined = false
    var at = 0
    while (at < text.length) {
        val point = text.codePointAt(at)
        if (!joined && point !in EMOJI_MODIFIERS) {
            columns += when {
                TWO_COLUMNS.coversPoint(point) -> 2
                NO_COLUMNS.coversPoint(point) -> 0
                else -> 1
            }
        }
        joined = point == ZERO_WIDTH_JOINER
        at += Character.charCount(point)
    }
    return columns
}
