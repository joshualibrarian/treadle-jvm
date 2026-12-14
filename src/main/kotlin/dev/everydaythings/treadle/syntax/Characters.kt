package dev.everydaythings.treadle.syntax

import java.text.Normalizer

/** Characters that resemble treadle's punctuation, each with the punctuation it resembles: a message names the resemblance, and nothing
 * else reads it (SPEC §2.1). */
internal val RESEMBLANCES: Map<Int, String> = mapOf(
    '：'.code to ":", '，'.code to ",", '、'.code to ",", '。'.code to ".", '．'.code to ".",
    '｛'.code to "{", '｝'.code to "}", '［'.code to "[", '］'.code to "]", '（'.code to "(", '）'.code to ")",
    '＃'.code to "#", '＊'.code to "*", '～'.code to "~", '〜'.code to "~", '＠'.code to "@", '！'.code to "!",
    '？'.code to "?", '｜'.code to "|", '＆'.code to "&", '％'.code to "%", '＋'.code to "+",
    '－'.code to "-", '−'.code to "-", '–'.code to "-", '—'.code to "-",
    '＝'.code to "=", '／'.code to "/", '＾'.code to "^", '＄'.code to "$", '＜'.code to "<", '＞'.code to ">",
    '｀'.code to "`", '…'.code to "...",
    '“'.code to "\"", '”'.code to "\"", '‘'.code to "\"", '’'.code to "\"", '＂'.code to "\"",
    '«'.code to "\"", '»'.code to "\"", '„'.code to "\"",
    '⋅'.code to "·", '∙'.code to "·", 'º'.code to "°", '˚'.code to "°",
)

/** Whether [point] falls in one of these code-point ranges, `[first, last, …]` in order. */
internal fun IntArray.coversPoint(point: Int): Boolean {
    var low = 0
    var high = size / 2 - 1
    while (low <= high) {
        val middle = (low + high) ushr 1
        when {
            point < this[2 * middle] -> high = middle - 1
            point > this[2 * middle + 1] -> low = middle + 1
            else -> return true
        }
    }
    return false
}

internal const val MIDDLE_DOT: Char = '·'

internal val BIDI_CONTROLS: Set<Int> = buildSet {
    (0x202A..0x202E).forEach { add(it) }
    (0x2066..0x2069).forEach { add(it) }
    add(0x061C)
    add(0x200E)
    add(0x200F)
}

internal const val BYTE_ORDER_MARK: String = "\uFEFF"

/** Treadle's own characters beyond the ASCII punctuation it uses: the superscripts of powers and units (SPEC §2.1). */
private val TREADLES_OWN: Set<Int> = SUPERSCRIPT_DIGITS.keys + SUPERSCRIPT_MINUS

/** Spaces, controls, surrogates, private use and invisible characters: no name holds them (SPEC §2.1). */
private val UNNAMEABLE: List<IntRange> = listOf(
    0x0000..0x001F, 0x007F..0x009F, 0x00A0..0x00A0, 0x00AD..0x00AD, 0x034F..0x034F, 0x061C..0x061C,
    0x115F..0x1160, 0x1680..0x1680, 0x17B4..0x17B5, 0x180B..0x180F, 0x2000..0x200F, 0x2028..0x202F,
    0x205F..0x206F, 0x3000..0x3000, 0x3164..0x3164, 0xD800..0xDFFF, 0xE000..0xF8FF, 0xFDD0..0xFDEF,
    0xFE00..0xFE0F, 0xFEFF..0xFEFF, 0xFFA0..0xFFA0, 0xFFF0..0xFFF8, 0x1BCA0..0x1BCA3, 0x1D173..0x1D17A,
    0xE0000..0xE0FFF, 0xF0000..0xFFFFD, 0x100000..0x10FFFD,
)

private val VARIATION_SELECTORS: List<IntRange> = listOf(0x180B..0x180D, 0x180F..0x180F, 0xFE00..0xFE0F, 0xE0100..0xE01EF)

/** The ASCII a name holds: letters, digits, and the punctuation the grammar does not use (SPEC §2.1). */
private fun isAsciiNameCharacter(char: Char): Boolean =
    char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_' || char == '\'' || char == '\\' || char == ';'

/** Whether a character may be part of a name: any that is not treadle's own (SPEC §2.1). */
private fun isNameCharacter(codePoint: Int): Boolean = if (codePoint < 0x80) {
    isAsciiNameCharacter(codePoint.toChar())
} else {
    codePoint !in TREADLES_OWN && UNNAMEABLE.none { codePoint in it } && (codePoint and 0xFFFE) != 0xFFFE
}

internal fun isNameStart(codePoint: Int): Boolean = codePoint !in '0'.code..'9'.code && isNameCharacter(codePoint)

/** Whether [text] is written bare as a key: one identifier, which names no value (SPEC §2.1, §2.3). */
internal fun isIdentifier(text: String): Boolean {
    if (text.isEmpty() || text == "_" || text in PREDECLARED_CONSTANTS) return false
    // Plain ASCII, the common case, read without decoding a code point.
    var ascii = true
    for (index in text.indices) {
        val char = text[index]
        if (char >= '\u0080') {
            ascii = false
            break
        }
        if (!isAsciiNameCharacter(char) || index == 0 && char in '0'..'9') return false
    }
    if (ascii) return true
    if (!isNameStart(text.codePointAt(0))) return false
    var index = Character.charCount(text.codePointAt(0))
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        if (!continuesName(codePoint)) return false
        index += Character.charCount(codePoint)
    }
    return true
}

/** A character no message prints raw, since it cannot be seen: a space other than U+0020, a control, an invisible one (SPEC §2.1). */
internal fun hasNoVisibleForm(codePoint: Int): Boolean = UNNAMEABLE.any { codePoint in it } || (codePoint and 0xFFFE) == 0xFFFE

/** A variation selector after a character of a name is part of it, so `❤️` is one name. */
internal fun continuesName(codePoint: Int): Boolean = isNameCharacter(codePoint) || VARIATION_SELECTORS.any { codePoint in it }

/** The space characters that are not whitespace, so a text may not hold them outside a string (SPEC §2.1). */
internal val OTHER_SPACES: Set<Int> = setOf(0x000B, 0x000C, 0x0085, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F) + (0x2000..0x200A)

/** Spaces SPEC §2.1 reads as whitespace, beside the line ends: every other space character is refused. */
private val READ_AS_SPACE: Set<Char> = setOf(' ', '\t', '\u00A0', '\u3000')

internal fun Char.isInlineSpace(): Boolean = this in READ_AS_SPACE

/** What the lexer skips between two tokens of a line: an inline space or a carriage return. */
internal fun Char.isSkippedSpace(): Boolean = isInlineSpace() || this == '\r'

/** A name as treadle reads it (SPEC §2.1): NFC, not NFKC, which would fold fullwidth letters; and `µ` read as `μ`. */
internal fun foldName(raw: String): String {
    val normalized = nfc(raw)
    return if (normalized.indexOf(MICRO_SIGN) < 0) normalized else normalized.replace(MICRO_SIGN, GREEK_MU)
}

/** [raw] in NFC, as a key and a fragment's name are read (SPEC §2.1, §2.7). */
internal fun nfc(raw: String): String =
    if (Normalizer.isNormalized(raw, Normalizer.Form.NFC)) raw else Normalizer.normalize(raw, Normalizer.Form.NFC)

private const val MICRO_SIGN = 'µ'
private const val GREEK_MU = 'μ'
