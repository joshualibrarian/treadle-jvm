package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.patternText
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.quotedKey

/** Where a field is with the closed shapes its container has met. */
internal sealed interface Admission {
    data object Open : Admission

    data object Admitted : Admission

    /** Refused by closed shapes, the first at [shape], naming [named] and admitting by [keyRules], at [place] where it was refused, reading
     * [body] there. */
    data class Pending(
        val shape: Span,
        val named: Set<String>,
        val keyRules: List<KeyRule>,
        val place: String? = null,
        val body: Span? = Thunk.bodyRead(),
    ) : Admission {
        /** The field [key], written as [field], refused: its fault where the container that refused it holds it (SPEC §4.2, §12.2). */
        fun refusing(key: String, field: Binding): TreadleError {
            val refused = listOf(TreadleError.Related("the shape", shape))
            val error = TreadleError(ErrorCode.FIELD_NOT_ALLOWED, field.span, refused, hint = ::admits) { "its shape has no such field" }
            return (place?.let(error::about) ?: error).judgingField().refusing(key).copy(body = body)
        }

        /** What the shapes admit, as a refusal says it. */
        private fun admits(): String {
            val rules = keyRules.map { admittedBy(it.predicate) }.distinct().joinToString(" or ")
            val admitted = listOf(listed(named.map(::quotedKey)), rules).filter { it.isNotEmpty() }
            return if (admitted.isEmpty()) "it admits none" else "it admits only ${admitted.joinToString(" and ")}"
        }
    }

    infix fun join(other: Admission): Admission = when {
        this == Admitted || other == Admitted -> Admitted
        this is Pending && other is Pending ->
            Pending(
                shape,
                named + other.named,
                keyRules + other.keyRules.filter { it !in keyRules },
                place ?: other.place,
                body ?: other.body,
            )
        this is Pending -> this
        other is Pending -> other
        else -> Open
    }
}

/** One of a shape's key rules: a field the shape does not name that [predicate] admits must satisfy its shape (SPEC §4.2). */
public class KeyRule internal constructor(
    public val predicate: KeyPredicate,
    /** Null for top: admitted and unchecked. */
    internal val shapeThunk: Thunk?,
    public val span: Span = Span.SYNTHETIC,
    /** The literal that wrote it: of each literal's rules, the first to admit a name applies (SPEC §4.2). */
    internal val sourceLiteral: LiteralId? = null,
    internal val readInContainer: ContainerReader? = null,
    /** The rule this one is what constrains of, beneath an edit (SPEC §9); null for a rule as written. */
    internal val origin: KeyRule? = null,
) {
    /** What an admitted field must satisfy; null for `_`, anything. */
    public val shape: Value? get() = shapeThunk?.let(::forced)

    override fun equals(other: Any?): Boolean =
        this === other || other is KeyRule && predicate == other.predicate && shapeThunk == other.shapeThunk && span == other.span &&
            sourceLiteral == other.sourceLiteral && readInContainer == other.readInContainer

    override fun hashCode(): Int = hashOf(predicate, shapeThunk, span, sourceLiteral, readInContainer)

    override fun toString(): String = "${predicate.spelling}: ${shapeThunk?.shown ?: "_"}"
}

/** A literal as it was bound, by identity, and the names it writes, which its own key rules leave to it (SPEC §4.2). */
internal class LiteralId(val names: () -> Set<String> = { emptySet() })

/** Which field names a key rule admits. */
public sealed interface KeyPredicate {
    /** `_`: every name. */
    public data object AnyKey : KeyPredicate

    /** `` pattern`p` ``: the names [pattern] matches. */
    public class Matching internal constructor(public val pattern: Pattern) : KeyPredicate {
        override fun equals(other: Any?): Boolean = this === other || other is Matching && pattern == other.pattern

        override fun hashCode(): Int = pattern.hashCode()

        override fun toString(): String = spelling
    }

    /** `` !pattern`p` ``: the names [pattern] does not match. */
    public class Excluding internal constructor(public val pattern: Pattern) : KeyPredicate {
        override fun equals(other: Any?): Boolean = this === other || other is Excluding && pattern == other.pattern

        override fun hashCode(): Int = pattern.hashCode()

        override fun toString(): String = spelling
    }

    /** `(~a)`: the keys of [axis], a facet's, those it lists or its pattern matches, or a measure's, the names that spell a unit of its
     * dimension, as [spelled] gives a name's (SPEC §6.1, §6.3). */
    public class AxisKeys internal constructor(public val axis: Axis, internal val spelled: (String) -> Map<String, Int>? = { null }) :
        KeyPredicate {
        override fun equals(other: Any?): Boolean = this === other || other is AxisKeys && axis == other.axis

        override fun hashCode(): Int = axis.hashCode()

        override fun toString(): String = spelling
    }
}

/** The names a key rule admits, as `field-not-allowed` lists them. */
private fun admittedBy(predicate: KeyPredicate): String = when (predicate) {
    KeyPredicate.AnyKey -> "any name"
    is KeyPredicate.Matching -> "names matching ${patternText(predicate.pattern.source)}"
    is KeyPredicate.Excluding -> "names not matching ${patternText(predicate.pattern.source)}"
    is KeyPredicate.AxisKeys -> "${if (predicate.axis is Axis.Measure) "units" else "keys"} of ${quoted("~${predicate.axis.name}")}"
}

/** A key rule's test as written: `_`, `` pattern`p` ``, `` !pattern`p` `` or `(~f)`. */
internal val KeyPredicate.spelling: String
    get() = when (this) {
        KeyPredicate.AnyKey -> "_"
        is KeyPredicate.Matching -> patternText(pattern.source)
        is KeyPredicate.Excluding -> "!" + patternText(pattern.source)
        is KeyPredicate.AxisKeys -> "(~${axis.name})"
    }

/** Whether [key] is a name the predicate admits, a pattern's match charged to [budget]. */
internal fun KeyPredicate.matches(key: String, budget: Budget): Boolean = when (this) {
    KeyPredicate.AnyKey -> true
    is KeyPredicate.Matching -> pattern.matches(key, budget)
    is KeyPredicate.Excluding -> !pattern.matches(key, budget)
    is KeyPredicate.AxisKeys -> when (axis) {
        is Axis.Facet -> axis.admits(key, budget)
        is Axis.Measure -> spelled(key) == axis.dimension
    }
}
