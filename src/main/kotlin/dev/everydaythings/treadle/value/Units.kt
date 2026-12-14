package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.syntax.powersText

/** A unit a measure declares (SPEC §6.2): its [size] in its dimension's base units, and its [zero] or [decade] if it has one. */
public class UnitDeclaration internal constructor(
    public val name: String,
    public val measure: String,
    /** Each base measure to its power: `km` is `{ length: 1 }`. */
    public val dimension: Map<String, Int>,
    /** How many base units one is; a float past what a double holds is given at its exact binary value. */
    public val size: NumberValue,
    public val zero: NumberValue? = null,
    public val decade: Decade? = null,
    /** A float size at its exact binary value, which may be past what a double holds (SPEC §6.2). */
    internal val floatSize: Ratio? = null,
) {
    /** How it counts: an amount, a point from a [zero] of its own, or a level of [decade]s. */
    public val kind: UnitKind
        get() = when {
            zero != null -> UnitKind.OFFSET
            decade != null -> UnitKind.LOGARITHMIC
            else -> UnitKind.LINEAR
        }

    /** Exactly one base unit: what a measure's base is, and what an offset unit's measure needs to count in (SPEC §6.2). */
    internal val isUnitSize: Boolean get() = kind == UnitKind.LINEAR && size.exact == Ratio.ONE

    internal fun copy(zero: NumberValue? = this.zero): UnitDeclaration =
        UnitDeclaration(name, measure, dimension, size, zero, decade, floatSize)

    override fun equals(other: Any?): Boolean =
        this === other || other is UnitDeclaration && name == other.name && measure == other.measure && dimension == other.dimension &&
            size == other.size && zero == other.zero && decade == other.decade && floatSize == other.floatSize

    override fun hashCode(): Int = hashOf(name, measure, dimension, size, zero, decade, floatSize)

    override fun toString(): String =
        "UnitDeclaration(name=$name, measure=$measure, dimension=$dimension, size=$size, zero=$zero, decade=$decade)"
}

/** How a unit counts (SPEC §6.2). */
public enum class UnitKind {
    /** An amount, which converts by the ratio of sizes, and compounds. */
    LINEAR,

    /** A point on a scale that counts from a zero of its own: `°C`. */
    OFFSET,

    /** A level, so many tenfolds above a reference: `dBm`. */
    LOGARITHMIC,
}

/** What one tenfold counts for on a logarithmic scale: `10dB` is 10 in `dB` (SPEC §6.2). */
public class Decade internal constructor(public val number: NumberValue, public val units: List<UnitPart>) {
    /** Each base measure to its power. */
    public val dimension: Map<String, Int> get() = dimensionOf(units)

    override fun equals(other: Any?): Boolean = this === other || other is Decade && number == other.number && units == other.units

    override fun hashCode(): Int = 31 * number.hashCode() + units.hashCode()

    override fun toString(): String = "Decade(number=$number, units=$units)"
}

/** One unit of a quantity's unit, to its power: `km/h` is `km` to 1 and `h` to -1. */
public class UnitPart internal constructor(public val unit: UnitDeclaration, public val power: Int) {
    internal fun copy(power: Int): UnitPart = UnitPart(unit, power)

    override fun equals(other: Any?): Boolean = this === other || other is UnitPart && unit == other.unit && power == other.power

    override fun hashCode(): Int = 31 * unit.hashCode() + power

    override fun toString(): String = "UnitPart(unit=${unit.name}, power=$power)"
}

internal fun dimensionOf(units: List<UnitPart>): Map<String, Int> {
    val dimension = linkedMapOf<String, Int>()
    for (part in units) {
        for ((measure, measurePower) in part.unit.dimension) {
            val sum = Math.addExact(dimension[measure] ?: 0, Math.multiplyExact(measurePower, part.power))
            if (sum == 0) dimension.remove(measure) else dimension[measure] = sum
        }
    }
    return dimension
}

/** A unit's text as interpolation and export write it (SPEC §6.2). */
internal fun unitText(units: List<UnitPart>): String = powersText(units.map { it.unit.name to it.power })

/** A dimension as a reader names it: `length/duration`, `length²`, `duration⁻¹`. */
internal fun dimensionText(dimension: Map<String, Int>): String =
    if (dimension.isEmpty()) "no dimension" else powersText(dimension.toList())
