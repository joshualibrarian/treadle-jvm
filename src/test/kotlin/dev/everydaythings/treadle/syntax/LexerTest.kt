package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.at
import dev.everydaythings.treadle.syntax.TokenKind.CARET
import dev.everydaythings.treadle.syntax.TokenKind.CLOSE_PAREN
import dev.everydaythings.treadle.syntax.TokenKind.COLON
import dev.everydaythings.treadle.syntax.TokenKind.DOC_COMMENT
import dev.everydaythings.treadle.syntax.TokenKind.DOT
import dev.everydaythings.treadle.syntax.TokenKind.MULTILINE_STRING
import dev.everydaythings.treadle.syntax.TokenKind.NAME
import dev.everydaythings.treadle.syntax.TokenKind.NEWLINE
import dev.everydaythings.treadle.syntax.TokenKind.NUMBER
import dev.everydaythings.treadle.syntax.TokenKind.PERCENT
import dev.everydaythings.treadle.syntax.TokenKind.REFUSED
import dev.everydaythings.treadle.syntax.TokenKind.SLASH
import dev.everydaythings.treadle.syntax.TokenKind.STRING
import dev.everydaythings.treadle.syntax.TokenKind.SUPERSCRIPT
import org.junit.jupiter.api.Nested
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lexer (SPEC §2.1, §2.5, Appendix A.1): the tokens it makes, beyond what the conformance suite pins. */
class LexerTest {
    private class Lexing(val source: String, lexed: Lexed) {
        val tokens: List<Token> = lexed.tokens
        val errors: List<TreadleError> = lexed.errors
    }

    private fun lexed(source: String): Lexing = Lexing(source, Lexer(Fragment("t", source)).lex())

    /** The tokens of a source the lexer refuses nothing in, without the end. */
    private fun tokens(source: String): List<Token> {
        val lexed = lexed(source)
        assertEquals(emptyList(), lexed.errors.map { it.format() }, "expected no errors")
        return lexed.tokens.dropLast(1)
    }

    private fun kinds(source: String): List<TokenKind> = lexed(source).tokens.dropLast(1).map { it.kind }

    private fun integer(digits: Long): TokenValue.IntegerDigits = TokenValue.IntegerDigits.of(digits.toString())

    private fun segmentsOf(token: Token): List<Segment> = when (val value = token.value) {
        is TokenValue.Text -> value.segments
        is TokenValue.Tagged -> value.segments
        else -> error("${token.text} is no string or tagged literal")
    }

    private fun segments(source: String): List<Segment> = segmentsOf(tokens(source).single())

    @Nested
    inner class LinesAndTrivia {
        @Test
        fun `consecutive line breaks are one token, and a trailing one is none`() {
            assertEquals(listOf(NAME, COLON, NUMBER, NEWLINE, NAME, COLON, NUMBER), kinds("a: 1\n\n\n\nb: 2"))
            assertEquals(listOf(NAME, COLON, NUMBER), kinds("a: 1\n\n"))
        }

        @Test
        fun `a doc comment is a token and a line comment is not`() {
            assertEquals(listOf(DOC_COMMENT), kinds("/// the steps"))
            assertEquals(emptyList(), kinds("// an aside"))
            assertEquals(listOf(DOC_COMMENT), kinds("//// still a doc comment"))
        }

        @Test
        fun `tokens and the whitespace between them cover the source exactly once`() {
            val source = "#A: { x?: 90s, @n: \"s\" }\n/// doc\n~size: _"
            var covered = 0
            for (token in tokens(source)) {
                assertTrue(token.span.start >= covered, "tokens overlap at ${token.span}")
                assertTrue(source.substring(covered, token.span.start).isBlank(), "unlexed text before ${token.span}")
                covered = token.span.end
            }
            assertTrue(source.substring(covered).isBlank())
        }
    }

    @Nested
    inner class Names {
        @Test
        fun `a name is any run of characters not treadle's own, none begins with an ASCII digit, and with no keywords every word is one`() {
            fun name(source: String): String? {
                val lexing = lexed(source)
                return lexing.tokens.takeIf { lexing.errors.isEmpty() && it.size == 2 && it[0].kind == NAME }?.first()?.text
            }
            val names = listOf(
                "€",
                "🍕",
                "½",
                "¿",
                "¡",
                "x·y",
                "·",
                "col·lecció",
                "nº",
                "٣x",
                "x2",
                "e\u0301",
                "_",
                "°C",
                "a：b",
                "“x”",
                "a–b",
                "N⋅m",
                "a…",
                "x˚",
                "don't",
                "a;b",
                "a\\b",
                "pattern｀a｀",
            )
            for (text in names) assertEquals(Normalizer.normalize(text, Normalizer.Form.NFC), name(text), text)
            val own = listOf(
                "²",
                "⁻",
                "\u00A0",
                "\u2003",
                "\u2028",
                "\u0001",
                "\u0008",
                "\u001B",
                "\u007F",
                "\u0085",
                "\uE000",
                "\uF8FF",
                "\uDB80\uDC00",
                "\uDBFF\uDFFD",
                "\uFDD0",
                "\uFFFE",
                "\uD83F\uDFFF",
                "\u00AD",
                "\u034F",
                "\u115F",
                "\u1160",
                "\u17B4",
                "\u180E",
                "\u200B",
                "\u200D",
                "\u2060",
                "\u206F",
                "\u3164",
                "\uFEFF",
                "\uFFA0",
                "\uFFF8",
                "\uD82F\uDCA3",
                "\uD834\uDD7A",
                "\uDB40\uDC01",
                "\uDB43\uDFFF",
            )
            for (character in own) {
                assertNotEquals("a${character}b", name("a${character}b"), "U+%04X is treadle's own".format(character.codePointAt(0)))
            }
            // Java's identifier test also admits these, where UAX #31 does not (SPEC §2.1).
            for (invisible in listOf('\u0008', '\u001B', '\u007F', '\u200B', '\u2060', '\u00AD')) {
                val tokens = lexed("dish${invisible}x").tokens
                assertEquals("dish", tokens.first().text, "U+%04X joined a name".format(invisible.code))
                assertTrue(tokens.size > 2, "U+%04X did not end the name".format(invisible.code))
            }
            assertEquals(listOf(NUMBER, NAME), kinds("2x"), "a name begins with no ASCII digit")
            assertEquals(listOf(NAME, NAME, NAME, NAME), kinds("for m in true"))
            assertNull(tokens("true").single().value)
        }
    }

    @Nested
    inner class NumbersAndPowers {
        @Test
        fun `integers and floats lex as numbers, an integer exact past a double, separators between digits, in the fraction too`() {
            assertEquals(integer(31), tokens("31").single().value)
            assertEquals(integer(1_000_000), tokens("1_000_000").single().value)
            assertEquals(integer(12_000), tokens("12_000").single().value)
            assertEquals(integer(9_007_199_254_740_993), tokens("9007199254740993").single().value)
            assertEquals(TokenValue.FloatNumber(0.5), tokens("0.5").single().value, "a float holds no integer's digits")
            assertEquals(TokenValue.FloatNumber(3.14), tokens("3.14").single().value)
            assertEquals(TokenValue.FloatNumber(1000.5), tokens("1_000.5").single().value)
            assertEquals(emptyList(), lexed("x: 1_000.000_5").errors)
            for ((bad, fixed) in listOf("1__0" to "1_0", "1_" to "1", "1_.5" to "1.5", "1.5_" to "1.5", "1.5__5" to "1.5_5")) {
                val said = lexed("x: $bad").errors.map { it.message }
                assertEquals(listOf("a `_` may appear only between two digits — write `$fixed`"), said, bad)
            }
            assertEquals(TokenKind.END, lexed("1__0").tokens.last().kind, "and the stream reaches its end")
        }

        @Test
        fun `a number is its digits alone, and what follows it the parser's to read`() {
            assertEquals(listOf(NUMBER, NAME), kinds("30min"))
            assertEquals(listOf(NUMBER, NAME), kinds("30 min"))
            assertEquals(listOf(NUMBER, NAME, SLASH, NAME), kinds("90km/h"))
            assertEquals(listOf(NUMBER, PERCENT), kinds("40%"))
            assertEquals(listOf(NUMBER, DOT, NAME), kinds("1.x"))
        }

        @Test
        fun `a superscript lexes as a power of its own, after whatever it follows`() {
            assertEquals(listOf(NAME, SUPERSCRIPT), kinds("x²"))
            assertEquals(listOf(NUMBER, SUPERSCRIPT), kinds("2¹⁰"))
            assertEquals(listOf(CLOSE_PAREN, SUPERSCRIPT), kinds(")²"))
            assertEquals(listOf(NUMBER, NAME, SUPERSCRIPT), kinds("90s²"))
            assertEquals(TokenValue.Superscript(negative = true, digits = "3"), tokens("10⁻³")[1].value)
            assertEquals(listOf(NUMBER, CARET, NUMBER), kinds("2^10"))
        }
    }

    @Nested
    inner class StringsAndPayloads {
        @Test
        fun `a string decodes its escapes`() {
            assertEquals(listOf(Segment.Literal("a\nb")), segments("\"a\\nb\""))
            assertEquals(listOf(Segment.Literal("A")), segments("\"\\u0041\""))
            assertEquals(
                listOf(Segment.Literal("\uD83E\uDD5E")),
                segments("\"\\u{1F95E}\""),
                "one escape, one code point, two UTF-16 units",
            )
            assertEquals(listOf(Segment.Literal("\${x}")), segments("\"\\\${x}\""), "an escaped dollar opens no interpolation")
        }

        @Test
        fun `an interpolation is kept as where it is written, between the string's text`() {
            val lexed = lexed("\"\${id} of \${y}\"")
            val segments = segmentsOf(lexed.tokens.first())
            assertEquals(3, segments.size, "no empty text after a closing interpolation")
            assertEquals("id", lexed.source.at(assertIs<Segment.Interpolation>(segments[0]).span))
            assertEquals(Segment.Literal(" of "), segments[1])
            assertEquals("y", lexed.source.at(assertIs<Segment.Interpolation>(segments[2]).span))
        }

        @Test
        fun `a multiline string is a token of its own, and loses its closing line's margin`() {
            val source = "\"\"\"\n    one\n      two\n    \"\"\""
            assertEquals(listOf(MULTILINE_STRING), kinds(source))
            assertEquals(listOf(Segment.Literal("one\n  two")), segments(source))
            assertEquals(listOf(STRING), kinds("\"\""))
        }

        @Test
        fun `a multiline string on one line keeps its spaces`() {
            // Only a closing delimiter alone on its line sets a margin (SPEC §2.5).
            assertEquals(listOf(Segment.Literal("   ")), segments("\"\"\"   \"\"\""))
        }

        @Test
        fun `a payload escapes only a backtick and an interpolation, and keeps every other backslash`() {
            assertEquals(listOf(Segment.Literal("a`b")), segments("pattern`a\\`b`"))
            assertEquals(listOf(Segment.Literal("\${x}")), segments("pattern`\\\${x}`"))
            assertEquals(listOf(Segment.Literal("\\d+")), segments("pattern`\\d+`"))
            assertEquals(listOf(Segment.Literal("\\`")), segments("pattern`\\\\``"), "a payload cannot end in a backslash")
        }

        @Test
        fun `a payload may cross lines, and a carriage return before a line feed is the line end's`() {
            assertEquals(listOf(Segment.Literal("a\nb")), segments("pattern`a\r\nb`"))
        }

        @Test
        fun `a tagged literal carries its tag`() {
            assertEquals("pattern", assertIs<TokenValue.Tagged>(tokens("pattern`a`").single().value).tag)
        }

        @Test
        fun `an untagged literal is one refused token that carries what was said of it`() {
            val lexed = lexed("`a b` c")
            val refused = lexed.tokens.first()
            assertEquals(REFUSED, refused.kind)
            assertEquals("`a b`", refused.text)
            assertEquals(lexed.errors.single(), assertIs<TokenValue.Refused>(refused.value).error)
            assertEquals(NAME, lexed.tokens[1].kind)
        }
    }

    @Nested
    inner class Punctuation {
        @Test
        fun `every punctuation kind is lexed from its own text, the longest first, in one stream with data`() {
            for ((text, kind) in TokenKind.PUNCTUATION) assertEquals(listOf(kind), kinds(text), kind.name)
            fun spelled(written: String): List<TokenKind> = written.split(" ").map { word ->
                when (word) {
                    "name" -> NAME
                    "number" -> NUMBER
                    "string" -> STRING
                    else -> TokenKind.PUNCTUATION.single { it.first == word }.second
                }
            }
            assertEquals(spelled("<= >= == != && || < > = ! & |"), kinds("<= >= == != && || < > = ! & |"))
            assertEquals(spelled("name + name - name * name / name % name"), kinds("a+b-c*d/e%f"))
            assertEquals(
                spelled("name : name % number == number && ( name % number != number )"),
                kinds("even: n % 2 == 0 && (n % 10 != 0)"),
            )
            assertEquals(spelled("{ name : name ? number : number }"), kinds("{count: crowd ? 24 : 12}"))
            assertEquals(spelled("~ name : string"), kinds("~size: \"full\""))
        }

        @Test
        fun `a character that resembles punctuation is a name's, and is read as nothing else`() {
            assertEquals(listOf(NAME, NUMBER), tokens("a\uFF1A 1").map { it.kind })
            assertEquals(listOf(NAME, COLON, NAME), tokens("a: “x”").map { it.kind })
        }
    }

    @Nested
    inner class Interpolations {
        private val privateUse = String(Character.toChars(0xF0000))
        private val source = "a: \"x \${b + $privateUse} y\""

        private fun inner(): Lexing {
            val interpolation = assertIs<Segment.Interpolation>(segmentsOf(lexed(source).tokens[2])[1])
            return Lexing(source, Lexer(Fragment("t", source), interpolation.span.start, interpolation.span.end).lex())
        }

        @Test
        fun `an interpolation's tokens are lexed where they are written`() {
            val inner = inner()
            assertEquals(listOf("b", "+"), inner.tokens.dropLast(1).map { inner.source.at(it.span) })
        }

        @Test
        fun `an interpolation's refusal is placed at its own column`() {
            assertEquals(source.indexOf(privateUse), inner().errors.single().span.start)
        }
    }
}
