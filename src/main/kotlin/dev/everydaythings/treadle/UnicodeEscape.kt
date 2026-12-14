package dev.everydaythings.treadle

/** The payload of a `\u` escape from [from], just past the `u`: `\uXXXX`, or `\u{X…}` with one to six digits. */
private fun scanUnicodeEscape(text: CharSequence, from: Int, until: Int): UnicodeEscape {
    // ASCII hex only: Character.digit reads other scripts' digits, and parsing would accept a sign.
    fun isHex(index: Int) = index < until && text[index].let { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    if (from < until && text[from] == '{') {
        var position = from + 1
        // Stops at the first non-hex, so an unclosed `\u{41` never reaches a later `}`.
        while (isHex(position) && position - (from + 1) < 7) position++
        val digits = text.subSequence(from + 1, position).toString()
        if (digits.isEmpty() || digits.length > 6 || position >= until || text[position] != '}') {
            return UnicodeEscape.Bad("`\\u{…}` takes 1 to 6 hex digits and a closing `}`", position)
        }
        val codePoint = digits.toInt(16)
        if (codePoint > Character.MAX_CODE_POINT) {
            return UnicodeEscape.Bad("`\\u{$digits}` is past U+10FFFF, the last code point", position + 1)
        }
        return UnicodeEscape.Ok(codePoint, position + 1)
    }
    var position = from
    while (isHex(position) && position - from < 4) position++
    if (position - from < 4) return UnicodeEscape.Bad("`\\u` takes four hex digits — or write `\\u{…}`", position)
    return UnicodeEscape.Ok(text.subSequence(from, position).toString().toInt(16), position)
}

/** A `\u` escape's code point (SPEC §2.5, §8.2): two `\uXXXX` may pair surrogates; a lone one is refused. */
internal fun scanCodePointEscape(text: CharSequence, from: Int, until: Int = text.length): UnicodeEscape {
    val braced = from < until && text[from] == '{'
    val escape = scanUnicodeEscape(text, from, until)
    if (escape !is UnicodeEscape.Ok || escape.codePoint !in 0xD800..0xDFFF) return escape
    val unit = escape.codePoint
    val end = escape.end
    if (!braced && unit <= 0xDBFF && end + 2 < until && text[end] == '\\' && text[end + 1] == 'u' && text[end + 2] != '{') {
        val low = scanUnicodeEscape(text, end + 2, until)
        if (low is UnicodeEscape.Ok && low.codePoint in 0xDC00..0xDFFF) {
            return UnicodeEscape.Ok(Character.toCodePoint(unit.toChar(), low.codePoint.toChar()), low.end)
        }
    }
    return UnicodeEscape.Bad(
        "${codePointName(unit)} is half of a surrogate pair — write the character, or `\\u{…}` with its whole code point",
        end,
    )
}

internal sealed interface UnicodeEscape {
    val end: Int

    class Ok(val codePoint: Int, override val end: Int) : UnicodeEscape
    class Bad(val problem: String, override val end: Int) : UnicodeEscape
}
