package dev.everydaythings.treadle.schema

import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.UnitKind
import dev.everydaythings.treadle.value.hashOf

/** A definition read back as data (SPEC §12.3): what a form or an editor builds itself from at run time. */
public class SchemaDefinition internal constructor(
    /** Its path, as an error names it (SPEC §12.2): `#recipe`, `menu.#course`. */
    public val path: String,
    /** The path of the container it is written in, empty at the root (SPEC §4.1). */
    public val scope: String,
    /** Its name, without the `#`. */
    public val name: String,
    /** Its `///` comments. */
    public val docs: List<String>,
    /** What it says of itself (SPEC §4.4), each annotation as data, as [dev.everydaythings.treadle.toHost] exports it. */
    public val annotations: Map<String, Any?>,
    public val type: SchemaType,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is SchemaDefinition && path == other.path && scope == other.scope && name == other.name && docs == other.docs &&
        annotations == other.annotations && type == other.type

    override fun hashCode(): Int = hashOf(path, scope, name, docs, annotations, type)

    override fun toString(): String =
        "SchemaDefinition(path=$path, scope=$scope, name=$name, docs=$docs, annotations=$annotations, type=$type)"
}

/** A struct's or a sequence's shape: what it declares, admits and demands (SPEC §4.2, §4.3). */
public class SchemaShape internal constructor(
    public val fields: List<SchemaField>,
    /** What it admits beyond the fields it names, in order (SPEC §4.2). */
    public val keyRules: List<SchemaKeyRule>,
    /** A field it does not admit is refused. */
    public val isClosed: Boolean,
    /** `?name: { … }`: demands that apply while a field holds an answer (SPEC §4.3). */
    public val conditionals: List<SchemaConditional>,
    /** What it says of itself, written in place (SPEC §4.4), as data; a definition's own are the definition's. */
    public val annotations: Map<String, Any?>,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is SchemaShape && fields == other.fields && keyRules == other.keyRules && isClosed == other.isClosed &&
        conditionals == other.conditionals && annotations == other.annotations

    override fun hashCode(): Int = hashOf(fields, keyRules, isClosed, conditionals, annotations)

    override fun toString(): String =
        "SchemaShape(fields=$fields, keyRules=$keyRules, isClosed=$isClosed, conditionals=$conditionals, annotations=$annotations)"
}

/** One field of a shape. */
public class SchemaField internal constructor(
    public val name: String,
    public val type: SchemaType,
    /** False where `?` released the demand. */
    public val isRequired: Boolean,
    public val docs: List<String>,
    /** What the shape says of this field (SPEC §4.4), as data. */
    public val annotations: Map<String, Any?> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is SchemaField && name == other.name && type == other.type && isRequired == other.isRequired && docs == other.docs &&
        annotations == other.annotations

    override fun hashCode(): Int = hashOf(name, type, isRequired, docs, annotations)

    override fun toString(): String = "SchemaField(name=$name, type=$type, isRequired=$isRequired, docs=$docs, annotations=$annotations)"
}

/** One key rule of a shape (SPEC §4.2). */
public class SchemaKeyRule internal constructor(
    /** The pattern's source; null for `_`, every name, and for an axis's keys. */
    public val pattern: String?,
    /** `(~a)`: the axis whose keys a name must be one of, a facet's or a measure's units (SPEC §6.3). */
    public val axis: String?,
    public val isNegated: Boolean,
    /** What an admitted field must satisfy; [SchemaType.AnyValue] for `_: _`. */
    public val type: SchemaType,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is SchemaKeyRule && pattern == other.pattern && axis == other.axis && isNegated == other.isNegated && type == other.type

    override fun hashCode(): Int = hashOf(pattern, axis, isNegated, type)

    override fun toString(): String = "SchemaKeyRule(pattern=$pattern, axis=$axis, isNegated=$isNegated, type=$type)"
}

/** The fields a conditional requirement demands while [whenPresent] holds an answer (SPEC §4.3). */
public class SchemaConditional internal constructor(public val whenPresent: String, public val requires: List<SchemaField>) {
    override fun equals(other: Any?): Boolean =
        this === other || other is SchemaConditional && whenPresent == other.whenPresent && requires == other.requires

    override fun hashCode(): Int = hashOf(whenPresent, requires)

    override fun toString(): String = "SchemaConditional(whenPresent=$whenPresent, requires=$requires)"
}

/** A shape, flattened into something a host can switch on; each kind one the conformance suite states (conformance/README.md), `any`
 * as [AnyValue], `list` as [ListOf], and a quantity its own [Quantity]. */
public sealed interface SchemaType {
    /** `_`: anything. */
    public data object AnyValue : SchemaType

    /** A primitive type: `#int`. */
    public class Scalar internal constructor(public val name: PrimitiveType) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Scalar && name == other.name

        override fun hashCode(): Int = name.hashCode()

        override fun toString(): String = "Scalar(name=$name)"
    }

    /** `#function`, or a function a shape gives: never data (SPEC §7.1). */
    public data object Function : SchemaType

    /** The type of a host's own tag, `#sku`, by the tag (SPEC §8.1). */
    public class Tag internal constructor(public val name: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Tag && name == other.name

        override fun hashCode(): Int = name.hashCode()

        override fun toString(): String = "Tag(name=$name)"
    }

    /** One value, which a shape demands exactly. */
    public class Literal internal constructor(public val value: Any?) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Literal && value == other.value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = "Literal(value=$value)"
    }

    /** One quantity, which a shape demands exactly: its number as a host reads one, in its [unit] as treadle writes it. */
    public class Quantity internal constructor(public val value: Any, public val unit: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Quantity && value == other.value && unit == other.unit

        override fun hashCode(): Int = hashOf(value, unit)

        override fun toString(): String = "Quantity(value=$value, unit=$unit)"
    }

    /** `low..high` between numbers, each as a host reads one, and null where the range is open; a range of quantities or instants is [Unknown]. */
    public class Range internal constructor(public val low: Any?, public val high: Any?) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Range && low == other.low && high == other.high

        override fun hashCode(): Int = hashOf(low, high)

        override fun toString(): String = "Range(low=$low, high=$high)"
    }

    /** A string the pattern [source] matches. */
    public class Pattern internal constructor(public val source: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Pattern && source == other.source

        override fun hashCode(): Int = source.hashCode()

        override fun toString(): String = "Pattern(source=$source)"
    }

    /** A measure as a type (SPEC §6.2). */
    public class Measure internal constructor(public val name: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Measure && name == other.name

        override fun hashCode(): Int = name.hashCode()

        override fun toString(): String = "Measure(name=$name)"
    }

    /** An axis's key, `~pressure.mmHg` (SPEC §6.1). */
    public class Key internal constructor(public val axis: String, public val key: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Key && axis == other.axis && key == other.key

        override fun hashCode(): Int = hashOf(axis, key)

        override fun toString(): String = "Key(axis=$axis, key=$key)"
    }

    /** Any key of an axis, `~pressure._` (SPEC §6.1). */
    public class Keys internal constructor(public val axis: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Keys && axis == other.axis

        override fun hashCode(): Int = axis.hashCode()

        override fun toString(): String = "Keys(axis=$axis)"
    }

    /** A value that waits for a run (SPEC §10.4). */
    public data object Formula : SchemaType

    /** A definition, by its path: `#recipe`, `menu.#course`. */
    public class Reference internal constructor(public val path: String) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Reference && path == other.path

        override fun hashCode(): Int = path.hashCode()

        override fun toString(): String = "Reference(path=$path)"
    }

    /** A struct, by its shape. */
    public class Struct internal constructor(public val shape: SchemaShape) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Struct && shape == other.shape

        override fun hashCode(): Int = shape.hashCode()

        override fun toString(): String = "Struct(shape=$shape)"
    }

    /** A sequence, by its shape. */
    public class Sequence internal constructor(public val shape: SchemaShape) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Sequence && shape == other.shape

        override fun hashCode(): Int = shape.hashCode()

        override fun toString(): String = "Sequence(shape=$shape)"
    }

    /** A list: its items by position, and what any further item must be. */
    public class ListOf internal constructor(public val items: List<SchemaType>, public val tail: SchemaType?) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is ListOf && items == other.items && tail == other.tail

        override fun hashCode(): Int = hashOf(items, tail)

        override fun toString(): String = "ListOf(items=$items, tail=$tail)"
    }

    /** A disjunction's arms, and which is the default where exactly one is. */
    public class Union internal constructor(public val arms: List<SchemaType>, public val defaultIndex: Int?) : SchemaType {
        override fun equals(other: Any?): Boolean =
            this === other || other is Union && arms == other.arms && defaultIndex == other.defaultIndex

        override fun hashCode(): Int = hashOf(arms, defaultIndex)

        override fun toString(): String = "Union(arms=$arms, defaultIndex=$defaultIndex)"
    }

    /** Constraints that all hold. */
    public class All internal constructor(public val parts: List<SchemaType>) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is All && parts == other.parts

        override fun hashCode(): Int = parts.hashCode()

        override fun toString(): String = "All(parts=$parts)"
    }

    /** A shape with no description here, and [note], why. */
    public class Unknown internal constructor(public val note: UnknownNote) : SchemaType {
        override fun equals(other: Any?): Boolean = this === other || other is Unknown && note == other.note

        override fun hashCode(): Int = note.hashCode()

        override fun toString(): String = "Unknown(note=$note)"
    }
}

/** Why a type has no description: a shape met again inside itself, a range of quantities or instants, or ⊥. */
public enum class UnknownNote { CYCLIC, RANGE, ERROR }

/** An axis read back as data (SPEC §12.3, §6.1). */
public sealed interface SchemaAxis {
    public val name: String

    /** A measure and its units, which a host converts with (SPEC §6.2). */
    public class Measure internal constructor(
        override val name: String,
        /** In declaration order. */
        public val units: List<SchemaUnit>,
        /** Each base measure to its power: `~speed` is `{ length: 1, duration: -1 }`. */
        public val dimension: Map<String, Int>,
        public val isDerived: Boolean,
        /** The linear unit of size 1 every size counts in; null for a derived measure with none of its own. */
        public val base: String?,
    ) : SchemaAxis {
        override fun equals(other: Any?): Boolean = this === other ||
            other is Measure && name == other.name && units == other.units && dimension == other.dimension &&
            isDerived == other.isDerived && base == other.base

        override fun hashCode(): Int = hashOf(name, units, dimension, isDerived, base)

        override fun toString(): String = "Measure(name=$name, units=$units, dimension=$dimension, isDerived=$isDerived, base=$base)"
    }

    /** A facet and the keys a value may be written in (SPEC §6.3). */
    public class Facet internal constructor(
        override val name: String,
        /** Null where a pattern gives its range. */
        public val keys: List<String>?,
        /** The pattern every key matches, as written; null where [keys] enumerates them. */
        public val pattern: String?,
    ) : SchemaAxis {
        override fun equals(other: Any?): Boolean =
            this === other || other is Facet && name == other.name && keys == other.keys && pattern == other.pattern

        override fun hashCode(): Int = hashOf(name, keys, pattern)

        override fun toString(): String = "Facet(name=$name, keys=$keys, pattern=$pattern)"
    }
}

/** A unit as a host reads one: its [size] in the measure's base, an offset unit's step and [zero], a logarithmic one's reference. */
public class SchemaUnit internal constructor(
    public val name: String,
    public val kind: UnitKind,
    public val size: Any,
    public val zero: Any? = null,
    public val decade: SchemaDecade? = null,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is SchemaUnit && name == other.name && kind == other.kind && size == other.size && zero == other.zero &&
        decade == other.decade

    override fun hashCode(): Int = hashOf(name, kind, size, zero, decade)

    override fun toString(): String = "SchemaUnit(name=$name, kind=$kind, size=$size, zero=$zero, decade=$decade)"
}

/** What one tenfold counts for on a logarithmic scale: `10dB` is `10` in `dB`. */
public class SchemaDecade internal constructor(public val number: Any, public val unit: String) {
    override fun equals(other: Any?): Boolean = this === other || other is SchemaDecade && number == other.number && unit == other.unit

    override fun hashCode(): Int = hashOf(number, unit)

    override fun toString(): String = "SchemaDecade(number=$number, unit=$unit)"
}

/** The schema id and version a host reads, as a bundle names them in its `@schema` annotation (SPEC §12.4). */
public class SchemaVersion(
    /** The schema's `id`. */
    public val id: String,
    /** The schema's `version`. */
    public val version: Long,
) {
    override fun equals(other: Any?): Boolean = this === other || other is SchemaVersion && id == other.id && version == other.version

    override fun hashCode(): Int = 31 * id.hashCode() + version.hashCode()

    override fun toString(): String = "SchemaVersion(id=$id, version=$version)"
}
