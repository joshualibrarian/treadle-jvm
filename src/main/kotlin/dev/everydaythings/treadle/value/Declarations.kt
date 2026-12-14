package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Span

/** `~name: value`: a measure, whose units convert, or a facet, whose keys coexist (SPEC §6). */
public sealed interface Axis {
    /** Its name, without its `~`. */
    public val name: String

    /** Where it is declared. */
    public val span: Span

    /** A kind of quantity and its units (SPEC §6.2); derived, it names a dimension made of others. */
    public class Measure internal constructor(
        override val name: String,
        /** Its units by name, in declaration order. */
        public val units: Map<String, UnitDeclaration>,
        /** `{ name: 1 }` for a base measure; the dimension its units share for a derived one. */
        public val dimension: Map<String, Int> = mapOf(name to 1),
        override val span: Span,
    ) : Axis {
        /** It names a dimension made of other measures': `~speed`. */
        public val isDerived: Boolean get() = dimension != mapOf(name to 1)

        /** The linear unit of size 1, which every size counts in. */
        public val base: UnitDeclaration? get() = units.values.firstOrNull { it.isUnitSize && it.dimension == mapOf(name to 1) }

        override fun equals(other: Any?): Boolean = this === other ||
            other is Measure && name == other.name && units == other.units && dimension == other.dimension && span == other.span

        override fun hashCode(): Int = hashOf(name, units, dimension, span)

        override fun toString(): String = "Measure(name=$name, units=$units, dimension=$dimension)"
    }

    /** Variants that coexist (SPEC §6.3): its [keys], or the [range] they must match. */
    public class Facet internal constructor(
        override val name: String,
        /** Its keys, where a list enumerates them. */
        public val keys: List<String>?,
        public val range: Value?,
        override val span: Span,
    ) : Axis {
        internal fun admits(key: String, budget: Budget): Boolean = when {
            keys != null -> key in keys
            range is PatternValue -> range.pattern.matches(key, budget)
            else -> false
        }

        override fun equals(other: Any?): Boolean =
            this === other || other is Facet && name == other.name && keys == other.keys && range == other.range && span == other.span

        override fun hashCode(): Int = hashOf(name, keys, range, span)

        override fun toString(): String = "Facet(name=$name, keys=$keys, range=$range)"
    }
}

/** What a bundle and its host declare beside its value: the axes, and the oracles' contracts. */
public class Declarations internal constructor(
    /** Every axis in declaration order, which for facets is nesting order, outermost first (SPEC §6.4). */
    public val axes: List<Axis>,
    /** Each oracle's contract, by the name it declares (SPEC §10.3). */
    public val contracts: Map<String, Value> = emptyMap(),
) {
    private val byName = axes.associateBy { it.name }

    /** The axis declared as [name], or null. */
    public operator fun get(name: String): Axis? = byName[name]

    /** The facets among [axes], in nesting order. */
    public val facets: List<Axis.Facet> get() = axes.filterIsInstance<Axis.Facet>()

    private val units: Map<String, UnitDeclaration> = buildMap {
        for (axis in axes) if (axis is Axis.Measure) axis.units.forEach { (name, unit) -> putIfAbsent(name, unit) }
    }

    /** The unit a measure declares by [name], or null. */
    public fun unit(name: String): UnitDeclaration? = units[name]

    /** Whether a contract declares [name] an oracle. */
    internal fun isOracle(name: String): Boolean = name in contracts

    internal fun withContracts(contracts: Map<String, Value>): Declarations = Declarations(axes, contracts)

    internal companion object {
        val EMPTY: Declarations = Declarations(emptyList())
    }
}
