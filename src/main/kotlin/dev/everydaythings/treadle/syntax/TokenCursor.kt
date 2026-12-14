package dev.everydaythings.treadle.syntax

import java.util.EnumMap
import java.util.EnumSet

/** Whether reading has halted, as it does past an entry's first error until the entry is skipped (SPEC §12.2). */
internal fun interface Halting {
    fun halted(): Boolean
}

/** A place in a fragment's tokens; inside `( )` and an interpolation, line breaks are passed over (SPEC §2.2). */
internal class TokenCursor(
    private val tokens: List<Token>,
    startsIgnoringNewlines: Boolean = false,
    /** While it has halted, the cursor is at the end. */
    private val halting: Halting = Halting { false },
) {
    /** The raw index of the next token, line breaks counted. */
    var position = 0

    /** Above zero inside `( )` and an interpolation; read by the inline readers below, so not private. */
    var newlinesIgnored: Int = if (startsIgnoringNewlines) 1 else 0

    val ignoresNewlines: Boolean get() = newlinesIgnored > 0

    /** Each bracket's partner by raw index: an opener's closer, a closer's opener; -1 where none closes it or it closes none. */
    private val partners: IntArray = bracketPartners(tokens)

    fun peek(ahead: Int = 0): Token {
        if (halting.halted()) return tokens.last()
        var index = position
        var seen = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (ignoresNewlines && token.kind == TokenKind.NEWLINE) {
                index++
                continue
            }
            if (seen == ahead) return token
            seen++
            index++
        }
        return tokens.last()
    }

    fun at(kind: TokenKind): Boolean = peek().kind == kind

    fun atName(text: String): Boolean = at(TokenKind.NAME) && peek().text == text

    /** The next token, stepped over; the end is never stepped past. */
    fun next(): Token {
        if (halting.halted()) return tokens.last()
        while (position < tokens.lastIndex && ignoresNewlines && tokens[position].kind == TokenKind.NEWLINE) position++
        val token = tokens[position]
        if (position < tokens.lastIndex) position++
        return token
    }

    fun accept(kind: TokenKind): Token? = if (at(kind)) next() else null

    /** [read] with line breaks passed over, as inside `( )`. */
    inline fun <R> ignoringNewlines(read: () -> R): R {
        newlinesIgnored++
        return try {
            read()
        } finally {
            newlinesIgnored--
        }
    }

    /** [read] with line breaks separating again, as inside `{ }` and `[ ]` at any nesting. */
    inline fun <R> heedingNewlines(read: () -> R): R {
        val outer = newlinesIgnored
        newlinesIgnored = 0
        return try {
            read()
        } finally {
            newlinesIgnored = outer
        }
    }

    /** The token at raw [index], or the end past the last. */
    fun tokenAt(index: Int): Token = tokens[minOf(index, tokens.lastIndex)]

    fun tokenOrNull(index: Int): Token? = tokens.getOrNull(index)

    /** The raw index of the token at [offset], or of the first after it. */
    fun indexAt(offset: Int): Int {
        var low = 0
        var high = tokens.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (tokens[middle].span.end <= offset) low = middle + 1 else high = middle
        }
        return low
    }

    fun kindAt(index: Int): TokenKind = tokenAt(index).kind

    /** The tag of a tagged literal at raw [index]. */
    fun tagAt(index: Int): String? = (tokenAt(index).value as? TokenValue.Tagged)?.tag

    /** The token at the cursor, a line break included. */
    val current: Token get() = tokenAt(position)

    /** The token before the cursor, a line break included. */
    val previous: Token get() = tokens[(position - 1).coerceAtLeast(0)]

    /** Whether the next token closes a bracket opened before it, and so belongs to that bracket's container. */
    fun atCloserOfOpenBracket(): Boolean = atCloserOfBracketOpenedBefore(Int.MAX_VALUE)

    /** Whether the next token closes a bracket opened before the raw index [start]. */
    fun atCloserOfBracketOpenedBefore(start: Int): Boolean {
        val next = nextIndex()
        return tokens[next].kind in CLOSERS && partners[next] in 0 until start
    }

    /** The raw index of the bracket that pairs with the one at raw [index]; -1 where none does. */
    fun partnerOf(index: Int): Int = partners.getOrElse(index) { -1 }

    /** Steps past the bracket the next token opens and what it encloses; false, not moving, where nothing closes it. */
    fun skipBracketed(): Boolean {
        val next = nextIndex()
        if (tokens[next].kind !in OPENERS || partners[next] < 0) return false
        position = partners[next] + 1
        return true
    }

    /** The raw index of the first token at or after raw [index] that reading sees, past the line breaks it passes over. */
    fun visibleIndex(index: Int): Int {
        var visible = minOf(index, tokens.lastIndex)
        while (ignoresNewlines && visible < tokens.lastIndex && tokens[visible].kind == TokenKind.NEWLINE) visible++
        return visible
    }

    private fun nextIndex(): Int = visibleIndex(position)
}

/** A closer closes the nearest open bracket of its kind, and the brackets opened inside that one with it, which none closes. */
private fun bracketPartners(tokens: List<Token>): IntArray {
    val partners = IntArray(tokens.size) { -1 }
    val open = ArrayDeque<Int>()
    val openOfKind = EnumMap<TokenKind, Int>(TokenKind::class.java)
    for ((index, token) in tokens.withIndex()) {
        val kind = token.kind
        val opener = OPENER_OF[kind]
        if (opener == null) {
            if (kind in OPENERS) {
                open.addLast(index)
                openOfKind.merge(kind, 1, Int::plus)
            }
            continue
        }
        if ((openOfKind[opener] ?: 0) == 0) continue
        while (true) {
            val inner = open.removeLast()
            val innerKind = tokens[inner].kind
            openOfKind.merge(innerKind, -1, Int::plus)
            if (innerKind == opener) {
                partners[inner] = index
                partners[index] = inner
                break
            }
        }
    }
    return partners
}

/** Each closing bracket's opener. */
private val OPENER_OF: Map<TokenKind, TokenKind> = EnumMap(
    mapOf(
        TokenKind.CLOSE_PAREN to TokenKind.OPEN_PAREN,
        TokenKind.CLOSE_BRACKET to TokenKind.OPEN_BRACKET,
        TokenKind.CLOSE_BRACE to TokenKind.OPEN_BRACE,
    ),
)

internal val OPENERS: Set<TokenKind> = EnumSet.copyOf(OPENER_OF.values)

internal val CLOSERS: Set<TokenKind> = EnumSet.copyOf(OPENER_OF.keys)
