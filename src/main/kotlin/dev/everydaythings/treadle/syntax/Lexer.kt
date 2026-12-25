package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.UnicodeEscape
import dev.everydaythings.treadle.codePointName
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.scanCodePointEscape
import dev.everydaythings.treadle.writtenText

/** What a lexer read and said: its [tokens], ending in [TokenKind.END], and its errors, each kind apart. */
internal class Lexed(
    val tokens: List<Token>,
    /** What it refused, each the error of the entry it falls in (SPEC §12.2). */
    val refused: Set<TreadleError>,
    /** What a `//` comment refused, which is no entry's text (SPEC §12.2). */
    val inComments: Set<TreadleError>,
) {
    /** Every error it said, in the order of their places. */
    val errors: List<TreadleError> get() = (refused + inComments).sortedBy { it.span.start }
}

/** Source text to tokens, by code point; every error recovers, since an editor lexes half-typed text (SPEC §2.1). */
internal class Lexer(
    private val fragment: Fragment,
    /** Lexing `[from, until)` in place keeps an interpolation's tokens at their offsets in the whole file. */
    from: Int = 0,
    private val until: Int = fragment.source.length,
    private val interpolationEnds: InterpolationEnds = InterpolationEnds(),
) {
    private val source: String = fragment.source
    private var position = from
    private val tokens = arrayListOf<Token>()
    private val refused = linkedSetOf<TreadleError>()
    private val inComments = linkedSetOf<TreadleError>()

    /** The text's tokens and what lexing them said. */
    fun lex(): Lexed {
        // A byte-order mark is ignored only at the very start (SPEC §2.1).
        if (position == 0 && source.startsWith(BYTE_ORDER_MARK)) position++
        while (true) {
            skipWhitespace()
            if (position >= until) break
            token()
        }
        // A trailing newline emits no token: `a: 1\n` is one field.
        while (tokens.lastOrNull()?.kind == TokenKind.NEWLINE) tokens.removeAt(tokens.lastIndex)
        tokens.add(Token(TokenKind.END, span(until, until), ""))
        return Lexed(tokens, refused, inComments)
    }

    private fun token() {
        val codePoint = source.codePointAt(position)
        when {
            codePoint == '\n'.code -> lineBreak()
            source.startsWith("//", position) -> comment()
            source.startsWith("\"\"\"", position) -> multilineString()
            codePoint == '"'.code -> string()
            codePoint in '0'.code..'9'.code -> number()
            // The parser checks a superscript follows its base; a unit reads its own (SPEC §5.3).
            codePoint in SUPERSCRIPT_DIGITS || codePoint == SUPERSCRIPT_MINUS -> superscript()
            codePoint == '`'.code -> untaggedLiteral()
            isNameStart(codePoint) -> nameOrTagged()
            else -> punctuation(codePoint)
        }
    }

    private fun skipWhitespace() {
        while (position < until && source[position].isSkippedSpace()) position++
    }

    /** Consecutive line breaks are one token, the first: blank lines are formatting. */
    private fun lineBreak() {
        val start = position
        while (position < until && (source[position] == '\n' || source[position] == '\r' || source[position].isInlineSpace())) position++
        if (tokens.isNotEmpty() && tokens.last().kind != TokenKind.NEWLINE) {
            tokens.add(Token(TokenKind.NEWLINE, span(start, start + 1), "\n"))
        }
    }

    /** `///` is a doc comment token, its entry's text; `//` is trivia of no entry; `////` is a doc comment whose body starts with `/`. */
    private fun comment() {
        val start = position
        val isDoc = source.startsWith("///", position)
        while (position < until && source[position] != '\n') {
            // A comment is outside a string, so a bidi control in one is refused: it could hide the code after it.
            val codePoint = source.codePointAt(position)
            if (codePoint in BIDI_CONTROLS) reportBidiControl(codePoint, span(position, position + 1), if (isDoc) refused else inComments)
            position += Character.charCount(codePoint)
        }
        if (isDoc) emit(TokenKind.DOC_COMMENT, start)
    }

    /** A name as written; a `·` in it is a name's (Catalan's `col·lecció`), though in a unit it joins two names. */
    private fun name(): String {
        val start = position
        while (position < until) {
            val codePoint = source.codePointAt(position)
            if (!(if (position == start) isNameStart(codePoint) else continuesName(codePoint))) break
            position += Character.charCount(codePoint)
        }
        return source.substring(start, position)
    }

    /** A name, or a tag when a backtick is glued to it (SPEC §8.1). */
    private fun nameOrTagged() {
        val start = position
        val name = foldName(name())
        if (position < until && source[position] == '`') {
            taggedLiteral(start, name)
        } else {
            emit(TokenKind.NAME, start, text = name)
        }
    }

    private fun taggedLiteral(start: Int, tag: String) {
        val tagSpan = span(start, position)
        emit(TokenKind.TAGGED, start, TokenValue.Tagged(tag, tagSpan, payload(start)))
    }

    /** A backtick with no tag has no parser (SPEC §8.1): reported, and its payload read as a tagged one's, so lexing recovers. */
    private fun untaggedLiteral() {
        val start = position
        val refusal = TreadleError(
            ErrorCode.UNEXPECTED_CHARACTER,
            "this payload has no tag — write ${listed(CORE_TAGS.map { quoted("$it`…`") }, last = " or ")}",
            span(start, start + 1),
        )
        refused.add(refusal)
        payload(start)
        tokens.add(Token(TokenKind.REFUSED, span(start, position), null, TokenValue.Refused(refusal)))
    }

    /** The payload opened at [position]: raw but for `` \` ``, `\${` and `${…}`, and it may span lines (SPEC §8.1). */
    private fun payload(start: Int): List<Segment> {
        position++
        val payload = SegmentsBuilder()
        var closed = false
        while (position < until) {
            val char = source[position]
            if (char == '`') {
                position++
                closed = true
                break
            }
            when {
                // A `\r` before a line's `\n` is the line end's, not the payload's (SPEC §2.1).
                char == '\r' && position + 1 < until && source[position + 1] == '\n' -> position++
                char == '\\' -> payload.append(taggedEscape())
                char == '$' && position + 1 < until && source[position + 1] == '{' -> {
                    // An unclosed `${` ends the payload, already reported as unterminated, interpolating nothing.
                    payload.interpolation(interpolation() ?: return payload.uninterpolated())
                }
                else -> {
                    payload.append(char)
                    position++
                }
            }
        }
        if (!closed) refuse(ErrorCode.UNTERMINATED_STRING, span(start, position), "this tagged literal is never closed")
        return payload.finish()
    }

    /** In a payload only `` \` `` and `\${` escape; any other backslash is the payload's, for the tag's parser. */
    private fun taggedEscape(): String {
        if (position + 1 < until && source[position + 1] == '`') {
            position += 2
            return "`"
        }
        if (position + 2 < until && source[position + 1] == '$' && source[position + 2] == '{') {
            position += 3
            return "\${"
        }
        position++
        return "\\"
    }

    private fun number() {
        val start = position
        var misplaced = digits()
        var isInteger = true
        // "1.x" selects a member of 1: only a digit after the dot makes a float.
        if (position + 1 < until && source[position] == '.' && source[position + 1] in '0'..'9') {
            position++
            val inFraction = digits()
            misplaced = misplaced ?: inFraction
            isInteger = false
        }
        val written = source.substring(start, position)
        val digitsEnd = position
        val unseparated = written.replace("_", "")
        // An integer stays digits: the evaluator judges it against the number budget before building it.
        val number = if (isInteger) TokenValue.IntegerDigits.of(unseparated) else TokenValue.FloatNumber(unseparated.toDouble())
        // Refused here, at the literal, or "1e6" would be the number 1 in the unit "e6"; a unit after it is the parser's (SPEC §2.5).
        skipRefusedNotation(start, written)
        emit(TokenKind.NUMBER, start, number)
        if (misplaced != null) {
            // What follows the digits, a refused notation, is kept in what to write.
            val fixed = separated(written) + source.substring(digitsEnd, position)
            refuse(ErrorCode.SYNTAX, span(misplaced, misplaced + 1), "a `_` may appear only between two digits — write ${quoted(fixed)}")
        }
    }

    /** Digits with `_` between them, never leading, trailing or doubled; where the first `_` that is not, if one is. */
    private fun digits(): Int? {
        var lastWasSeparator = false
        var any = false
        var misplaced: Int? = null
        while (position < until) {
            val char = source[position]
            when {
                char in '0'..'9' -> {
                    any = true
                    lastWasSeparator = false
                    position++
                }
                char == '_' -> {
                    if (lastWasSeparator || !any) misplaced = misplaced ?: position
                    lastWasSeparator = true
                    position++
                }
                else -> break
            }
        }
        return misplaced ?: (position - 1).takeIf { lastWasSeparator }
    }

    /** A number as [written], each run of `_` made one and a `_` beside an end or the point dropped. */
    private fun separated(written: String): String =
        written.split('.').joinToString(".") { part -> part.replace(Regex("_+"), "_").trim('_') }

    /** Reports and skips an exponent or a radix after [written] (SPEC §2.5); `0bit` and `0oz` stay quantities. */
    private fun skipRefusedNotation(start: Int, written: String) {
        fun charAt(index: Int): Char = if (index < until) source[index] else '\u0000'
        val next = charAt(position)
        val signed = charAt(position + 1) == '+' || charAt(position + 1) == '-'
        if ((next == 'e' || next == 'E') && charAt(position + if (signed) 2 else 1) in '0'..'9') {
            position += if (signed) 2 else 1
            while (charAt(position) in '0'..'9') position++
            val notation = source.substring(start, position)
            refuse(
                ErrorCode.SYNTAX,
                span(start, position),
                "${quoted(notation)} is exponent notation — write the number out in full",
            )
            skipNameCharacters()
            return
        }
        if (written != "0") return
        val radix = when (next) {
            'x', 'X' -> "hexadecimal"
            'b', 'B' -> if (charAt(position + 1) in '0'..'1') "binary" else return
            'o', 'O' -> if (charAt(position + 1) in '0'..'7') "octal" else return
            else -> return
        }
        // The radix letter starts a name, so that name is the rest of the notation.
        skipNameCharacters()
        refuse(
            ErrorCode.SYNTAX,
            span(start, position),
            "${quoted(source.substring(start, position))} is $radix notation — write the number in decimal",
        )
    }

    /** Steps over the name characters glued to a refused notation, up to a `·`, which would join a unit's names. */
    private fun skipNameCharacters() {
        while (position < until) {
            val codePoint = source.codePointAt(position)
            if (codePoint == MIDDLE_DOT.code || !continuesName(codePoint)) return
            position += Character.charCount(codePoint)
        }
    }

    /** A power in superscript, as in `x²`, or in a unit, `m²`. */
    private fun superscript() {
        val start = position
        val power = superscriptDigits()
        if (power.digits.isEmpty()) {
            refuse(ErrorCode.SYNTAX, span(start, position), "`⁻` has no superscript digit after it — write a power as `10⁻³`")
            return
        }
        emit(TokenKind.SUPERSCRIPT, start, power)
    }

    /** The superscript digits here as plain ones, and whether a `⁻` led them. */
    private fun superscriptDigits(): TokenValue.Superscript {
        val negative = position < until && source.codePointAt(position) == SUPERSCRIPT_MINUS
        if (negative) position++
        val digits = StringBuilder()
        while (position < until) {
            digits.append(SUPERSCRIPT_DIGITS[source.codePointAt(position)] ?: break)
            position++
        }
        return TokenValue.Superscript(negative, digits.toString())
    }

    private fun string() {
        val start = position
        position++
        val text = SegmentsBuilder()
        var endsInBackslash = false
        while (true) {
            if (position >= until || source[position] == '\n') {
                refuse(
                    ErrorCode.UNTERMINATED_STRING,
                    span(start, position),
                    "this string is not closed on its line" + if (endsInBackslash) " — the `\\` at its end escapes nothing" else "",
                )
                break
            }
            val char = source[position]
            if (char == '"') {
                position++
                break
            }
            if (char == '\\') {
                endsInBackslash = !escape(text)
            } else if (char == '$' && position + 1 < until && source[position + 1] == '{') {
                // An unclosed `${` leaves the string an unterminated one, interpolating nothing, so its refusal is the first.
                text.interpolation(interpolation() ?: return emit(TokenKind.STRING, start, TokenValue.Text(text.uninterpolated())))
            } else {
                text.append(char)
                position++
            }
        }
        emit(TokenKind.STRING, start, TokenValue.Text(text.finish()))
    }

    /** An escape; false for a backslash at a line's end, which escapes nothing, and the string ends there unclosed (SPEC §2.5). */
    private fun escape(text: SegmentsBuilder): Boolean {
        val start = position
        position++
        if (position >= until || source[position] == '\n' || source.startsWith("\r\n", position)) return false
        when (val char = source[position]) {
            'n' -> text.append('\n')
            't' -> text.append('\t')
            'r' -> text.append('\r')
            'b' -> text.append('\b')
            'f' -> text.append('\u000C')
            '"', '\\', '$', '/' -> text.append(char)
            'u' -> {
                unicodeEscape(text, start)
                return true
            }
            else -> {
                val codePoint = source.codePointAt(position)
                val escaped = String(Character.toChars(codePoint))
                // A character no one can see is named by its code point, beside the `\` before it (SPEC §2.1).
                val written = when {
                    hasNoVisibleForm(codePoint) -> "`\\` before ${codePointName(codePoint)}"
                    else -> quoted(writtenText("\\$escaped"))
                }
                refuse(
                    ErrorCode.BAD_ESCAPE,
                    span(start, position + escaped.length),
                    "$written is not an escape — write `\\\\` for a backslash",
                )
                text.append(escaped)
                position += escaped.length - 1
            }
        }
        position++
        return true
    }

    /** `\uXXXX` and `\u{X…}`, scanned as a pattern scans them ([scanCodePointEscape]). */
    private fun unicodeEscape(text: SegmentsBuilder, start: Int) {
        val escape = scanCodePointEscape(source, position + 1, until)
        position = escape.end
        when (escape) {
            is UnicodeEscape.Bad -> refuse(ErrorCode.BAD_ESCAPE, span(start, position), escape.problem)
            is UnicodeEscape.Ok -> text.appendCodePoint(escape.codePoint)
        }
    }

    /** `${…}`, which closes on its line (SPEC §2.5); null when it does not, with [position] at the line's end. */
    private fun interpolation(): Segment.Interpolation? {
        val open = position
        interpolationEnds.closerOf(open)?.let { closer ->
            position = closer + 1
            return Segment.Interpolation(span(open + 2, closer))
        }
        position += 2
        if (!skipToInterpolationEnd(open)) {
            if (position > open && position < until && source[position] == '\n' && source[position - 1] == '\r') position--
            refuse(
                ErrorCode.UNTERMINATED_STRING,
                span(open, position),
                "this `\${` is not closed on its line — an interpolation ends on the line it begins",
            )
            return null
        }
        position++
        return Segment.Interpolation(span(open + 2, position - 1))
    }

    /** Advances to the `}` closing the interpolation at [open], keeping where each inside it closes; whether it closes on its line. */
    private fun skipToInterpolationEnd(open: Int): Boolean {
        val awaiting = ArrayDeque<Awaited>().apply { add(Awaited('}', open)) }
        while (position < until && source[position] != '\n') {
            val level = awaiting.last()
            val char = source[position]
            val next = if (position + 1 < until) source[position + 1] else '\u0000'
            when {
                level.closer == '}' -> {
                    when {
                        char == '}' && level.braces == 0 -> {
                            awaiting.removeLast()
                            interpolationEnds.record(level.opensAt, position)
                            if (awaiting.isEmpty()) return true
                        }
                        char == '"' || char == '`' -> awaiting.add(Awaited(char))
                        char == '{' -> level.braces++
                        char == '}' -> level.braces--
                    }
                    position++
                }
                char == level.closer -> {
                    awaiting.removeLast()
                    position++
                }
                char == '$' && next == '{' -> {
                    awaiting.add(Awaited('}', position))
                    position += 2
                }
                else -> {
                    val escapes = char == '\\' && position + 1 < until && next != '\n' &&
                        (level.closer == '"' || next == level.closer || next == '$')
                    position += if (escapes) 2 else 1
                }
            }
        }
        return false
    }

    /** What closes one level of an interpolation's text: its `}`, or the quote or backtick that closes a string or payload. */
    private class Awaited(val closer: Char, val opensAt: Int = -1, var braces: Int = 0)

    /** `"""…"""`, raw (SPEC §2.5). */
    private fun multilineString() {
        val start = position
        position += 3
        val bodyStart = position
        val close = source.indexOf("\"\"\"", position).takeIf { it in 0 until until }
        if (close == null) {
            refuse(ErrorCode.UNTERMINATED_STRING, span(start, until), "this `\"\"\"` is never closed")
            position = until
            emit(TokenKind.MULTILINE_STRING, start, TokenValue.Text(listOf(Segment.Literal(source.substring(bodyStart, until)))))
            return
        }
        position = close + 3
        val text = stripMargin(source.substring(bodyStart, close).replace("\r\n", "\n"))
        emit(TokenKind.MULTILINE_STRING, start, TokenValue.Text(listOf(Segment.Literal(text))))
    }

    private fun punctuation(codePoint: Int) {
        val start = position
        val punctuation = TokenKind.PUNCTUATION.firstOrNull { (text) -> source.startsWith(text, position) }
        if (punctuation != null) {
            val (text, kind) = punctuation
            position += text.length
            emit(kind, start)
            return
        }
        position += Character.charCount(codePoint)
        val span = span(start, position)
        if (codePoint in BIDI_CONTROLS) {
            reportBidiControl(codePoint, span, refused)
        } else {
            refuse(ErrorCode.UNEXPECTED_CHARACTER, span, meaningless(codePoint))
        }
    }

    /** Why [codePoint], which no name holds, has no meaning where it is, and what to write instead where that is known (SPEC §2.1). */
    private fun meaningless(codePoint: Int): String = when {
        codePoint in OTHER_SPACES -> "${codePointName(codePoint)} is a space treadle does not read — write a plain space"
        codePoint == BYTE_ORDER_MARK.codePointAt(0) -> "U+FEFF has a meaning only at the start of a text — delete it"
        hasNoVisibleForm(codePoint) -> "${codePointName(codePoint)} has no meaning here — delete it"
        else -> "${character(codePoint)} has no meaning here"
    }

    private fun reportBidiControl(codePoint: Int, span: Span, to: MutableSet<TreadleError>) =
        refuse(ErrorCode.BIDI_CONTROL, span, "${codePointName(codePoint)} is allowed only in a string or a payload — delete it", to)

    private fun refuse(code: ErrorCode, span: Span, message: String, to: MutableSet<TreadleError> = refused) {
        to.add(TreadleError(code, message, span))
    }

    /** A character as a message names it: its code point where it cannot be seen, else itself in backticks. */
    private fun character(codePoint: Int): String =
        if (hasNoVisibleForm(codePoint)) codePointName(codePoint) else quoted(String(Character.toChars(codePoint)))

    /** Emits a token from [start] to here; a string's or payload's text is not copied (SPEC §11). */
    private fun emit(kind: TokenKind, start: Int, value: TokenValue? = null, text: String? = null) {
        tokens.add(Token(kind, span(start, position), text ?: if (kind.isLiteralText) null else source.substring(start, position), value))
    }

    private fun span(from: Int, to: Int) = Span(fragment, from, to)
}

/** A string's or a payload's segments as they are read: runs of text, and the interpolations between them. */
private class SegmentsBuilder {
    private val segments = arrayListOf<Segment>()
    private val text = StringBuilder()

    fun append(char: Char) {
        text.append(char)
    }

    fun append(string: String) {
        text.append(string)
    }

    fun appendCodePoint(codePoint: Int) {
        text.appendCodePoint(codePoint)
    }

    fun interpolation(interpolation: Segment.Interpolation) {
        if (text.isNotEmpty()) segments.add(Segment.Literal(text.toString()))
        text.setLength(0)
        segments.add(interpolation)
    }

    /** The segments read; a text with none is one empty literal. */
    fun finish(): List<Segment> {
        if (text.isNotEmpty() || segments.isEmpty()) segments.add(Segment.Literal(text.toString()))
        return segments
    }

    /** The text read as one literal, its interpolations dropped, as a string an unclosed `${` leaves unterminated. */
    fun uninterpolated(): List<Segment> =
        listOf(Segment.Literal(segments.filterIsInstance<Segment.Literal>().joinToString("") { it.text } + text))
}

/** A multiline string's text: a closing delimiter alone on its line sets the indentation taken from every line. */
private fun stripMargin(raw: String): String {
    var body = raw
    val lastNewline = body.lastIndexOf('\n')
    val closingLine = if (lastNewline >= 0) body.substring(lastNewline + 1) else null
    val margin = if (closingLine != null && closingLine.all { it == ' ' || it == '\t' }) closingLine else null
    if (margin != null) body = body.substring(0, lastNewline)
    if (body.startsWith("\n")) body = body.substring(1)
    if (margin.isNullOrEmpty()) return body
    return body.split('\n').joinToString("\n") { if (it.startsWith(margin)) it.substring(margin.length) else it }
}

/** Where each `${` of a fragment closes, by offset: found by the first lexing that scans it, and read by every later one. */
internal class InterpolationEnds {
    private val closers = hashMapOf<Int, Int>()

    fun record(open: Int, closer: Int) {
        closers[open] = closer
    }

    fun closerOf(open: Int): Int? = closers[open]
}
