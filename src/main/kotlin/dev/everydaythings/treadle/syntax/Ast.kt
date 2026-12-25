package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.UnstableTreadleApi
import java.math.BigInteger

/** The value literals a bare key may not be (SPEC §2.3): `"true": …` names a field, and `true: …` is refused. */
internal val PREDECLARED_CONSTANTS: Set<String> = setOf("true", "false", "null")

/** The primitive types' names, which no document declares (SPEC §2.3). */
internal val PRIMITIVE_TYPE_NAMES: Set<String> = setOf("int", "rational", "float", "string", "pattern", "instant", "color", "function")

/** The tag of `` pattern`…` `` (SPEC §8.2), which a key rule's key is written with too (SPEC §4.2). */
internal const val PATTERN_TAG: String = "pattern"

/** The tag of `` instant`…` `` (SPEC §8.3). */
internal const val INSTANT_TAG: String = "instant"

/** The tag of `` color`…` `` (SPEC §8.4). */
internal const val COLOR_TAG: String = "color"

/** The tags the language gives a parser (SPEC §8.1). */
internal val CORE_TAGS: Set<String> = setOf(PATTERN_TAG, INSTANT_TAG, COLOR_TAG)

/** A node of the syntax tree. */
@UnstableTreadleApi
public sealed interface Node {
    public val span: Span
}

@UnstableTreadleApi
public sealed interface Expr : Node

/** A number as written: an integer or a float literal. */
@UnstableTreadleApi
public sealed interface NumberLiteral : Expr

/** An integer literal, as its significant [digits]: built into a number only once its length is judged (SPEC §11). */
@UnstableTreadleApi
public data class IntegerLiteral(val digits: String, override val span: Span) : NumberLiteral {
    public fun toBigInteger(): BigInteger = BigInteger(digits)
}

@UnstableTreadleApi
public data class FloatLiteral(val value: Double, override val span: Span) : NumberLiteral

/** A number in a unit, as written: [number] spanning its digits, [unit] its text (SPEC §6.2). */
@UnstableTreadleApi
public data class QuantityLiteral(
    val number: NumberLiteral,
    val unit: String,
    /** The unit names it is made of, each to its power, in the order written. */
    val terms: List<UnitTerm>,
    /** Where the unit is written, after the digits. */
    val unitSpan: Span,
    override val span: Span,
) : Expr

/** A string, as text and the interpolations between it. */
@UnstableTreadleApi
public data class StringLiteral(val parts: List<Part>, override val span: Span) : Expr {
    /** Its text where it interpolates nothing; null otherwise. */
    public val literal: String? get() = (parts.singleOrNull() as? Part.Text)?.text ?: if (parts.isEmpty()) "" else null

    @UnstableTreadleApi
    public sealed interface Part {
        @UnstableTreadleApi
        public data class Text(val text: String) : Part

        /** `${expression}`, written at [span] from its `$` through its `}`. */
        @UnstableTreadleApi
        public data class Interpolation(val expression: Expr, val span: Span) : Part
    }
}

/** A name; [isDefinition] for one written with `#`, which is another namespace. */
@UnstableTreadleApi
public data class Reference(val name: String, val isDefinition: Boolean, override val span: Span) : Expr

/** `$name`: what the host answers for the oracle [name] (SPEC §10.2). */
@UnstableTreadleApi
public data class OracleRead(val name: String, override val span: Span) : Expr

/** `` tag`payload` ``: the tag and where it is written, and the payload, interpolated, then read by the tag's parser (SPEC §8.1). */
@UnstableTreadleApi
public data class TaggedLiteral(val tag: String, val tagSpan: Span, val payload: Expr, override val span: Span) : Expr

/** `~duration` as a type (SPEC §6.2). */
@UnstableTreadleApi
public data class AxisType(val name: String, override val span: Span) : Expr

/** An expression the parser could not read, and the [error] that explains it, said there or earlier in its entry. */
@UnstableTreadleApi
public data class Invalid(
    val error: TreadleError,
    override val span: Span,
    /** For braces of only malformed entries, those entries, whose names they still write (SPEC §12.2). */
    val entries: List<Entry> = emptyList(),
) : Expr

/** A struct or a sequence literal. */
@UnstableTreadleApi
public sealed interface ContainerLiteral : Expr {
    public val entries: List<Entry>

    public fun withEntries(entries: List<Entry>): ContainerLiteral
}

/** Braces or brackets whose every entry is an annotation: they constrain nothing, and describe what they meet (SPEC §4.4). */
internal val ContainerLiteral.holdsOnlyAnnotations: Boolean get() = entries.isNotEmpty() && entries.all { it is Field && it.isAnnotation }

@UnstableTreadleApi
public data class StructLiteral(override val entries: List<Entry>, override val span: Span) : ContainerLiteral {
    override fun withEntries(entries: List<Entry>): StructLiteral = copy(entries = entries)
}

/** `[mix: …, fry: …]`: keyed, and ordered. */
@UnstableTreadleApi
public data class SequenceLiteral(override val entries: List<Entry>, override val span: Span) : ContainerLiteral {
    override fun withEntries(entries: List<Entry>): SequenceLiteral = copy(entries = entries)
}

/** `[1, 2, 3]`; a [tail] releases its length (SPEC §2.4). */
@UnstableTreadleApi
public data class ListLiteral(val items: List<Expr>, val tail: Expr?, override val span: Span) : Expr

/** A `for` or an `each`: its [body] for each element of [source] its [guard] admits, its variables bound to it (SPEC §7.2). */
@UnstableTreadleApi
public sealed interface Iteration : Node {
    public val keyVariable: Variable?
    public val valueVariable: Variable
    public val source: Expr
    public val guard: Expr?
    public val body: Expr

    /** A loop variable, and where it is written. */
    @UnstableTreadleApi
    public data class Variable(val name: String, val span: Span)
}

/** `each key, value in source if guard: body`, written only among a list's items, which it gives one item for each element (SPEC §7.2). */
@UnstableTreadleApi
public data class EachItem(
    override val keyVariable: Iteration.Variable?,
    override val valueVariable: Iteration.Variable,
    override val source: Expr,
    override val guard: Expr?,
    override val body: Expr,
    override val span: Span,
) : Expr,
    Iteration

@UnstableTreadleApi
public data class Unary(val operator: UnaryOp, val operand: Expr, override val span: Span) : Expr

@UnstableTreadleApi
public enum class UnaryOp { NOT, NEGATE }

/** `*x`: the default arm of a disjunction. */
@UnstableTreadleApi
public data class DefaultMark(val operand: Expr, override val span: Span) : Expr

@UnstableTreadleApi
public data class Binary(val operator: BinaryOp, val left: Expr, val right: Expr, override val span: Span) : Expr

/** `low..high`, or one open at an end, `low..` or `..high`: it writes a bound at least (SPEC §5.3). */
@UnstableTreadleApi
public data class Range(val low: Expr?, val high: Expr?, override val span: Span) : Expr

/** `a & b & c`, read as one list: one meet however it is grouped, and one level deep however long (SPEC §3.3, §11). */
@UnstableTreadleApi
public data class MeetChain(val operands: List<Expr>, override val span: Span) : Expr

/** `a | b | c`, read as one list of arms, one level deep however long (SPEC §3.4, §11). */
@UnstableTreadleApi
public data class DisjunctionChain(val arms: List<Expr>, override val span: Span) : Expr

/** `( … )`: what its parentheses hold, which is what it means; its span is the parentheses'. */
@UnstableTreadleApi
public data class Group(val inner: Expr, override val span: Span) : Expr

/** The binary operators, loosest first; `|` and `&` read as chains. */
@UnstableTreadleApi
public enum class BinaryOp(public val text: String) {
    OR("||"),
    AND("&&"),
    EQUAL("=="),
    NOT_EQUAL("!="),
    LESS("<"),
    GREATER(">"),
    LESS_OR_EQUAL("<="),
    GREATER_OR_EQUAL(">="),
    RANGE(".."),
    ADD("+"),
    SUBTRACT("-"),
    MULTIPLY("*"),
    DIVIDE("/"),
    REMAINDER("%"),
    POWER("^"),
    ;

    override fun toString(): String = text
}

/** `condition ? then : otherwise`, its `?` written at [questionSpan] and its `:` at [colonSpan]. */
@UnstableTreadleApi
public data class Ternary(
    val condition: Expr,
    val questionSpan: Span,
    val then: Expr,
    val colonSpan: Span,
    val otherwise: Expr,
    override val span: Span,
) : Expr

@UnstableTreadleApi
public data class Member(val base: Expr, val name: String, val nameSpan: Span, override val span: Span) : Expr

@UnstableTreadleApi
public data class Index(val base: Expr, val index: Expr, override val span: Span) : Expr

@UnstableTreadleApi
public data class Call(val base: Expr, val arguments: List<Expr>, override val span: Span) : Expr

/** `f(x, y): body`; [name] is the field that declares it. */
@UnstableTreadleApi
public data class FunctionLiteral(val name: String?, val parameters: List<Parameter>, val body: Expr, override val span: Span) : Expr {
    /** A parameter's name, and where it is written. */
    @UnstableTreadleApi
    public data class Parameter(val name: String, val span: Span)

    /** Its parameters' names, in order. */
    public val parameterNames: List<String> get() = parameters.map { it.name }
}

/** The body of a function the implementation or the host supplies, `math.ln` or a host's (SPEC §5.4, §10.2): never parsed. */
@UnstableTreadleApi
public data class BuiltIn(val name: String, override val span: Span) : Expr

/** An entry of a struct, a sequence or a fragment's root, of any kind. */
@UnstableTreadleApi
public sealed interface Entry : Node {
    /** Its `///` comments, which document it whatever its kind (SPEC §2.2). */
    public val docs: List<String>
}

@UnstableTreadleApi
public sealed interface Key : Node

/** `name:`, `"name":` or `#name:`. */
@UnstableTreadleApi
public data class NameKey(val name: String, val isDefinition: Boolean, override val span: Span) : Key

/** `(expression):`, a name computed when the field binds. */
@UnstableTreadleApi
public data class ComputedKey(val expression: Expr, override val span: Span) : Key

@ConsistentCopyVisibility
@UnstableTreadleApi
public data class Field internal constructor(
    val key: Key,
    val value: Expr,
    /** `@name:`, which says something of its container rather than being a field of it (SPEC §4.4). */
    val isAnnotation: Boolean,
    /** Where `name?:` writes its `?`, which releases a demand (SPEC §4.3); null where the field has none. */
    val optionalSpan: Span?,
    /** `name = value`, an edit (SPEC §9). */
    val isEdit: Boolean,
    override val docs: List<String>,
    override val span: Span,
    /** Its text left the grammar, and its value is the [Invalid] that says why; never because of an entry inside it (SPEC §12.2). */
    internal val isMalformed: Boolean = false,
) : Entry {
    /** `name?:`, which releases a demand (SPEC §4.3). */
    public val isOptional: Boolean get() = optionalSpan != null

    /** Its value left the grammar, as a malformed entry's does or braces of only malformed entries do: no shape judges it (SPEC §12.2). */
    internal val valueIsMalformed: Boolean get() = value is Invalid

    /** A field of its container by a name as written: no annotation, no definition, no computed key. */
    internal val isPlain: Boolean get() = plainName != null

    /** Its name, where it [isPlain]. */
    internal val plainName: String? get() = (key as? NameKey)?.takeIf { !isAnnotation && !it.isDefinition }?.name
}

/** `_: T`, `` pattern`p`: T `` or `` !pattern`p`: T ``: what a shape admits beyond the names it writes (SPEC §4.2). */
@UnstableTreadleApi
public data class KeyRuleEntry(
    val predicate: Predicate,
    /** Null for top: admitted and unchecked. */
    val shape: Expr?,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : Entry {
    @UnstableTreadleApi
    public sealed interface Predicate {
        @UnstableTreadleApi
        public data object AnyKey : Predicate

        @UnstableTreadleApi
        public data class Matching(val pattern: Expr) : Predicate

        /** `` !pattern`p` ``, its `!` written at [bangSpan]. */
        @UnstableTreadleApi
        public data class Excluding(val bangSpan: Span, val pattern: Expr) : Predicate
    }
}

/** `?name: { … }`: a shape that applies when the field [whenPresent] holds an answer (SPEC §4.3). */
@UnstableTreadleApi
public data class RequirementEntry(
    val whenPresent: String,
    val whenPresentSpan: Span,
    val shape: StructLiteral,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : Entry

/** A `for` or an `if` entry, whose [body]'s fields are generated where it is (SPEC §7.2, §7.3). */
@UnstableTreadleApi
public sealed interface GeneratorEntry : Entry {
    public val body: StructLiteral
}

/** `for key, value in source if guard { … }`. */
@UnstableTreadleApi
public data class ForEntry(
    override val keyVariable: Iteration.Variable?,
    override val valueVariable: Iteration.Variable,
    override val source: Expr,
    override val guard: Expr?,
    override val body: StructLiteral,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : GeneratorEntry,
    Iteration

/** `if condition { … }`. */
@UnstableTreadleApi
public data class IfEntry(
    val condition: Expr,
    override val body: StructLiteral,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : GeneratorEntry

/** `~name: value` at a fragment's root: a string selects that key of a facet; anything else declares the axis (SPEC §6). */
@UnstableTreadleApi
public sealed interface AxisEntry : Entry {
    public val name: String
    public val nameSpan: Span

    @UnstableTreadleApi
    public data class Declaration(
        override val name: String,
        override val nameSpan: Span,
        val value: Expr,
        override val span: Span,
        override val docs: List<String> = emptyList(),
    ) : AxisEntry

    @UnstableTreadleApi
    public data class Selection(
        override val name: String,
        override val nameSpan: Span,
        val key: String,
        override val span: Span,
        override val docs: List<String> = emptyList(),
    ) : AxisEntry
}

/** `$name: shape`: an oracle the host answers, and what its answer must satisfy (SPEC §10.3). */
@UnstableTreadleApi
public data class ContractEntry(
    val name: String,
    val nameSpan: Span,
    val shape: Expr,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : Entry

/** `use bundle` (SPEC §2.8). */
@UnstableTreadleApi
public data class UseEntry(
    val bundle: String,
    val bundleSpan: Span,
    override val span: Span,
    override val docs: List<String> = emptyList(),
) : Entry

/** A parsed fragment, with what its parse said. */
@UnstableTreadleApi
public data class Document(val entries: List<Entry>, override val span: Span, val errors: List<TreadleError> = emptyList()) : Node
