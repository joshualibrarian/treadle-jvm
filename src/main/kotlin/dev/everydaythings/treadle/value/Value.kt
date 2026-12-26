package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.HostFunction
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.nestedTooDeep
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.number.nearestDouble
import dev.everydaythings.treadle.pathThen
import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.withinHostStack
import java.math.BigInteger

/** Who speaks a value (SPEC §3.2): a shape offered for claims to satisfy, or what a document asserts. */
public enum class Role {
    VOCABULARY,
    CLAIM,
    ;

    internal infix fun meet(other: Role): Role = if (this == CLAIM || other == CLAIM) CLAIM else VOCABULARY
}

/** The predeclared primitive types (SPEC §2.3), each written with its `#`. */
public enum class PrimitiveType(public val label: String) {
    INT("int"),
    RATIONAL("rational"),
    FLOAT("float"),
    STRING("string"),
    PATTERN("pattern"),
    INSTANT("instant"),
    COLOR("color"),
    FUNCTION("function"),
    ;

    /** The type as a document writes it, with its `#`. */
    internal val spelled: String get() = "#$label"

    override fun toString(): String = label
}

/** A treadle value, in one lattice with `_`, constraints and ⊥ (SPEC §3.1); equal only to one alike, at its place, in its role. */
public sealed interface Value {
    /** Who speaks it: a shape, or a claim (SPEC §3.2). */
    public val role: Role

    /** Where it is written; [Span.SYNTHETIC] for a value no source wrote. */
    public val span: Span

    /** Whether it answers a demand: a value, rather than a shape still waiting for one (SPEC §4.3). */
    public val isAnswer: Boolean get() = withinHostStack({ answers }, overflowed = { false })
}

/** ⊥: a value that says what is wrong, where it was introduced (SPEC §3.1). */
public class Bottom internal constructor(
    public val error: TreadleError,
    /** Why the host's datum has no value, without the path a reading leads it with; null for any other ⊥ (SPEC §12.6). */
    internal val reason: String? = null,
) : Value {
    override val role: Role get() = Role.CLAIM
    override val span: Span get() = error.span

    /** This ⊥ saying [error] instead: what it is, but where or how it is said. */
    internal fun saying(error: TreadleError): Bottom = Bottom(error, reason)

    override fun equals(other: Any?): Boolean = this === other || other is Bottom && error == other.error

    override fun hashCode(): Int = error.hashCode()

    override fun toString(): String = "⊥(${error.message})"

    internal companion object {
        /** ⊥ saying [message] at [span], and [hint] after a dash. */
        fun of(
            code: ErrorCode,
            span: Span,
            message: String,
            related: List<TreadleError.Related> = emptyList(),
            hint: String? = null,
        ): Bottom = Bottom(
            if (hint == null) {
                TreadleError(code, message, span, related)
            } else {
                TreadleError(code, span, related, hint = { hint }) { message }
            },
        )

        /** A meet's verdict on the value of a field, said after the field's path (SPEC §12.2), and [hint] after a dash. */
        fun judging(
            code: ErrorCode,
            span: Span,
            message: String,
            related: List<TreadleError.Related> = emptyList(),
            hint: String? = null,
        ): Bottom = Bottom(TreadleError(code, span, related, hint = { hint }) { message }.judgingField())

        /** ⊥ holding [error], which every reader leaves unsaid (SPEC §12.2). */
        fun unsaid(error: TreadleError): Bottom = Bottom(error.silenced())
    }
}

/** `_`, which constrains nothing; braces of annotations alone are one carrying them (SPEC §4.4). */
public class Top internal constructor(
    /** What it says of itself, where braces of annotations alone wrote it (SPEC §4.4). */
    public val annotations: Map<String, Binding> = emptyMap(),
    /** The definitions it was written against (SPEC §4.5). */
    public val provenance: List<Definition> = emptyList(),
    override val span: Span,
    override val role: Role = Role.VOCABULARY,
    /** What it declares of the annotations of what it is met into, which judge each it comes to hold (SPEC §4.4). */
    internal val declares: Map<String, Binding> = emptyMap(),
) : Value {
    internal fun copy(
        annotations: Map<String, Binding> = this.annotations,
        provenance: List<Definition> = this.provenance,
        span: Span = this.span,
        role: Role = this.role,
        declares: Map<String, Binding> = this.declares,
    ): Top = Top(annotations, provenance, span, role, declares)

    override fun equals(other: Any?): Boolean = this === other ||
        other is Top && annotations == other.annotations && provenance == other.provenance && span == other.span && role == other.role &&
        declares == other.declares

    override fun hashCode(): Int = hashOf(annotations, provenance, span, role, declares)

    override fun toString(): String = valueText(this)
}

/** A shape's field computed from [names] the shape leaves open: no value until a container it is met into gives them (SPEC §3.5). */
public class Awaiting internal constructor(
    /** The names the shape leaves open that its value is computed from. */
    public val names: Set<String>,
    /** What the value, once there is one, must meet; null for nothing more. */
    public val constraint: Value? = null,
    /** What it says of itself (SPEC §4.4). */
    public val annotations: Map<String, Binding> = emptyMap(),
    /** The definitions it was written against (SPEC §4.5). */
    public val provenance: List<Definition> = emptyList(),
    /** Where the expression computing it is written, which tells one computed field from another (SPEC §3.4). */
    override val span: Span,
    override val role: Role = Role.VOCABULARY,
    /** What it declares of its annotations, which judge each it comes to hold (SPEC §4.4). */
    internal val declares: Map<String, Binding> = emptyMap(),
) : Value {
    internal fun copy(
        names: Set<String> = this.names,
        constraint: Value? = this.constraint,
        annotations: Map<String, Binding> = this.annotations,
        provenance: List<Definition> = this.provenance,
        span: Span = this.span,
        role: Role = this.role,
        declares: Map<String, Binding> = this.declares,
    ): Awaiting = Awaiting(names, constraint, annotations, provenance, span, role, declares)

    override fun equals(other: Any?): Boolean =
        this === other || other is Awaiting && names == other.names && constraint == other.constraint && span == other.span &&
            role == other.role && annotations == other.annotations && provenance == other.provenance && declares == other.declares

    override fun hashCode(): Int = hashOf(names, constraint, span, role, annotations, provenance, declares)

    override fun toString(): String = valueText(this)
}

/** What a value says of itself (SPEC §4.4): a container's annotations, or those braces of annotations alone give `_`; null for others. */
internal val Value.annotationBindings: Map<String, Binding>?
    get() = when (this) {
        is KeyedValue -> annotations
        is Top -> annotations
        is Awaiting -> annotations
        else -> null
    }

/** What a value declares of the annotations it comes to hold, a shape's own and those of the shapes it is or met (SPEC §4.4). */
internal val Value.declares: Map<String, Binding>
    get() = when (this) {
        is StructValue -> declares
        is SequenceValue -> declares
        is Top -> declares
        is Awaiting -> declares
        else -> emptyMap()
    }

/** A value with no parts: a number, a string, a boolean, null, an instant, a colour or a quantity. */
public sealed interface ScalarValue : Value

/** A number (SPEC §5.1): [exact] for an integer or a rational, null for a float; [value], its nearest double, ±Infinity past one. */
public class NumberValue internal constructor(
    public val value: Double,
    public val exact: Ratio?,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    init {
        require(exact != null || value.isFinite()) { "no float is an infinity or a NaN" }
    }

    /** An integer or a rational. */
    public val isExact: Boolean get() = exact != null

    /** An exact whole number. */
    public val isInteger: Boolean get() = exact != null && exact.isInteger

    /** A float: the nearest double is all it is. */
    public val isFloat: Boolean get() = exact == null

    internal fun copy(span: Span = this.span, role: Role = this.role): NumberValue = NumberValue(value, exact, span, role)

    override fun equals(other: Any?): Boolean = this === other ||
        other is NumberValue && value.compareTo(other.value) == 0 && exact == other.exact && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(value, exact, span, role)

    override fun toString(): String = valueText(this)

    internal companion object {
        fun integer(integer: BigInteger, span: Span = Span.SYNTHETIC, role: Role = Role.CLAIM): NumberValue =
            NumberValue(integer.toDouble(), Ratio.of(integer), span, role)

        fun integer(integer: Long, span: Span = Span.SYNTHETIC, role: Role = Role.CLAIM): NumberValue =
            integer(BigInteger.valueOf(integer), span, role)

        fun rational(numerator: BigInteger, denominator: BigInteger, span: Span = Span.SYNTHETIC, role: Role = Role.CLAIM): NumberValue =
            exactly(Ratio.of(numerator, denominator), span, role)

        fun exactly(ratio: Ratio, span: Span = Span.SYNTHETIC, role: Role = Role.CLAIM): NumberValue =
            NumberValue(nearestDouble(ratio), ratio, span, role)

        /** A float with no negative zero (SPEC §5.3), so it writes and exports alike everywhere. */
        fun float(value: Double, span: Span = Span.SYNTHETIC, role: Role = Role.CLAIM): NumberValue =
            NumberValue(if (value == 0.0) 0.0 else value, null, span, role)
    }
}

/** A string. */
public class StringValue internal constructor(
    public val value: String,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    internal fun copy(value: String = this.value, span: Span = this.span, role: Role = this.role): StringValue =
        StringValue(value, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is StringValue && value == other.value && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(value, span, role)

    override fun toString(): String = valueText(this)
}

/** `true` or `false`. */
public class BooleanValue internal constructor(
    public val value: Boolean,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): BooleanValue = BooleanValue(value, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is BooleanValue && value == other.value && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(value, span, role)

    override fun toString(): String = valueText(this)
}

/** `null`, a value of its own. */
public class NullValue internal constructor(override val span: Span, override val role: Role = Role.CLAIM) : ScalarValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): NullValue = NullValue(span, role)

    override fun equals(other: Any?): Boolean = this === other || other is NullValue && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(span, role)

    override fun toString(): String = valueText(this)
}

/** The farthest an instant lies from the epoch, either way: the years −271821 to 275760 (SPEC §8.3). */
private const val INSTANT_RANGE_MS: Long = 8_640_000_000_000_000L

/** The instants treadle holds, as a message says them. */
internal val INSTANT_RANGE_TEXT: String = "±${grouped(INSTANT_RANGE_MS)} ms from the epoch"

/** A point on the timeline, in milliseconds from the POSIX epoch (SPEC §8.3). */
public class InstantValue internal constructor(
    public val epochMillis: Long,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): InstantValue = InstantValue(epochMillis, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is InstantValue && epochMillis == other.epochMillis && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(epochMillis, span, role)

    override fun toString(): String = valueText(this)

    internal companion object {
        fun inRange(epochMillis: Long): Boolean = epochMillis in -INSTANT_RANGE_MS..INSTANT_RANGE_MS

        /** The instant at [epochMillis], or ⊥ at [span] saying [what] is past an instant's range (null: past a `Long`). */
        fun of(epochMillis: Long?, span: Span, what: String, role: Role = Role.CLAIM): Value =
            if (epochMillis != null && inRange(epochMillis)) {
                InstantValue(epochMillis, span, role)
            } else {
                Bottom.of(ErrorCode.OUT_OF_RANGE, span, "$what is past the instants treadle holds, $INSTANT_RANGE_TEXT")
            }
    }
}

/** A value a tag writes and holds by its canonical [text]: a colour, `#` and six lowercase hex digits, then two for alpha where it is not
 * 255 (SPEC §8.4), or a value of a host's own [tag] (SPEC §8.1). */
public class TaggedValue internal constructor(
    public val tag: String,
    public val text: String,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): TaggedValue = TaggedValue(tag, text, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is TaggedValue && tag == other.tag && text == other.text && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(tag, text, span, role)

    override fun toString(): String = valueText(this)
}

/** A number in a unit (SPEC §6.2): [units] each to its power, in the order they arose — `90km/h` is `km`¹ `h`⁻¹. */
public class QuantityValue internal constructor(
    public val number: NumberValue,
    public val units: List<UnitPart>,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    /** The unit as treadle writes it: `km/h`, `m²`, `°C`. */
    public val unit: String get() = unitText(units)

    /** Each base measure to its power: `km/h` is `{ length: 1, duration: -1 }`. */
    public val dimension: Map<String, Int> get() = dimensionOf(units)

    /** Each unit to its power, in the order they arose: `{ km: 1, h: -1 }`. */
    public val powers: Map<String, Int> get() = units.associateTo(linkedMapOf()) { it.unit.name to it.power }

    /** A place on its scale, in an offset or a logarithmic unit, rather than an amount. */
    internal val isPoint: Boolean get() = units.size == 1 && units[0].unit.kind != UnitKind.LINEAR

    internal val isLevel: Boolean get() = decade != null

    /** What one tenfold counts for, where it is a level. */
    internal val decade: Decade? get() = units.singleOrNull()?.unit?.decade

    internal fun copy(
        number: NumberValue = this.number,
        units: List<UnitPart> = this.units,
        span: Span = this.span,
        role: Role = this.role,
    ): QuantityValue = QuantityValue(number, units, span, role)

    override fun equals(other: Any?): Boolean = this === other ||
        other is QuantityValue && number == other.number && units == other.units && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(number, units, span, role)

    override fun toString(): String = valueText(this)
}

/** What constrains a value without holding fields: a type, a range, a pattern, a measure, or shapes kept together. */
public sealed interface ConstraintValue : Value

/** A primitive type as a value: `#int`. */
public class TypeValue internal constructor(
    public val type: PrimitiveType,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): TypeValue = TypeValue(type, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is TypeValue && type == other.type && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(type, span, role)

    override fun toString(): String = valueText(this)
}

/** The type of a host's own [tag], `#sku`, which admits exactly its values (SPEC §8.1). */
public class TagTypeValue internal constructor(
    public val tag: String,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): TagTypeValue = TagTypeValue(tag, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is TagTypeValue && tag == other.tag && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(tag, span, role)

    override fun toString(): String = valueText(this)
}

/** `low..high`, inclusive at both ends, or open at either: a bound at least (SPEC §5.3). */
public class RangeValue internal constructor(
    public val low: Value?,
    public val high: Value?,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): RangeValue = RangeValue(low, high, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is RangeValue && low == other.low && high == other.high && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(low, high, span, role)

    override fun toString(): String = valueText(this)
}

/** `` pattern`…` ``: a constraint on strings, or, as a `#pattern` field's value, a datum that answers (SPEC §8.2). */
public class PatternValue internal constructor(
    public val pattern: Pattern,
    /** A `#pattern` field's value, which answers it, rather than a constraint on strings. */
    public val isDatum: Boolean = false,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(isDatum: Boolean = this.isDatum, span: Span = this.span, role: Role = this.role): PatternValue =
        PatternValue(pattern, isDatum, span, role)

    override fun equals(other: Any?): Boolean = this === other ||
        other is PatternValue && pattern == other.pattern && isDatum == other.isDatum && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(pattern, isDatum, span, role)

    override fun toString(): String = valueText(this)
}

/** `~duration` as a type: any quantity of the measure's [dimension] (SPEC §6.2). */
public class MeasureValue internal constructor(
    public val name: String,
    public val dimension: Map<String, Int>,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): MeasureValue = MeasureValue(name, dimension, span, role)

    override fun equals(other: Any?): Boolean = this === other ||
        other is MeasureValue && name == other.name && dimension == other.dimension && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(name, dimension, span, role)

    override fun toString(): String = valueText(this)
}

/** An axis's key as a value, `~pressure.mmHg`, `~tone.casual`: a datum that exports and interpolates as its text (SPEC §6.1). */
public class AxisKeyValue internal constructor(
    /** The axis it was read from, without the `~`. */
    public val axis: String,
    /** Its text: a facet's key, or a unit's spelling, as a quantity writes it. */
    public val key: String,
    /** Of a unit, its dimension, so that it is a key of any measure of that dimension; null for a facet's key. */
    public val dimension: Map<String, Int>?,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
) : ScalarValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): AxisKeyValue = AxisKeyValue(axis, key, dimension, span, role)

    /** Whether it is [other]'s key: a unit of one spelling, or one facet's one key. */
    internal fun sameKey(other: AxisKeyValue): Boolean =
        key == other.key && (dimension != null) == (other.dimension != null) && (dimension != null || axis == other.axis)

    override fun equals(other: Any?): Boolean = this === other ||
        other is AxisKeyValue && axis == other.axis && key == other.key && dimension == other.dimension && span == other.span &&
        role == other.role

    override fun hashCode(): Int = hashOf(axis, key, dimension, span, role)

    override fun toString(): String = valueText(this)
}

/** `~name._`, any key of an axis: a measure's any unit of its dimension (SPEC §6.1). */
public class AxisKeysValue internal constructor(
    /** The axis, without the `~`. */
    public val axis: String,
    /** Of a measure, the dimension its keys' units measure; null for a facet. */
    public val dimension: Map<String, Int>?,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): AxisKeysValue = AxisKeysValue(axis, dimension, span, role)

    /** Whether [key] is one of these keys: the facet's own, or a unit of the measure's dimension. */
    internal fun admits(key: AxisKeyValue): Boolean = if (dimension ==
        null
    ) {
        key.dimension == null && key.axis == axis
    } else {
        key.dimension == dimension
    }

    /** Whether [other] holds the same keys: the same axis, or a measure of the same dimension. */
    internal fun sameKeys(other: AxisKeysValue): Boolean = axis == other.axis || dimension != null && dimension == other.dimension

    override fun equals(other: Any?): Boolean = this === other ||
        other is AxisKeysValue && axis == other.axis && dimension == other.dimension && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(axis, dimension, span, role)

    override fun toString(): String = valueText(this)
}

/** Constraints no single one can say, kept together: `#int & 0..59`. */
public class ConjunctionValue internal constructor(
    public val parts: List<Value>,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
) : ConstraintValue {
    internal fun copy(span: Span = this.span, role: Role = this.role): ConjunctionValue = ConjunctionValue(parts, span, role)

    override fun equals(other: Any?): Boolean =
        this === other || other is ConjunctionValue && parts == other.parts && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(parts, span, role)

    override fun toString(): String = valueText(this)
}

/** A struct or a sequence: fields by name, with the key rules, closedness and annotations shapes give them. */
public sealed interface KeyedValue : Value {
    /** Its fields, in order. */
    public val fields: Map<String, Binding>

    /** What it admits beyond the fields it names (SPEC §4.2). */
    public val keyRules: List<KeyRule>

    /** No fields beyond those it names and its key rules admit. */
    public val isClosed: Boolean

    /** What it says of itself (SPEC §4.4). */
    public val annotations: Map<String, Binding>

    /** What it says of each of its fields, by the field (SPEC §4.4). */
    public val fieldAnnotations: Map<String, Binding>
}

/** Where a claim's container sits in the bundle, by the field that holds it; null where none does, or it is not known. */
internal val KeyedValue.path: String?
    get() = when (this) {
        is StructValue -> path
        is SequenceValue -> path
    }

/** Of a shape a claim holds, the annotations the claim says of it (SPEC §4.4). */
internal val KeyedValue.saidByClaim: Set<String>
    get() = when (this) {
        is StructValue -> saidByClaim
        is SequenceValue -> saidByClaim
    }

/** What a claim says of the shape [this], where a claim holds it: the claim's, which a claim it meets keeps (SPEC §4.4). */
internal val KeyedValue.claimSays: Map<String, Binding>
    get() = if (saidByClaim.isEmpty()) emptyMap() else annotations.filterKeys { it in saidByClaim }

/** What claims say of [this]: a claim's own annotations, or what claims say of a shape they hold (SPEC §4.4). */
internal val Value.claimsSay: Map<String, Binding>
    get() = when {
        role != Role.VOCABULARY -> annotationBindings.orEmpty()
        this is KeyedValue -> claimSays
        else -> emptyMap()
    }

/** [this], of which a claim says the annotations under [keys]: of a shape the claim holds, they stay the claim's (SPEC §4.4). */
internal fun Value.saidByClaim(keys: Set<String>): Value = when {
    keys.isEmpty() || role != Role.VOCABULARY -> this
    this is StructValue -> copy(saidByClaim = saidByClaim + keys)
    this is SequenceValue -> copy(saidByClaim = saidByClaim + keys)
    else -> this
}

/** In a claim, where the first closed shape it met is written; null in a composition, or where it met none. */
internal val KeyedValue.closedBy: Span?
    get() = when (this) {
        is StructValue -> closedByShape
        is SequenceValue -> closedByShape
    }

/** Where the shape that refuses a field of [this] is written, which the refusal notes: a shape's own place, a claim's [closedBy]. */
internal val KeyedValue.refusingShapeAt: Span get() = if (role == Role.VOCABULARY) span else closedBy ?: Span.SYNTHETIC

/** A facet whose stamp placed fields in a struct under its [key], with the keys it lists, in order, where it lists them (SPEC §6.3). */
internal data class FacetStamp(val facet: String, val key: String, val order: List<String>?)

/** A struct: fields by name, met by name; [provenance] holds the definitions it was written against (SPEC §4.5). */
public class StructValue internal constructor(
    override val fields: Map<String, Binding>,
    override val keyRules: List<KeyRule> = emptyList(),
    override val isClosed: Boolean = false,
    override val annotations: Map<String, Binding> = emptyMap(),
    override val fieldAnnotations: Map<String, Binding> = emptyMap(),
    /** Its `?name: { … }` entries (SPEC §4.3). */
    public val conditionals: List<ConditionalRequirement> = emptyList(),
    /** The definitions it was written against, in the meet's order (SPEC §4.5); no part of equality, which its fields decide. */
    public val provenance: List<Definition> = emptyList(),
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
    /** The definitions written in it, by name without the `#`, in scope of what is met into it (SPEC §3.5, §4.1); no part of equality. */
    public val definitions: Map<String, Definition> = emptyMap(),
    /** A shape wrote it `{}`: the empty value, even with optional fields added; a claim holds it as data (SPEC §4.3). */
    public val isWrittenEmpty: Boolean = false,
    /** In a claim, the fields the shapes it met name, in their composition's order: its fields come in this order first (SPEC §3.3). */
    internal val shapeKeys: List<String> = emptyList(),
    /** The stamps that placed fields in it: of a facet that lists its keys, those fields come next, in its order (SPEC §3.3, §6.3). */
    internal val stamps: List<FacetStamp> = emptyList(),
    internal val closedByShape: Span? = null,
    /** In a claim, where it sits in the bundle, which names a definition's field read in it (SPEC §3.5); no part of equality. */
    internal val path: String? = null,
    /** Where an error notes it where it is written nowhere: where what a meet made it from is (SPEC §12.2). */
    internal val madeAt: Span? = null,
    /** Of a shape a claim holds, the annotations the claim says of it: the claim's, which a claim it meets keeps (SPEC §4.4). */
    internal val saidByClaim: Set<String> = emptySet(),
    /** What it declares of its annotations, a shape's own and those of the shapes it is or met, which judge each it comes to hold (SPEC §4.4). */
    internal val declares: Map<String, Binding> = emptyMap(),
) : KeyedValue {
    internal fun copy(
        fields: Map<String, Binding> = this.fields,
        keyRules: List<KeyRule> = this.keyRules,
        isClosed: Boolean = this.isClosed,
        annotations: Map<String, Binding> = this.annotations,
        fieldAnnotations: Map<String, Binding> = this.fieldAnnotations,
        conditionals: List<ConditionalRequirement> = this.conditionals,
        provenance: List<Definition> = this.provenance,
        span: Span = this.span,
        role: Role = this.role,
        definitions: Map<String, Definition> = this.definitions,
        isWrittenEmpty: Boolean = this.isWrittenEmpty,
        shapeKeys: List<String> = this.shapeKeys,
        stamps: List<FacetStamp> = this.stamps,
        closedByShape: Span? = this.closedByShape,
        path: String? = this.path,
        madeAt: Span? = this.madeAt,
        saidByClaim: Set<String> = this.saidByClaim,
        declares: Map<String, Binding> = this.declares,
    ): StructValue = StructValue(
        fields, keyRules, isClosed, annotations, fieldAnnotations, conditionals, provenance, span, role,
        definitions, isWrittenEmpty, shapeKeys, stamps, closedByShape, path, madeAt, saidByClaim, declares,
    )

    override fun equals(other: Any?): Boolean =
        this === other || other is StructValue && fields == other.fields && keyRules == other.keyRules && isClosed == other.isClosed &&
            annotations == other.annotations && fieldAnnotations == other.fieldAnnotations && conditionals == other.conditionals &&
            span == other.span && role == other.role && isWrittenEmpty == other.isWrittenEmpty && saidByClaim == other.saidByClaim &&
            declares == other.declares

    override fun hashCode(): Int =
        hashOf(fields, keyRules, isClosed, annotations, fieldAnnotations, conditionals, span, role, isWrittenEmpty, saidByClaim, declares)

    override fun toString(): String = (knownOf(fields).keys + keyRules.map { "${it.predicate.spelling}: …" }).joinToString(", ", "{", "}")
}

/** A sequence: fields by name in an order that is data (SPEC §2.4). */
public class SequenceValue internal constructor(
    override val fields: Map<String, Binding>,
    override val keyRules: List<KeyRule> = emptyList(),
    override val isClosed: Boolean = false,
    override val annotations: Map<String, Binding> = emptyMap(),
    override val fieldAnnotations: Map<String, Binding> = emptyMap(),
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
    /** A shape wrote it `[]`: the empty sequence. */
    public val isWrittenEmpty: Boolean = false,
    /** The orders the shapes it met declare its fields in (SPEC §3.3); null for one a literal writes. */
    internal val orders: List<List<String>>? = null,
    internal val closedByShape: Span? = null,
    /** In a claim, where it sits in the bundle, which names a definition's field read in it (SPEC §3.5); no part of equality. */
    internal val path: String? = null,
    /** Where an error notes it where it is written nowhere: where what a meet made it from is (SPEC §12.2). */
    internal val madeAt: Span? = null,
    /** Of a shape a claim holds, the annotations the claim says of it: the claim's, which a claim it meets keeps (SPEC §4.4). */
    internal val saidByClaim: Set<String> = emptySet(),
    /** What it declares of its annotations, a shape's own and those of the shapes it is or met, which judge each it comes to hold (SPEC §4.4). */
    internal val declares: Map<String, Binding> = emptyMap(),
) : KeyedValue {
    internal fun copy(
        fields: Map<String, Binding> = this.fields,
        keyRules: List<KeyRule> = this.keyRules,
        isClosed: Boolean = this.isClosed,
        annotations: Map<String, Binding> = this.annotations,
        fieldAnnotations: Map<String, Binding> = this.fieldAnnotations,
        span: Span = this.span,
        role: Role = this.role,
        isWrittenEmpty: Boolean = this.isWrittenEmpty,
        orders: List<List<String>>? = this.orders,
        closedByShape: Span? = this.closedByShape,
        path: String? = this.path,
        madeAt: Span? = this.madeAt,
        saidByClaim: Set<String> = this.saidByClaim,
        declares: Map<String, Binding> = this.declares,
    ): SequenceValue = SequenceValue(
        fields, keyRules, isClosed, annotations, fieldAnnotations, span, role, isWrittenEmpty, orders, closedByShape, path,
        madeAt, saidByClaim, declares,
    )

    override fun equals(other: Any?): Boolean =
        this === other || other is SequenceValue && fields == other.fields && keyRules == other.keyRules && isClosed == other.isClosed &&
            annotations == other.annotations && fieldAnnotations == other.fieldAnnotations && span == other.span && role == other.role &&
            isWrittenEmpty == other.isWrittenEmpty && orders == other.orders && saidByClaim == other.saidByClaim &&
            declares == other.declares

    override fun hashCode(): Int =
        hashOf(fields, keyRules, isClosed, annotations, fieldAnnotations, span, role, isWrittenEmpty, orders, saidByClaim, declares)

    override fun toString(): String = knownOf(fields).keys.joinToString(", ", "[", "]")
}

/** A list: items by position, so its length is part of its meaning unless a tail releases it (SPEC §2.4). */
public class ListValue internal constructor(
    internal val itemThunks: List<Thunk>,
    internal val tailThunk: Thunk? = null,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
    /** Where an error notes it where it is written nowhere: where what a meet made it from is (SPEC §12.2). */
    internal val madeAt: Span? = null,
    /** The definition a reference read it as, which names it where a disjunction lists it, as a struct's provenance does (SPEC §4.5). */
    internal val definition: String? = null,
) : Value {
    /** Its items, each read on first use. */
    public val items: List<Value> get() = itemThunks.map(::forced)

    /** What every item past [items] must satisfy; null where the list has exactly its items. */
    public val tail: Value? get() = tailThunk?.let(::forced)

    internal fun copy(
        itemThunks: List<Thunk> = this.itemThunks,
        tailThunk: Thunk? = this.tailThunk,
        span: Span = this.span,
        role: Role = this.role,
        madeAt: Span? = this.madeAt,
        definition: String? = this.definition,
    ): ListValue = ListValue(itemThunks, tailThunk, span, role, madeAt, definition)

    override fun equals(other: Any?): Boolean = this === other ||
        other is ListValue && itemThunks == other.itemThunks && tailThunk == other.tailThunk && span == other.span && role == other.role

    override fun hashCode(): Int = hashOf(itemThunks, tailThunk, span, role)

    override fun toString(): String = writtenOnce(this) {
        itemThunks.joinToString(", ", "[", (if (tailThunk != null) ", ..." else "") + "]") { it.shown }
    }
}

/** `a | b`, with `*` marking the default (SPEC §3.4). */
public class DisjunctionValue internal constructor(
    public val arms: List<Arm>,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.VOCABULARY,
    /** Where more than one arm is marked: there is no default, and reading one is ⊥ with this (SPEC §3.4). */
    internal val ambiguity: TreadleError? = null,
    /** Where an error notes its arms where they are written nowhere: where those it was narrowed or composed from are (SPEC §12.2). */
    internal val madeAt: Span? = null,
    /** Whether its arms, settled, all leave a field unanswered, which its demands are judged by its default (SPEC §3.4, §4.3). */
    internal val lacking: Boolean = false,
) : Value {
    /** A ⊥ an arm holds, said where it was: reading the disjunction is ⊥, saying nothing more, as a malformed arm does (SPEC §12.2). */
    internal val heldFault: TreadleError? by lazy { faultHeldIn(arms) }

    /** The arms `*` marks. */
    public val defaults: List<Arm> get() = arms.filter { it.isDefault }

    internal fun copy(
        arms: List<Arm> = this.arms,
        span: Span = this.span,
        role: Role = this.role,
        ambiguity: TreadleError? = this.ambiguity,
        madeAt: Span? = this.madeAt,
        lacking: Boolean = this.lacking,
    ): DisjunctionValue = DisjunctionValue(arms, span, role, ambiguity, madeAt, lacking)

    override fun equals(other: Any?): Boolean = this === other ||
        other is DisjunctionValue && arms == other.arms && span == other.span && role == other.role && ambiguity == other.ambiguity

    override fun hashCode(): Int = hashOf(arms, span, role, ambiguity)

    override fun toString(): String = writtenOnce(this) {
        arms.joinToString(" | ")
    }

    /** One alternative, and whether it is the default. */
    public class Arm internal constructor(
        internal val thunk: Thunk,
        /** Marked `*`. */
        public val isDefault: Boolean,
        /** For each way meets made it, how often it carries each written `*`, which decide its default (SPEC §3.4). */
        internal val marks: Set<Map<Marking, Int>> = emptySet(),
        /** The disjunction a written disjunction brought it in, which reflection names it by (SPEC §12.3). */
        internal val via: DisjunctionValue? = null,
    ) {
        /** The alternative, read on first use. */
        public val value: Value get() = forced(thunk)

        internal fun copy(isDefault: Boolean = this.isDefault, marks: Set<Map<Marking, Int>> = this.marks): Arm =
            Arm(thunk, isDefault, marks, via)

        override fun equals(other: Any?): Boolean =
            this === other || other is Arm && thunk == other.thunk && isDefault == other.isDefault && marks == other.marks

        override fun hashCode(): Int = hashOf(thunk, isDefault, marks)

        override fun toString(): String = (if (isDefault) "*" else "") + thunk.shown
    }
}

/** The `*` of one written disjunction: the arms it marks carry it, however they are met. */
internal class Marking

/** Thrown where an expression reads an oracle answered only at a run; caught where the field binds, which becomes a formula. Stackless. */
internal class WaitsForRun(
    /** The formula whose read waits, where what waits is one. */
    val formula: FormulaValue? = null,
    /** Where a name or a selection reads [formula] whole. */
    val readAt: Span? = null,
    /** What the load knows of a range whose bound waits: ⊥ for a value it excludes, which is refused at load (SPEC §10.4). */
    val refusing: ((Value) -> Bottom?)? = null,
) : RuntimeException(null, null, false, false)

/** A value waiting for a run: it reads an oracle the host answers only then (SPEC §10.4). */
public class FormulaValue internal constructor(
    internal val body: Expr,
    internal val scope: Scope,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
    /** What it met at load, checked at each run. */
    internal val constraints: List<Value> = emptyList(),
    /** The path of the field it is read for, which a run says what it finds in it under; no part of equality. */
    internal val path: String? = null,
    /** The formula a name it reads whole holds; no part of equality. */
    internal val readOf: FormulaValue? = null,
    /** The body a round or a call read where it was made, which a run reads it in; no part of equality (SPEC §12.2). */
    internal val inBody: Span? = Thunk.bodyRead(),
    /** A field a constant leaves out: what a run answers for it, read in place of [body]; no part of equality (SPEC §10.2). */
    internal val answeredAtRun: (() -> Value)? = null,
    /** The path of the field whose text [body] is, whatever field reads it: what its body alone finds is that field's (SPEC §12.2). */
    internal val writtenAt: String? = path,
    /** For a range whose bound waits, what the load knows of it: ⊥ for a value it excludes, which is refused at load (SPEC §10.4). */
    internal val refusing: ((Value) -> Bottom?)? = null,
    /** A claim's choice whose arms hold a formula: read at each run in place of [body], which decides it (SPEC §3.4, §10.4). */
    internal val choice: Value? = null,
) : Value {
    /** The formula as written: the one it reads whole, or itself. */
    internal val written: FormulaValue get() = readOf ?: this

    internal fun copy(
        span: Span = this.span,
        role: Role = this.role,
        constraints: List<Value> = this.constraints,
        path: String? = this.path,
    ): FormulaValue = FormulaValue(body, scope, span, role, constraints, path, readOf, inBody, answeredAtRun, writtenAt, refusing, choice)

    override fun equals(other: Any?): Boolean =
        this === other || other is FormulaValue && body == other.body && scope == other.scope && span == other.span && role == other.role &&
            constraints == other.constraints && choice === other.choice

    override fun hashCode(): Int = hashOf(body, scope, span, role, constraints)

    override fun toString(): String = valueText(this)
}

/** A function: a closure over its lexical scope, or one the host answers; [name] is the field that declares it. */
public class FunctionValue internal constructor(
    public val parameters: List<String>,
    public val name: String? = null,
    internal val body: Expr,
    internal val scope: Scope,
    override val span: Span = Span.SYNTHETIC,
    override val role: Role = Role.CLAIM,
    /** How the host answers it, where the host handed it over (SPEC §10.2). */
    internal val host: Hosted? = null,
    /** Each declaration a contract's parts write of it, every one holding each answer; empty where it is the one (SPEC §10.3). */
    internal val declarations: List<FunctionValue> = emptyList(),
) : Value {
    /** Whether a call may pass [count] arguments: one for each parameter, or any to a host's function no contract declares (SPEC §10.3). */
    internal fun takes(count: Int): Boolean = parameters.size == count || host != null && host.contract == null

    internal fun copy(
        parameters: List<String> = this.parameters,
        name: String? = this.name,
        span: Span = this.span,
        role: Role = this.role,
        host: Hosted? = this.host,
        declarations: List<FunctionValue> = this.declarations,
    ): FunctionValue = FunctionValue(parameters, name, body, scope, span, role, host, declarations)

    /** Each declaration a contract writes of it, every one holding each answer (SPEC §10.3). */
    internal val everyDeclaration: List<FunctionValue> get() = declarations.ifEmpty { listOf(this) }

    /** Whether a contract declares it: its body is the shape of each answer the host gives (SPEC §10.3). */
    internal val declaredByContract: Boolean get() = host == null && scope.readByContract()

    /** One declaration, closing over one container, however it is reached (SPEC §7.1). */
    internal fun isDeclaration(other: FunctionValue): Boolean = body === other.body && scope.bindsAsOne(other.scope)

    override fun equals(other: Any?): Boolean =
        this === other || other is FunctionValue && parameters == other.parameters && name == other.name && body == other.body &&
            scope == other.scope && span == other.span && role == other.role && host == other.host && declarations == other.declarations

    override fun hashCode(): Int = hashOf(parameters, name, body, scope, span, role, host, declarations)

    override fun toString(): String = (name ?: "") + parameters.joinToString(", ", "(", ")")
}

/** How the host answers a function it handed over (SPEC §10.2); each answer held to [contract] where one declares it (SPEC §10.3). */
internal class Hosted(
    val function: HostFunction,
    /** Asks the host, once per arguments, through the load or the run handed it: a load's constant answers every run alike (SPEC §10.2). */
    val ask: (arguments: List<Any?>) -> Any?,
    val contract: Contract? = null,
) {
    /** The function a contract writes, whose body is the shape each answer is held to by [check]; read at [path] (SPEC §10.3). */
    class Contract(val function: FunctionValue, val path: String, val check: (answer: Value, shape: Value) -> Value)

    fun heldTo(contract: Contract): Hosted = Hosted(function, ask, contract)
}

/** One hash of [parts], as a value class's equality compares them. */
internal fun hashOf(vararg parts: Any?): Int = parts.contentHashCode()

/** What [thunk] holds, read on a stack that holds it (SPEC §11): a host reads a value through this. */
internal fun forced(thunk: Thunk): Value = if (thunk.isForced) {
    thunk.force()
} else {
    withinHostStack({ thunk.force() }, overflowed = { Bottom(nestedTooDeep("this value")) })
}

/** The same value spoken in [role]: itself where that is its own. */
internal fun Value.withRole(role: Role): Value = when {
    role == this.role -> this
    else -> withOtherRole(role)
}

private fun Value.withOtherRole(role: Role): Value = when (this) {
    is Bottom -> this
    is Top -> if (annotations.isEmpty() && declares.isEmpty()) this else copy(role = role)
    is Awaiting -> copy(role = role)
    is NumberValue -> copy(role = role)
    is StringValue -> copy(role = role)
    is BooleanValue -> copy(role = role)
    is NullValue -> copy(role = role)
    is InstantValue -> copy(role = role)
    is TaggedValue -> copy(role = role)
    is QuantityValue -> copy(role = role)
    is TypeValue -> copy(role = role)
    is TagTypeValue -> copy(role = role)
    is RangeValue -> copy(role = role)
    is PatternValue -> copy(role = role)
    is MeasureValue -> copy(role = role)
    is AxisKeyValue -> copy(role = role)
    is AxisKeysValue -> copy(role = role)
    is ConjunctionValue -> copy(role = role)
    is StructValue -> copy(role = role)
    is SequenceValue -> copy(role = role)
    is ListValue -> copy(role = role)
    is DisjunctionValue -> copy(role = role)
    is FormulaValue -> copy(role = role)
    is FunctionValue -> copy(role = role)
}

/** This value at [span] where it is written nowhere: a scalar or a constraint an expression made, never a container (SPEC §12.2). */
internal fun Value.writtenAt(span: Span): Value = if (this.span.isWritten) this else copiedAt(span)

/** This value, a value of its own, placed at [span]; one that carries no place, itself. */
internal fun Value.copiedAt(span: Span): Value = when (this) {
    is NumberValue -> copy(span = span)
    is StringValue -> copy(span = span)
    is BooleanValue -> copy(span = span)
    is NullValue -> copy(span = span)
    is InstantValue -> copy(span = span)
    is TaggedValue -> copy(span = span)
    is QuantityValue -> copy(span = span)
    is TypeValue -> copy(span = span)
    is TagTypeValue -> copy(span = span)
    is RangeValue -> copy(span = span)
    is PatternValue -> copy(span = span)
    is MeasureValue -> copy(span = span)
    is AxisKeyValue -> copy(span = span)
    is AxisKeysValue -> copy(span = span)
    is ConjunctionValue -> copy(span = span)
    is Bottom, is Top, is Awaiting, is KeyedValue, is ListValue, is DisjunctionValue, is FormulaValue, is FunctionValue -> this
}

/** A shape wrote it empty, `{}` or `[]`: the empty value, even with optional fields added (SPEC §4.3). */
internal val KeyedValue.isWrittenEmpty: Boolean
    get() = when (this) {
        is StructValue -> isWrittenEmpty
        is SequenceValue -> isWrittenEmpty
    }

/** Where an error notes this value: where it is written, else where what a meet made it from is (SPEC §12.2). */
internal val Value.notedAt: Span
    get() = span.takeIf { it.isWritten } ?: when (this) {
        is StructValue -> madeAt
        is SequenceValue -> madeAt
        is ListValue -> madeAt
        is DisjunctionValue -> madeAt
        else -> null
    } ?: Span.SYNTHETIC
