package dev.everydaythings.treadle

import dev.everydaythings.treadle.syntax.RESEMBLANCES
import dev.everydaythings.treadle.syntax.hasNoVisibleForm
import dev.everydaythings.treadle.syntax.isIdentifier
import java.math.BigInteger
import java.util.Locale

private const val QUOTED_CHARACTERS = 200

private val BACKTICK_RUN = Regex("`+")

/** Text a document wrote, as an error quotes it: its first [QUOTED_CHARACTERS] characters and `…` past that (SPEC §11). */
internal fun clipped(text: String): String = if (text.codePointCount(0, text.length) <= QUOTED_CHARACTERS) {
    text
} else {
    text.substring(0, text.offsetByCodePoints(0, QUOTED_CHARACTERS)) + "…"
}

/** A name or a piece of syntax as a message quotes it, clipped: `` `serves` ``, and text that holds a backtick in a longer fence. */
internal fun quoted(code: String): String {
    val text = clipped(code)
    val longestRun = BACKTICK_RUN.findAll(text).maxOfOrNull { it.value.length } ?: return "`$text`"
    val fence = "`".repeat(longestRun + 1)
    return "$fence $text $fence"
}

private val TAKES_AN = Regex("^#?[aeio]", RegexOption.IGNORE_CASE)

/** [text] with its article, as a message writes it: `an #int`, `a #number`, `a HashSet`. */
internal fun withArticle(text: String): String = (if (TAKES_AN.containsMatchIn(text)) "an " else "a ") + text

/** A count the author did not write, as a message writes it: `20,000`. */
internal fun grouped(count: Long): String = String.format(Locale.US, "%,d", count)

internal fun grouped(count: Int): String = grouped(count.toLong())

internal fun grouped(count: BigInteger): String = String.format(Locale.US, "%,d", count)

/** `1 argument`, `2 arguments`. */
internal fun counted(count: Long, one: String, many: String = "${one}s"): String = "${grouped(count)} ${if (count == 1L) one else many}"

internal fun counted(count: Int, one: String, many: String = "${one}s"): String = counted(count.toLong(), one, many)

/** [items] as a message lists them, `a, b, …`: at most [most], then `…`, standing for [more] too; else the last two joined by [last]. */
internal fun listed(
    items: Collection<String>,
    most: Int = MOST_KEYS,
    separator: String = ", ",
    more: Boolean = false,
    last: String = separator,
): String {
    val shown = items.take(most)
    if (more || items.size > most) return (shown + "…").joinToString(separator)
    return if (shown.size < 2) shown.joinToString(separator) else shown.dropLast(1).joinToString(separator) + last + shown.last()
}

/** The links of a chain as a message lists them, `a → b → c`: past six, the first five, `…` and the last. */
internal fun linksText(links: List<String>): String =
    (if (links.size > MOST_LINKS) links.take(MOST_LINKS - 1) + "…" + links.last() else links).joinToString(" → ")

private const val MOST_LINKS = 6

private const val MOST_KEYS = 6

/** How many arms a disjunction or parts a meet a message lists before `…`. */
internal const val MOST_ARMS = 4

/** A character by its code point, `U+FEFF`, as a message names one it cannot show. */
internal fun codePointName(codePoint: Int): String = "U+${hexDigits(codePoint)}"

/** What a message says of the first character of [text] that resembles treadle's punctuation, `` U+2212 `−` resembles `-`, and is not
 * it ``; null where none does. */
internal fun resemblance(text: String): String? {
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        val resembled = RESEMBLANCES[codePoint] ?: continue
        val shown = if (resembled == "`") "a backtick" else quoted(resembled)
        return "${codePointName(codePoint)} ${quoted(String(Character.toChars(codePoint)))} resembles $shown, and is not it"
    }
    return null
}

/** A code point in at least four uppercase hex digits, `FEFF`. */
private fun hexDigits(codePoint: Int): String = codePoint.toString(16).uppercase().padStart(4, '0')

/** `conflict`'s one hint, where writing `=` would replace the other value (SPEC §9). */
internal const val REPLACE_WITH_EDIT: String = "to replace the other value, write `=` instead of `:`"

/** What `conflict` says where its later value was handed over from an `=` entry, which is no edit there (SPEC §9). */
internal const val ONLY_WRITTEN_EDITS: String = "only an `=` the field's own chain writes is an edit"

/** Text a document wrote, as a message shows it: clipped, and a character no one can see by its code point, `\u{200B}`. */
internal fun writtenText(text: String): String = shownText(text) { _, _ -> null }

/** A string as treadle writes one, clipped unless [whole]: `\`, `"` and line ends escaped, a `$` before `{`, and what cannot be seen as `\u{…}`. */
internal fun stringText(text: String, whole: Boolean = false): String = "\"" + shownText(text, clip = !whole) { codePoint, next ->
    when {
        codePoint == '\\'.code -> "\\\\"
        codePoint == '"'.code -> "\\\""
        codePoint == '\n'.code -> "\\n"
        codePoint == '\t'.code -> "\\t"
        codePoint == '\r'.code -> "\\r"
        codePoint == '$'.code && next == '{' -> "\\$"
        else -> null
    }
} + "\""

/** A pattern as treadle writes one, clipped: `` pattern`a\`b` ``. */
internal fun patternText(source: String): String = taggedText("pattern", source)

/** A tagged literal as treadle writes one, clipped: a backtick and a `$` before `{` escaped, what cannot be seen as `\u{…}`. */
internal fun taggedText(tag: String, payload: String): String = "$tag`" + shownText(payload) { codePoint, next ->
    when {
        codePoint == '`'.code -> "\\`"
        codePoint == '$'.code && next == '{' -> "\\$"
        else -> null
    }
} + "`"

/** A source line as a code frame shows it, whole: each tab as four spaces, so a caret lines up, and what cannot be seen as `\u{…}`. */
internal fun framedText(line: String): String =
    shownText(line, clip = false) { codePoint, _ -> if (codePoint == '\t'.code) "    " else null }

/** [text], clipped where [clip], each code point as [escaped] writes it given the one after it, else itself or, unseen, `\u{…}`. */
private inline fun shownText(text: String, clip: Boolean = true, escaped: (codePoint: Int, next: Char?) -> String?): String = buildString {
    val clippedText = if (clip) clipped(text) else text
    var index = 0
    while (index < clippedText.length) {
        val codePoint = clippedText.codePointAt(index)
        index += Character.charCount(codePoint)
        val written = escaped(codePoint, clippedText.getOrNull(index))
        when {
            written != null -> append(written)
            hasNoVisibleForm(codePoint) -> append("\\u{").append(hexDigits(codePoint)).append('}')
            else -> appendCodePoint(codePoint)
        }
    }
}

/** A key as treadle writes one, clipped unless [whole]: bare where it is an identifier, else quoted, `"en-us"` (SPEC A.1). */
internal fun keyText(key: String, whole: Boolean = false): String = when {
    !isIdentifier(key) -> stringText(key, whole)
    whole -> key
    else -> clipped(key)
}

/** A field's name as a message names it, written as treadle writes it: `` `serves` ``, `` `"bake-time"` ``. */
internal fun quotedKey(key: String): String = quoted(keyText(key))

/** The field [key] of what is at [path], each key whole: `pancakes.serves`, `n."en-us"`. */
internal fun pathJoin(path: String, key: String): String = joined(path, keyText(key, whole = true))

/** The definition [name] at [path]: `#recipe`, `order.#note`. */
internal fun definitionPath(path: String, name: String): String = joined(path, "#" + keyText(name, whole = true))

/** The annotation [name] of what is at [path]: `#dessert.@name`. */
internal fun annotationPath(path: String, name: String): String = joined(path, "@" + keyText(name, whole = true))

/** The axis [name]: `~speed`. */
internal fun axisPath(name: String): String = "~" + keyText(name, whole = true)

/** The oracle [name]: `$site`. */
internal fun oraclePath(name: String): String = "$" + keyText(name, whole = true)

/** Item [index] of the list at [path]: `rack.rows[0]`. */
internal fun itemPath(path: String, index: Int): String = "$path[$index]"

/** The tail items of the list at [path]: `#recipe.tags[…]`. */
internal fun tailPath(path: String): String = "$path[…]"

/** What is at [below], a path written from what is at [path]: `steps[0]` continues without a dot. */
internal fun pathThen(path: String, below: String): String = when {
    below.isEmpty() -> path
    below.startsWith("[") -> path + below
    else -> joined(path, below)
}

private fun joined(path: String, segment: String): String = if (path.isEmpty()) segment else "$path.$segment"
