package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.at
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.onStack
import dev.everydaythings.treadle.parse
import org.junit.jupiter.api.Nested
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The parser (SPEC §2.2–2.6, Appendix A.2): the tree it builds, how operators bind, and how it recovers. */
class ParserTest {
    private fun parsed(source: String): Document = parse(Fragment("t", source))

    /** The tree of a source with no syntax error. */
    private fun clean(source: String): Document =
        parsed(source).also { assertEquals(emptyList(), it.errors.map { error -> error.format() }, "expected a clean parse") }

    private fun field(source: String): Field = assertIs<Field>(clean(source).entries.single())

    private fun value(source: String): Expr = field(source).value

    private inline fun <reified T : Expr> valueOf(source: String): T = assertIs<T>(value(source))

    private fun Document.fieldNamed(name: String): Field = entries.filterIsInstance<Field>().single { (it.key as? NameKey)?.name == name }

    private fun Document.names(): List<String> = entries.names()

    private fun List<Entry>.names(): List<String> = filterIsInstance<Field>().mapNotNull { (it.key as? NameKey)?.name }

    @Nested
    inner class LinesAndSeparators {
        @Test
        fun `a line break or a comma separates entries`() {
            assertEquals(2, clean("a: 1\nb: 2").entries.size)
            assertEquals(2, clean("a: 1, b: 2").entries.size)
        }

        @Test
        fun `inside parentheses a line break is whitespace, so an operator may end a line`() {
            assertIs<Binary>(valueOf<Group>("a: (1 +\n2)").inner)
            assertIs<Call>(value("a: f(\n  1,\n  2\n)"))
            assertIs<Binary>(assertIs<Group>(valueOf<ListLiteral>("a: [(1 +\n  2)]").items.single()).inner)
        }

        @Test
        fun `inside brackets and braces a line break separates, at any nesting`() {
            assertEquals(2, assertIs<StructLiteral>(valueOf<Group>("a: (\n  {\n    x: 1\n    y: 2\n  }\n)").inner).entries.size)
            val offsets = valueOf<ListLiteral>("a: [\n  10\n  -5\n]")
            assertEquals(2, offsets.items.size, "-5 on its own line is an item, not a subtraction")
            assertIs<Unary>(offsets.items[1])
        }

        @Test
        fun `a ternary's arms may start lines inside parentheses`() {
            val document = clean("grade: (x >= 3 ? \"c\"\n   : x >= 2 ? \"b\"\n   : \"a\")\nnext: 1")
            assertEquals(listOf("grade", "next"), document.names())
            assertIs<Ternary>(assertIs<Group>(document.fieldNamed("grade").value).inner)
        }

        @Test
        fun `doc comments attach to the entry below`() {
            assertEquals(listOf("The recipe.", "Continued."), field("/// The recipe.\n/// Continued.\nrecipe: 1").docs)
        }

        @Test
        fun `a path is its nesting written out, its doc comment its last key's, and a function at its end spans from its name`() {
            val mars = field("/// Drawn as a bar.\nmars.presentation.bar: true")
            val presentation = assertIs<Field>(assertIs<StructLiteral>(mars.value).entries.single())
            val bar = assertIs<Field>(assertIs<StructLiteral>(presentation.value).entries.single())
            assertEquals(listOf(emptyList(), emptyList(), listOf("Drawn as a bar.")), listOf(mars.docs, presentation.docs, bar.docs))
            assertEquals(listOf("mars", "presentation", "bar"), listOf(mars, presentation, bar).map { (it.key as NameKey).name })
            assertEquals("true", assertIs<Reference>(bar.value).name)
            val source = "tools.double(x): x * 2"
            val double = assertIs<Field>(assertIs<StructLiteral>(field(source).value).entries.single())
            assertEquals("double(x): x * 2", source.at(assertIs<FunctionLiteral>(double.value).span))
        }
    }

    @Nested
    inner class Entries {
        @Test
        fun `every sigil entry is a node of its own, a definition a field marked #, and #name in a value a reference to it`() {
            assertTrue(assertIs<NameKey>(field("#recipe: { a: #int }").key).isDefinition)
            assertTrue(field("@name: \"Recipe\"").isAnnotation)
            assertIs<AxisEntry.Declaration>(clean("~locale: #localeTag").entries.single())
            assertIs<AxisEntry.Declaration>(clean("~duration: { s: 1000, ms: 1 }").entries.single())
            assertIs<AxisEntry.Selection>(clean("~locale: \"he\"").entries.single())
            assertIs<RequirementEntry>(clean("?gift: { message: _ }").entries.single())
            assertIs<ForEntry>(clean("for k, v in xs { (k): v }").entries.single())
            assertIs<IfEntry>(clean("if on { a: 1 }").entries.single())
            val document = clean("#step: { tag: true | #string }\nbatter: #step & { tag: true }")
            assertTrue(assertIs<NameKey>(document.entries.filterIsInstance<Field>().first().key).isDefinition)
            val step = assertIs<MeetChain>(document.fieldNamed("batter").value).operands.first()
            assertEquals(Reference("step", isDefinition = true, step.span), step)
        }

        @Test
        fun `parentheses are a group around what they hold, which keeps its own span`() {
            val source = "a: x & ((y & z))"
            val outer = assertIs<Group>(valueOf<MeetChain>(source).operands[1])
            val inner = assertIs<Group>(outer.inner)
            assertEquals(listOf("((y & z))", "(y & z)", "y & z"), listOf(outer.span, inner.span, inner.inner.span).map { source.at(it) })
            assertIs<Invalid>(parsed("b: ( )").fieldNamed("b").value, "what holds no expression is no group")
        }

        @Test
        fun `an expression opening or closing with a group spans its parentheses, so its text reads back whole`() {
            val source = "a: (x) == 1\nb: ((x) == 1 ? y : z)\nc: (x + 1) * 2\nd: (x).y == 1\ne: x == (y)\nf: (x)"
            val document = parsed(source)
            assertEquals(
                listOf("(x) == 1", "((x) == 1 ? y : z)", "(x + 1) * 2", "(x).y == 1", "x == (y)", "(x)"),
                listOf("a", "b", "c", "d", "e", "f").map { source.at(document.fieldNamed(it).value.span) },
            )
        }

        @Test
        fun `each name an entry or a member writes has its own span, and so do a quantity's digits and unit`() {
            val source = "~length: { m: 1 }\n\$site: { port: #int }\n?gift: { note: _ }\nuse \"other-bundle\"\n" +
                "x: \$site.port\ny: 1_000.5km/h"
            val document = parsed(source)
            val (axis, contract, requirement, use) = document.entries
            assertEquals("length", source.at(assertIs<AxisEntry.Declaration>(axis).nameSpan))
            assertEquals("site", source.at(assertIs<ContractEntry>(contract).nameSpan))
            assertEquals("gift", source.at(assertIs<RequirementEntry>(requirement).whenPresentSpan))
            assertEquals("\"other-bundle\"", source.at(assertIs<UseEntry>(use).bundleSpan))
            val read = assertIs<Member>(document.fieldNamed("x").value)
            assertEquals("port" to "\$site", source.at(read.nameSpan) to source.at(assertIs<OracleRead>(read.base).span))
            val quantity = assertIs<QuantityLiteral>(document.fieldNamed("y").value)
            assertEquals("1_000.5" to "km/h", source.at(quantity.number.span) to source.at(quantity.unitSpan))
        }

        @Test
        fun `a tagged literal spans its tag and its payload, the payload its own text with its backticks, each interpolation its own`() {
            val source = "x: instant`2364-01-01T08:00:00Z`\ny: pattern`a\${n}b\${m}`"
            val document = clean(source)
            val plain = assertIs<TaggedLiteral>(document.fieldNamed("x").value)
            assertEquals(
                listOf(3 to 32, 3 to 10, 10 to 32),
                listOf(plain.span, plain.tagSpan, plain.payload.span).map { it.start to it.end },
            )
            val interpolated = assertIs<TaggedLiteral>(document.fieldNamed("y").value)
            val payload = assertIs<StringLiteral>(interpolated.payload)
            val parts = payload.parts.filterIsInstance<StringLiteral.Part.Interpolation>()
            val spans =
                listOf(interpolated.span, interpolated.tagSpan, payload.span) + parts.flatMap { listOf(it.span, it.expression.span) }
            assertEquals(
                listOf("pattern`a\${n}b\${m}`", "pattern", "`a\${n}b\${m}`", "\${n}", "n", "\${m}", "m"),
                spans.map { source.at(it) },
            )
        }

        @Test
        fun `the any-key rule, a pattern and a negated pattern are each one key rule entry`() {
            // One node makes the evaluator's key rules one mechanism (SPEC §4.2).
            val untyped = assertIs<KeyRuleEntry>(clean("_: _").entries.single())
            assertEquals(KeyRuleEntry.Predicate.AnyKey, untyped.predicate)
            assertNull(untyped.shape)
            assertIs<Reference>(assertIs<KeyRuleEntry>(clean("_: #T").entries.single()).shape)
            assertIs<KeyRuleEntry.Predicate.Matching>(assertIs<KeyRuleEntry>(clean("pattern`[a-z]+`: T").entries.single()).predicate)
            assertIs<KeyRuleEntry.Predicate.Excluding>(assertIs<KeyRuleEntry>(clean("!pattern`[a-z]+`: T").entries.single()).predicate)
        }

        @Test
        fun `an edit is a different verb from a co-authorship`() {
            assertTrue(field("theme = darkTheme").isEdit)
            assertFalse(field("theme: darkTheme").isEdit)
        }

        @Test
        fun `a function is declared with a colon, and with an equals sign is an edit declaring one`() {
            assertFalse(field("f(x): x").isEdit)
            val edit = field("g(a, b) = a + b")
            assertTrue(edit.isEdit)
            assertEquals(listOf("a", "b"), assertIs<FunctionLiteral>(edit.value).parameterNames)
        }

        @Test
        fun `use imports a bundle, and use with a colon is a field`() {
            assertEquals("styles", clean("use styles\nlogo: { icon: \"x\" }").entries.filterIsInstance<UseEntry>().single().bundle)
            assertEquals(1, clean("/// the shared fonts\nuse fonts\nid: 1").entries.filterIsInstance<UseEntry>().size)
            assertIs<Field>(clean("use: 5").entries.single())
        }

        @Test
        fun `braces that hold only annotations are a struct literal that describes`() {
            val meet = valueOf<MeetChain>("prep?: ~duration & { @name: { full: \"Preparation\" } }")
            assertTrue(assertIs<StructLiteral>(meet.operands[1]).holdsOnlyAnnotations)
            assertFalse(valueOf<StructLiteral>("x: { @name: { full: \"X\" }, a: 1 }").holdsOnlyAnnotations)
            assertFalse(valueOf<StructLiteral>("x: {}").holdsOnlyAnnotations, "{} is the empty struct")
        }

        @Test
        fun `a key with parameters declares a function, and a computed key is an expression`() {
            assertEquals(listOf("a", "b"), valueOf<FunctionLiteral>("floorDiv(a, b): floor(a / b)").parameterNames)
            assertIs<ComputedKey>(field("(prefix + id): 1").key)
            assertIs<Call>(value("a: f(x)"))
        }
    }

    @Nested
    inner class SequencesAndLists {
        @ParameterizedTest
        @ValueSource(
            strings = [
                "[mix: 5, fry: 10]", "[ for k, v in xs { (k): v } ]", "[a?: #int]", "[a = 1]", "[\"a\": 1]", "[(k): 1]", "[_: #int]",
                "[pattern`[a-z]+`: #int]", "[!pattern`x`: #int]", "[if on { a: 1 }]", "[ @name: { full: \"Steps\" }, mix: 1 ]",
                "[ if: 1 ]", "[ for: 1 ]",
            ],
        )
        fun `a bracket opens a sequence when its first entry is keyed`(sequence: String) {
            assertIs<SequenceLiteral>(value("a: $sequence"))
        }

        @ParameterizedTest
        @ValueSource(
            strings = ["[1, 2, 3]", "[]", "[\"one\", \"two\"]", "[pattern`a`, pattern`b`]", "[(1), 2]", "[ if ]", "[\n  1\n  2\n  3\n]"],
        )
        fun `a bracket opens a list otherwise`(list: String) {
            assertIs<ListLiteral>(value("a: $list"))
        }

        @Test
        fun `a list's tail stands for its further items`() {
            val list = valueOf<ListLiteral>("a: [1, ...int]")
            assertEquals(1, list.items.size)
            assertIs<Reference>(list.tail)
        }

        @Test
        fun `each is an item of its own where it begins one, and a name anywhere else`() {
            val list = valueOf<ListLiteral>("a: [0, each k, v in xs if v > 1: k, 9]")
            val each = assertIs<EachItem>(list.items[1])
            assertEquals(listOf("k", "v"), listOfNotNull(each.keyVariable, each.valueVariable).map { it.name })
            assertIs<Binary>(each.guard)
            assertIs<Reference>(each.body)
            assertEquals(3, list.items.size)
            assertIs<Reference>(valueOf<ListLiteral>("a: [each, 1]").items.first())
            assertIs<SequenceLiteral>(value("a: [each: 1, b: 2]"))
        }
    }

    @Nested
    inner class Operators {
        @Test
        fun `precedence follows the grammar`() {
            val disjunction = valueOf<DisjunctionChain>("a: x & y | z")
            assertEquals(2, assertIs<MeetChain>(disjunction.arms[0]).operands.size)
            val sum = valueOf<Binary>("a: 1 + 2 * 3")
            assertEquals(BinaryOp.ADD, sum.operator)
            assertEquals(BinaryOp.MULTIPLY, assertIs<Binary>(sum.right).operator)
            assertIs<Ternary>(valueOf<Ternary>("a: p ? 1 : q ? 2 : 3").otherwise, "the ternary groups to the right")
        }

        @Test
        fun `a range leaves out a bound where none is written beside its dots`() {
            val document = clean("a: 0..\nb: ..5 & 0..")
            val open = assertIs<Range>(document.fieldNamed("a").value)
            assertIs<IntegerLiteral>(open.low)
            assertNull(open.high)
            val (below, above) = assertIs<MeetChain>(document.fieldNamed("b").value).operands.map { assertIs<Range>(it) }
            assertNull(below.low)
            assertIs<IntegerLiteral>(below.high)
            assertIs<IntegerLiteral>(above.low)
            assertNull(above.high)
        }

        @Test
        fun `ranges, default marks and units parse to their nodes, a star a default in operand position and a product between operands`() {
            val document = clean("percent: #int & 0..100\ntheme: *\"light\" | \"dark\"\nrest: 90s")
            val percent = assertIs<MeetChain>(document.fieldNamed("percent").value).operands
            assertIs<Reference>(percent[0])
            assertIs<Range>(percent[1])
            val theme = assertIs<DisjunctionChain>(document.fieldNamed("theme").value).arms
            assertIs<DefaultMark>(theme[0])
            assertIs<StringLiteral>(theme[1])
            assertEquals("s", assertIs<QuantityLiteral>(document.fieldNamed("rest").value).unit)
            val stars = valueOf<DisjunctionChain>("a: x | *y").arms
            assertIs<Reference>(stars[0])
            assertIs<DefaultMark>(stars[1])
            assertEquals(BinaryOp.MULTIPLY, valueOf<Binary>("a: x * y").operator)
        }

        @Test
        fun `a chain of one operator is one list, and another operator ends it`() {
            assertEquals(4, valueOf<MeetChain>("a: w & x & y & z").operands.size)
            val arms = valueOf<DisjunctionChain>("a: *v | w | x & y | z").arms
            assertEquals(4, arms.size)
            assertIs<DefaultMark>(arms[0])
            assertIs<MeetChain>(arms[2])
        }

        @Test
        fun `a quoted name after a dot is the name it spells, NFC as a key is`() {
            assertEquals(listOf("b-c", "é", "b"), listOf("a: m.\"b-c\"", "a: m.\"é\"", "a: m.b").map { valueOf<Member>(it).name })
        }

        @Test
        fun `a power binds tighter than a prefix and groups to the right, and a superscript is a postfix power`() {
            assertEquals(BinaryOp.POWER, assertIs<Binary>(valueOf<Unary>("a: -2^2").operand).operator)
            assertEquals(BinaryOp.POWER, assertIs<Binary>(valueOf<Binary>("a: 2^3^2").right).operator)
            assertIs<Unary>(assertIs<Group>(valueOf<Binary>("a: 2^(-2)").right).inner)
            assertEquals(BinaryOp.MULTIPLY, valueOf<Binary>("a: 2 * 3^2").operator)
            val square = valueOf<Binary>("a: x²")
            assertEquals(BinaryOp.POWER, square.operator)
            assertEquals("2", assertIs<IntegerLiteral>(square.right).digits)
            assertIs<Call>(valueOf<Binary>("a: f(x)²").left)
            assertIs<Member>(valueOf<Binary>("a: a.b²").left)
            assertIs<Unary>(valueOf<Binary>("a: 10⁻³").right)
            assertIs<Unary>(value("a: -x²"), "the prefix applies to the power")
            assertIs<QuantityLiteral>(value("a: 90s²"), "a unit's superscript is the unit's")
            assertIs<Binary>(value("a: (90s)²"))
        }

        @Test
        fun `a sign begins no operand right after an operator that binds as tightly as a range, and is said to be bracketed`() {
            fun said(source: String): List<String> = parsed(source).errors.map { it.message }
            assertEquals(listOf("a sign begins no operand right after `+` — write `+ (-3)`"), said("a: x + -3"))
            assertEquals(listOf("a sign begins no operand right after `^` — write `^(-2)`"), said("a: x ^ -2"))
            assertEquals(listOf("a sign begins no operand right after `..` — write `..(-1)`"), said("a: 0..-1"))
            assertEquals(listOf("a sign begins no operand right after `..` — write `..(-1)`"), said("a: ..-1"))
            assertIs<Ternary>(value("a: t < -1 ? -968 : 0"))
        }

        @Test
        fun `a superscript apart from its base is a malformed entry`() {
            val document = parsed("a: x ²")
            assertEquals(listOf(ErrorCode.SYNTAX), document.errors.map { it.code })
            assertTrue(document.fieldNamed("a").isMalformed)
        }
    }

    @Nested
    inner class Units {
        /** The digits, the unit and its terms of the quantity [source] writes. */
        private fun unitOf(source: String): Triple<String, String, List<UnitTerm>> {
            val written = "a: $source"
            val quantity = valueOf<QuantityLiteral>(written)
            return Triple(written.at(quantity.number.span), quantity.unit, quantity.terms)
        }

        @Test
        fun `a unit is what follows its number that the grammar does not read there, glued or after a space`() {
            assertEquals(Triple("250", "g", listOf(UnitTerm("g", 1))), unitOf("250g"))
            assertEquals(Triple("1_500", "ms", listOf(UnitTerm("ms", 1))), unitOf("1_500ms"))
            assertEquals(Triple("12.5", "cm", listOf(UnitTerm("cm", 1))), unitOf("12.5 cm"))
            assertEquals(Triple("40", "%", listOf(UnitTerm("%", 1))), unitOf("40%"))
            assertEquals(Triple("40", "%", listOf(UnitTerm("%", 1))), unitOf("40 %"))
            assertEquals(Triple("100", "°C", listOf(UnitTerm("°C", 1))), unitOf("100°C"))
            assertEquals(Triple("90", "°", listOf(UnitTerm("°", 1))), unitOf("90°"))
            assertEquals(Triple("30", "分", listOf(UnitTerm("分", 1))), unitOf("30分"))
            assertEquals(Triple("12", "m²", listOf(UnitTerm("m", 2))), unitOf("12m²"))
            assertEquals(Triple("1", "s⁻¹", listOf(UnitTerm("s", -1))), unitOf("1s⁻¹"))
            assertEquals(Triple("9.81", "m/s²", listOf(UnitTerm("m", 1), UnitTerm("s", -2))), unitOf("9.81 m/s²"))
            assertEquals(Triple("5", "N·m", listOf(UnitTerm("N", 1), UnitTerm("m", 1))), unitOf("5N·m"))
            val below = listOf(UnitTerm("W", 1), UnitTerm("m", -2), UnitTerm("K", -1))
            assertEquals(below, unitOf("3W/m²·K").third, "all that follows the `/` is below it")
            assertEquals(BinaryOp.REMAINDER, valueOf<Binary>("a: 40 % 3").operator, "an operator with an operand after it is the grammar's")
            assertEquals(BinaryOp.MULTIPLY, valueOf<Binary>("a: 40% * 2").operator)
            assertEquals(BinaryOp.DIVIDE, valueOf<Binary>("a: 30min/2").operator)
            assertEquals(BinaryOp.DIVIDE, valueOf<Binary>("a: 90s / n").operator)
            assertIs<IntegerLiteral>(clean("a: 5\nkm: 3").fieldNamed("a").value, "a unit begins on its number's line")
        }

        @Test
        fun `a unit's spelling is read as a quantity in it would be`() {
            assertEquals(listOf(UnitTerm("km", 1), UnitTerm("h", -1)), parseUnit("km/h"))
            assertEquals(listOf(UnitTerm("kg", 1), UnitTerm("m", 1), UnitTerm("s", -2)), parseUnit("kg·m/s²"))
            assertEquals(listOf(UnitTerm("%", 1)), parseUnit("%"))
            assertNull(parseUnit("m/s/s"), "a unit has one slash")
            // A unit's text begins with its name: digits or a point before it make it no unit.
            for (text in listOf("2", "e6", "2m", ".5m", "0m", "_m", "·m", "m·", "00s", "23km/h")) assertNull(parseUnit(text), text)
        }

        @Test
        fun `a unit's text is the whole text, nothing may follow it, not even a comment or a space`() {
            for (text in listOf("s // a comment", "s\n", "s ", "km/h//", " s", "km h")) assertNull(parseUnit(text), text)
        }
    }

    @Nested
    inner class Recovery {
        @ParameterizedTest
        @ValueSource(strings = ["gift\n", "main-course: 1\n", "tls { port: 443 }", "a ?= 1"])
        fun `a malformed entry binds its field as ⊥, with its one error`(source: String) {
            val document = parsed(source)
            assertEquals(document.errors.single(), assertIs<Invalid>(assertIs<Field>(document.entries.single()).value).error)
        }

        @ParameterizedTest
        @ValueSource(strings = ["a: 1\n#\nb: 2", "a: 1\n]]]\nb: 2", "a: 1\n?: \nb: 2", "a: 1\n@: {}\nb: 2", "a: 1\n)\nb: 2"])
        fun `the entries after a mistake are read`(source: String) {
            assertEquals(listOf("a", "b"), parsed(source).names())
        }

        @Test
        fun `an entry reports its own trailing text, unless its value left the grammar inside`() {
            assertIs<Invalid>(parsed("p: { b: 1 } a + 1\nq: 2").fieldNamed("p").value, "after a well-formed value, the entry's own error")
            val document = parsed("p: { b: p.}a + 1 }\nq: 2")
            assertEquals(document.errors.single(), assertIs<Invalid>(document.fieldNamed("p").value).error)
            assertIs<IntegerLiteral>(document.fieldNamed("q").value)
        }

        @Test
        fun `a closer that closes an open bracket ends the container opened inside it`() {
            val document = parsed("x: [{a: 1, b: 2]\ny: 3")
            assertEquals(2, document.errors.size, document.errors.toString())
            assertIs<Invalid>(document.fieldNamed("x").value, "a list with a malformed item")
            assertIs<IntegerLiteral>(document.fieldNamed("y").value)
        }

        @Test
        fun `a closer that closes nothing is stepped over`() {
            val document = parsed("s: { a: 1 ] }\nx: [1 }]\ny: 2")
            assertEquals(listOf("s", "x", "y"), document.names())
            assertIs<IntegerLiteral>(document.fieldNamed("y").value)
        }

        @Test
        fun `a doc comment in a list is a malformed item, so the list is ⊥ with its error`() {
            val document = parsed("xs: [\n  /// first\n  1\n]")
            assertEquals(document.errors.single(), assertIs<Invalid>(document.fieldNamed("xs").value).error)
        }

        @Test
        fun `a struct whose every entry is malformed is ⊥ with the first error`() {
            val document = parsed("x: { a b, c d }")
            assertEquals(document.errors.first(), assertIs<Invalid>(document.fieldNamed("x").value).error)
            assertIs<StructLiteral>(parsed("x: { a b, c: 1 }").fieldNamed("x").value, "one well-formed entry keeps it a struct")
        }

        @Test
        fun `a template's entry is read whole before its place is judged`() {
            val template = parsed("x: { for k in y { #d: 1, e: k } }")
            val body = assertIs<ForEntry>(assertIs<StructLiteral>(template.fieldNamed("x").value).entries.single()).body
            assertEquals(listOf("e"), body.entries.names())
        }

        @Test
        fun `a sequence refuses a definition at its sigil, before reading what it holds`() {
            val document = parsed("x: [a: 2, #d?: 1]")
            assertEquals(1, document.errors.size)
            assertEquals(1, assertIs<SequenceLiteral>(document.fieldNamed("x").value).entries.size)
        }

        @Test
        fun `an error says what it expected and what it found, and where, an interpolation's where it is written, as its entry's`() {
            fun at(source: String) = parsed(source).errors.map { Triple(it.message, it.span.line, it.span.column) }
            assertEquals(listOf(Triple("a value is missing before `]`", 1, 4)), at("a: ]"))
            assertEquals(listOf(Triple("a value is missing before `%`", 1, 10)), at("x: \"a \${ % } b\""))
            val source = "a: \"x \${n +}\"\nb: 2"
            val document = parsed(source)
            assertEquals(source.indexOf('}'), document.errors.single().span.start)
            assertTrue(document.fieldNamed("a").isMalformed)
            assertIs<IntegerLiteral>(document.fieldNamed("b").value)
        }

        @Test
        fun `an error names a lookalike in the name where it is placed, or else in the name just before it`() {
            fun said(source: String) = parsed(source).errors.single().message
            val colon = "U+FF1A `：` resembles `:`, and is not it"
            assertEquals("a `:` is missing between `a：` and `1` — $colon", said("a： 1"))
            assertEquals("`a：1` needs a value — write `a：1: <value>` — $colon", said("a：1"))
            assertEquals("a `,` or a line break is missing before `#` — U+2026 `…` resembles `...`, and is not it", said("x: [1, …#int]"))
            assertEquals("a `,` or a line break is missing before `＜` — U+FF1C `＜` resembles `<`, and is not it", said("x: a ＜ b"))
            assertEquals("a `,` or a line break is missing before `2`", said("x: [\"a：\" 2]"), "a string's text is the author's")
        }
    }

    @Nested
    inner class Depth {
        @Test
        fun `a source past the depth budget costs its own entry, and the fragment is read on`() {
            // Each parser recursion is charged to `depth`, so the budget fires before a small stack can (SPEC §11).
            for (deep in listOf(
                "a: " + "(".repeat(20_000) + "1" + ")".repeat(20_000),
                "a: " + "[".repeat(20_000) + "1" + "]".repeat(20_000),
                "a: " + "{ b: ".repeat(20_000) + "1" + " }".repeat(20_000),
                // A list item that stops at an inner `}` is not read again where it is.
                "a: [" + "{ b: ".repeat(20_000) + "1" + " }".repeat(20_000) + "]",
                "a: " + "-".repeat(20_000) + "1",
                "a: x" + ".b".repeat(20_000),
                "a: " + "true ? 1 : ".repeat(20_000) + "1",
                "a: " + "f(".repeat(20_000) + "1" + ")".repeat(20_000),
                "a: " + "2^".repeat(20_000) + "1",
            )) {
                val codes = onStack { loadOne(deep + "\nb: 1 + \"x\"").codes() }
                assertEquals(listOf(ErrorCode.BUDGET_DEPTH, ErrorCode.TYPE_MISMATCH), codes.sortedBy { it.text }, deep.take(12))
            }
        }

        @Test
        fun `a stack that gives out before the budget leaves the tree the budget would`() {
            // Unbudgeted, the stack gives out and `Parser.rootEntry` rereads at half that depth: only the message differs.
            val deep = "{ a: ".repeat(200_000) + "1" + " }".repeat(200_000)

            // A parse's root entries by name, a malformed field's marked ⊥, and what it said.
            fun read(source: String, depth: Int): Pair<List<String>, List<TreadleError>> {
                val said = Errors()
                val document = Parser.read(Fragment("t", source), said, Budgets(depth = depth)).document
                val entries = document.entries.map { entry ->
                    if (entry is Field) {
                        (entry.key as NameKey).name + if (entry.isMalformed) " ⊥" else ""
                    } else {
                        "$entry"
                    }
                }
                return entries to said.all
            }
            for (source in listOf(
                "x: $deep\ny: 7",
                "/// documented\nx: [$deep]\ny: 7",
                "x: \"\${$deep}\"\ny: 7",
                // An error said before the depth ran out, or by the lexer, is said once, not once a read.
                "x: (*1) + $deep\ny: 7",
                "x: { a: 1 1, b: $deep }\ny: 7",
                "x: { a: \u0007, b: $deep }\ny: 7",
            )) {
                val (budgetTree, budgetSaid) = read(source, Budgets.DEFAULT.depth)
                val (hostTree, hostSaid) = read(source, Int.MAX_VALUE)
                assertEquals(budgetTree, hostTree, source.take(20))
                assertEquals(budgetSaid.map { it.code }, hostSaid.map { it.code }, source.take(20))
                // Where the entry said no other error first, the depth's error says what ran out.
                val depth = hostSaid.filter { it.code == ErrorCode.BUDGET_DEPTH }
                assertTrue(depth.all { it.message == "this text nests deeper than this host's stack allows" }, source.take(20))
            }
            // A field reading the malformed one is ⊥ quietly, not an unknown name.
            val evaluation = loadOne("x: $deep\nw: x\ny: 7", options = LoadOptions(budgets = Budgets(depth = Int.MAX_VALUE)))
            assertEquals(listOf(ErrorCode.BUDGET_DEPTH), evaluation.codes())
        }

        @Test
        fun `a reread at half the depth says what a read to that depth says`() {
            // An error every hundred levels: what the read the stack cut short said past the reread's depth is forgotten.
            val levels = 100_000
            val source =
                "x: " + (0 until levels).joinToString("") { if (it % 100 == 0) "{ e: 1 1, a: " else "{ a: " } + "1" + " }".repeat(levels)
            val cutSaid = Errors()
            val cut = assertNotNull(onStack { Parser.read(Fragment("t", source), cutSaid, Budgets(depth = Int.MAX_VALUE)) }.cutAtDepth)
            val budgetSaid = Errors()
            Parser.read(Fragment("t", source), budgetSaid, Budgets(depth = cut))
            fun errors(said: Errors) = said.all.filter { it.code == ErrorCode.SYNTAX }.map { it.span.start }
            assertTrue(errors(budgetSaid).isNotEmpty())
            assertEquals(errors(budgetSaid), errors(cutSaid))
        }
    }
}
