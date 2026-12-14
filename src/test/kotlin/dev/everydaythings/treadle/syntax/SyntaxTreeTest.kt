package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.at
import dev.everydaythings.treadle.parse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What every walk of the syntax tree shares: the expressions inside each node, in source order. */
class SyntaxTreeTest {
    private fun value(source: String): Expr = assertIs<Field>(parse(Fragment("t", source)).entries.single()).value

    private fun Expr.written(): String = when (this) {
        is Reference -> name
        is IntegerLiteral -> digits
        is StringLiteral -> literal ?: "…"
        else -> this::class.simpleName.orEmpty()
    }

    @Test
    fun `an expression's children come in the order they are written`() {
        assertEquals(listOf("c", "t", "o"), value("x: c ? t : o").children().map { it.written() })
        assertEquals(listOf("f", "1", "2"), value("x: f(1, 2)").children().map { it.written() })
        assertEquals(listOf("xs", "i"), value("x: xs[i]").children().map { it.written() })
        assertEquals(listOf("1", "2", "rest"), value("x: [1, 2, ...rest]").children().map { it.written() })
        assertEquals(listOf("a", "b"), value("x: \"\${a} and \${b}\"").children().map { it.written() })
        assertEquals(emptyList(), value("x: 5km").children())
    }

    @Test
    fun `an entry's expressions include a computed key, a key rule's pattern and a generator's source and guard`() {
        val entries = assertIs<StructLiteral>(value("x: { (k): v, pattern`a`: #int, for i in xs if ok { (i): 1 } }")).entries
        assertEquals(listOf("k", "v"), entries[0].expressions().map { it.written() })
        assertEquals(listOf("TaggedLiteral", "int"), entries[1].expressions().map { it.written() })
        assertEquals(listOf("xs", "ok", "StructLiteral"), entries[2].expressions().map { it.written() })
    }

    @Test
    fun `a literal that holds no expression nests nothing`() {
        assertTrue(value("x: 1").nestsNothing)
        assertTrue(value("x: 1.5m").nestsNothing)
        assertTrue(value("x: \"plain\"").nestsNothing)
        assertFalse(value("x: \"\${y}\"").nestsNothing)
        assertFalse(value("x: [1]").nestsNothing)
    }

    @Test
    fun `an access reads into the name at its root`() {
        assertEquals("a", value("x: a.b[c].d").accessed.written())
        assertEquals("Call", value("x: f().b").accessed.written())
    }

    @Test
    fun `a mark the tree holds no node for is placed by its own span`() {
        val source = "x: { a?: c ? t : o, !pattern`b`: 1, s: \"\${t}\" }"
        val entries = assertIs<StructLiteral>(value(source)).entries
        assertEquals("?", source.at(assertNotNull(assertIs<Field>(entries[0]).optionalSpan)))
        val ternary = assertIs<Ternary>(assertIs<Field>(entries[0]).value)
        assertEquals("?" to ":", source.at(ternary.questionSpan) to source.at(ternary.colonSpan))
        assertEquals("!", source.at(assertIs<KeyRuleEntry.Predicate.Excluding>(assertIs<KeyRuleEntry>(entries[1]).predicate).bangSpan))
        val interpolation =
            assertIs<StringLiteral.Part.Interpolation>(assertIs<StringLiteral>(assertIs<Field>(entries[2]).value).parts.single())
        assertEquals("\${t}", source.at(interpolation.span))
    }

    @Test
    fun `a tag is placed by its own span, which holds the tag as it is written`() {
        val decomposed = "cafe\u0301"
        val source = "x: $decomposed`payload`"
        val tagged = assertIs<TaggedLiteral>(value(source))
        assertEquals("café", tagged.tag)
        assertEquals(decomposed, source.at(tagged.tagSpan))
    }

    @Test
    fun `a parse says a pattern's refusal where the pattern writes it, and only where its payload is plain text`() {
        val source = "a: pattern`x(`\nb: pattern`\${y}(`\ny: \"z\""
        val error = parse(Fragment("t", source)).errors.single()
        assertEquals(ErrorCode.PATTERN_SYNTAX, error.code)
        assertEquals(source.indexOf("x(") + 1, error.span.start)
    }
}
