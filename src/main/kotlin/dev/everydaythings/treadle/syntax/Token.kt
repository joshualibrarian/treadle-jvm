package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.UnstableTreadleApi

/** The kind of a [Token]: punctuation is written as its [text]. */
@UnstableTreadleApi
public enum class TokenKind(public val text: String? = null) {
    NEWLINE,
    DOC_COMMENT,
    NAME,
    NUMBER,
    STRING,
    MULTILINE_STRING,
    TAGGED,

    /** A literal the lexer refused and reported, which stands for a value so that nothing more is said of it. */
    REFUSED,

    /** A power written in superscript, `²` or `⁻³`, directly after its base (SPEC §5.3). */
    SUPERSCRIPT,
    END,

    OPEN_BRACE("{"),
    CLOSE_BRACE("}"),
    OPEN_BRACKET("["),
    CLOSE_BRACKET("]"),
    OPEN_PAREN("("),
    CLOSE_PAREN(")"),
    COLON(":"),
    COMMA(","),
    DOT("."),
    DOT_DOT(".."),
    ELLIPSIS("..."),
    HASH("#"),
    AT("@"),
    TILDE("~"),
    DOLLAR("$"),
    QUESTION("?"),
    EXCLAMATION("!"),
    EQUALS("="),
    AMPERSAND("&"),
    PIPE("|"),
    AND_AND("&&"),
    OR_OR("||"),
    EQUAL_EQUAL("=="),
    NOT_EQUAL("!="),
    LESS("<"),
    GREATER(">"),
    LESS_EQUAL("<="),
    GREATER_EQUAL(">="),
    PLUS("+"),
    MINUS("-"),
    STAR("*"),
    SLASH("/"),
    PERCENT("%"),
    CARET("^"),
    ;

    /** A string literal of either form. */
    private val isString: Boolean get() = this == STRING || this == MULTILINE_STRING

    /** A literal whose text may be long, so a token of it keeps none of its own ([Token.text]). */
    internal val isLiteralText: Boolean get() = isString || this == TAGGED || this == REFUSED

    internal companion object {
        /** Each punctuation kind by its text, longest first, so `...` is tried before `..` and `<=` before `<`. */
        val PUNCTUATION: List<Pair<String, TokenKind>> =
            entries.mapNotNull { kind -> kind.text?.let { it to kind } }.sortedByDescending { (text) -> text.length }
    }
}

/** One token the lexer reads. */
@UnstableTreadleApi
public class Token internal constructor(
    public val kind: TokenKind,
    public val span: Span,
    /** Its text, kept for any token but a literal, whose text may be long: a name's normalized ([foldName]); null to read [span]'s. */
    private val ownText: String?,
    public val value: TokenValue? = null,
) {
    /** Source text; for [TokenKind.NAME], normalized. A literal's is read when asked, so nesting keeps no copies (SPEC §11). */
    public val text: String get() = ownText ?: span.fragment?.source?.substring(span.start, span.end).orEmpty()
}

/** A token's decoded payload, where it has one. */
@UnstableTreadleApi
public sealed interface TokenValue {
    /** A number as written: an integer or a float. */
    @UnstableTreadleApi
    public sealed interface Numeral : TokenValue

    /** An integer's significant digits, parsed only after the budget measures them: parsing is quadratic (SPEC §11). */
    @UnstableTreadleApi
    public data class IntegerDigits(val digits: String) : Numeral {
        internal companion object {
            fun of(text: String): IntegerDigits = IntegerDigits(text.replace("_", "").trimStart('0').ifEmpty { "0" })
        }
    }

    /** A float as written, `0.5`, as its nearest double. */
    @UnstableTreadleApi
    public data class FloatNumber(val value: Double) : Numeral

    /** A string's text, and its interpolations between. */
    @UnstableTreadleApi
    public data class Text(val segments: List<Segment>) : TokenValue

    /** A tagged literal: its tag, naming the parser for its payload, where the tag is written, and the payload (SPEC §8.1). */
    @UnstableTreadleApi
    public data class Tagged(val tag: String, val tagSpan: Span, val segments: List<Segment>) : TokenValue

    /** A power in superscript: its digits, read as ordinary ones, and whether a `⁻` led them. */
    @UnstableTreadleApi
    public data class Superscript(val negative: Boolean, val digits: String) : TokenValue

    /** What the lexer said of a literal it refused, which explains the value the literal stands for. */
    @UnstableTreadleApi
    public data class Refused(val error: TreadleError) : TokenValue
}

/** A run of a string's or a payload's text, or an interpolation in it. */
@UnstableTreadleApi
public sealed interface Segment {
    @UnstableTreadleApi
    public data class Literal(val text: String) : Segment

    /** Where a `${…}` holds its expression, which the parser reads in place. */
    @UnstableTreadleApi
    public data class Interpolation(val span: Span) : Segment
}

/** One unit name in a unit literal, to its power: `s²` in `m/s²` is `s` to -2. */
@UnstableTreadleApi
public data class UnitTerm(val name: String, val power: Int)
