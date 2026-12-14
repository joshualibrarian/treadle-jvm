package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.axisPath
import dev.everydaythings.treadle.number.ExactNumber
import dev.everydaythings.treadle.number.magnitude
import dev.everydaythings.treadle.number.power
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.parseUnit
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Decade
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitKind
import dev.everydaythings.treadle.value.UnitPart
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.dimensionOf
import dev.everydaythings.treadle.value.dimensionText
import dev.everydaythings.treadle.value.resolveDefault
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.writtenText

/** A unit name's declaration, or the ⊥ that declaration evaluated to. */
internal sealed interface UnitLookup {
    class Found(val unit: UnitDeclaration) : UnitLookup

    /** A size refused, [bottom], at its [part] where one of a struct size's is what is wrong. */
    class Failed(val bottom: Bottom, val part: String? = null) : UnitLookup
}

/** What each unit name means: each measure's units as declared, resolved on first read; a self-sized one is a cycle (SPEC §6.2). */
internal class UnitTable(private val errors: Errors, private val evaluator: Evaluator, private val report: Report, host: List<Axis>) {
    private val hostUnits: Map<String, UnitDeclaration> = buildMap {
        for (axis in host) if (axis is Axis.Measure) axis.units.forEach { (name, unit) -> putIfAbsent(name, unit) }
    }
    private val unitOwner = hashMapOf<String, Declared.Measure>()
    private val resolved = hashMapOf<String, UnitLookup>()
    private val resolving = hashSetOf<String>()

    /** The units sized by a number, or offset: what makes a measure a base one. */
    private val unitsSizedByNumber = hashSetOf<String>()

    /** The units the measures kept, once every measure is read; a unit whose size is ⊥ is still declared, as that ⊥ (SPEC §6.2). */
    private var kept: Map<String, UnitDeclaration>? = null

    /** [measure]'s units, which a quantity read after it is declared can write (SPEC §6.1, §6.2). */
    fun add(measure: Declared.Measure) {
        for ((unit, field) in measure.units.fields) {
            // A unit's name is what a quantity can write after its number (SPEC §6.2); a malformed entry's has its error (SPEC §12.2).
            if (!namesUnit(unit)) {
                if (!field.isWrittenOnlyByMalformedEntries) {
                    val message = "${quoted(writtenText(unit))} cannot name a unit — " +
                        "a unit's name is one a number can be followed by and read as that one unit, as in `1km` or `1%`"
                    errors.report(TreadleError(ErrorCode.BAD_AXIS, message, field.span).of(axisPath(measure.entry.name)))
                }
                continue
            }
            val owner = unitOwner[unit]
            val prior = hostUnits[unit]?.measure ?: owner?.entry?.name
            if (prior == null) {
                unitOwner[unit] = measure
            } else {
                val other = listOfNotNull(owner?.let { TreadleError.Related("the other unit", it.units.fields.getValue(unit).span) })
                val message = "${quoted(unit)} is a unit of ${quoted("~$prior")} already — a unit belongs to one measure"
                errors.report(TreadleError(ErrorCode.BAD_AXIS, message, field.span, other).of(axisPath(measure.entry.name)))
            }
        }
    }

    /** The dimension of the unit [text] spells, or null where it spells none this load declares (SPEC §6.1, §6.3). */
    fun dimensionSpelled(text: String): Map<String, Int>? {
        val parts = (parseUnit(text) ?: return null).map { term ->
            UnitPart((lookup(term.name) as? UnitLookup.Found ?: return null).unit, term.power)
        }
        return try {
            dimensionOf(parts)
        } catch (_: ArithmeticException) {
            null
        }
    }

    fun lookup(name: String): UnitLookup? {
        hostUnits[name]?.let { return UnitLookup.Found(it) }
        kept?.let { units -> return units[name]?.let { UnitLookup.Found(it) } ?: resolved[name] as? UnitLookup.Failed }
        resolved[name]?.let { return it }
        val measure = unitOwner[name] ?: return null
        val field = measure.units.fields.getValue(name)
        val at = unitAt(measure.entry.name, name)
        if (!resolving.add(name)) {
            return UnitLookup.Failed(
                Bottom.of(ErrorCode.REFERENCE_CYCLE, field.span, "the unit ${quoted(name)} is sized in terms of itself"),
            )
        }
        val found = try {
            Thunk.buildingAt(at) { resolve(measure, name, field) }
        } finally {
            resolving.remove(name)
        }
        resolved[name] = found
        if (found is UnitLookup.Failed) report.bottom(found.bottom)
        return found
    }

    /** The measure [declared] makes, its units resolved: a base one where a unit is sized by a number, else a derived one. */
    fun measure(declared: Declared.Measure): Axis.Measure {
        val axis = declared.entry.name
        val units = linkedMapOf<String, UnitDeclaration>()
        for (name in declared.units.fields.keys) {
            if (unitOwner[name] !== declared) continue
            (lookup(name) as? UnitLookup.Found)?.let { units[name] = it.unit }
        }
        // A base measure's dimension is its own; a derived one's, that of its first unit.
        val isBase = units.keys.any { it in unitsSizedByNumber }
        val first = if (isBase) null else units.entries.firstOrNull { it.value.kind == UnitKind.LINEAR } ?: units.entries.firstOrNull()
        val dimension = first?.value?.dimension ?: mapOf(axis to 1)
        val kept = linkedMapOf<String, UnitDeclaration>()
        for ((name, unit) in units) {
            if (unit.dimension == dimension) {
                kept[name] = unit
                continue
            }
            val measured = dimensionText(unit.dimension)
            dropped(
                declared,
                name,
                when {
                    unit.kind == UnitKind.LOGARITHMIC ->
                        "the reference measures $measured, and ${quoted("~$axis")} ${dimensionText(dimension)} — " +
                            "a level counts tenfolds of its own measure"
                    first == null -> "the size measures $measured, and ${quoted("~$axis")} is a base measure — " +
                        "size it by a number, or a quantity of ${quoted("~$axis")}"
                    else -> "the size measures $measured, and ${quoted(first.key)}'s ${dimensionText(dimension)} — " +
                        "a derived measure's units share one dimension"
                },
            )
        }
        // An offset unit's zero and step are in the base: a measure with one needs a base to count in.
        val offset = kept.entries.firstOrNull { it.value.kind == UnitKind.OFFSET }
        if (offset != null && kept.values.none { it.isUnitSize }) {
            dropped(
                declared,
                offset.key,
                "an offset unit counts from the measure's base, and ${quoted("~$axis")} has none — add a unit of size 1",
            )
            kept.values.removeIf { it.kind == UnitKind.OFFSET }
        }
        return Axis.Measure(axis, kept, dimension, declared.entry.span)
    }

    /** The unit [name] of [declared], dropped: said once, still declared, so a quantity in it is ⊥ with no error of its own (SPEC §6.2). */
    private fun dropped(declared: Declared.Measure, name: String, why: String) {
        val axis = declared.entry.name
        val span = declared.units.fields.getValue(name).span
        val error = TreadleError(ErrorCode.BAD_AXIS, "${unitPath(axis, name)}: $why", span).about(unitAt(axis, name))
        errors.report(error)
        resolved[name] = UnitLookup.Failed(Bottom(error))
    }

    /** From now on a unit is what [measures] kept: one a measure dropped names nothing. */
    fun keep(measures: List<Axis.Measure>) {
        kept = buildMap { for (measure in measures) measure.units.forEach { (name, unit) -> putIfAbsent(name, unit) } }
    }

    /** A size is one value, so a disjunction gives its default (SPEC §3.4); a struct size holding what is no plain field is not read. */
    private fun resolve(measure: Declared.Measure, name: String, field: Binding): UnitLookup {
        val axis = measure.entry.name
        fun bad(message: String) = UnitLookup.Failed(Bottom.of(ErrorCode.BAD_AXIS, field.span, "${unitPath(axis, name)}: $message"))
        measure.strayParts[name]?.let {
            return bad("a struct size holds plain fields only, `step` and `zero` or `ref` and `decade`, and $it is none")
        }
        val base = mapOf(axis to 1)
        return when (val size = resolveDefault(field.thunk.force())) {
            is Bottom -> UnitLookup.Failed(size)
            is NumberValue ->
                if (isPositive(size)) {
                    unitsSizedByNumber.add(name)
                    UnitLookup.Found(UnitDeclaration(name, axis, base, size.copy(span = field.span)))
                } else {
                    bad(notPositive(size))
                }
            is QuantityValue ->
                if (size.isPoint) {
                    bad("${valueText(size)} is a ${if (size.isLevel) "level" else "point"}, and a size is an amount")
                } else {
                    val amount = amountOf(size) ?: return UnitLookup.Failed(evaluator.budget.bottom())
                    if (amount.ratio.signum > 0) UnitLookup.Found(unitOf(name, axis, size.dimension, amount)) else bad(notPositive(size))
                }
            is StructValue -> when (size.fields.keys) {
                setOf("step", "zero") -> offset(axis, name, base, size, ::bad)
                setOf("ref", "decade") -> logarithmic(axis, name, size, ::bad)
                else -> bad("a struct size is `{ step, zero }` or `{ ref, decade }`, and this is ${valueText(size, byKeys = true)}")
            }
            else -> bad(
                "a size is a positive number, a positive quantity, `{ step, zero }` or `{ ref, decade }`, and this is " +
                    "${valueText(size)}",
            )
        }
    }

    private fun notPositive(size: Value) = "a size is positive, and this is ${valueText(size)}"

    private fun offset(axis: String, name: String, base: Map<String, Int>, size: StructValue, bad: (String) -> UnitLookup): UnitLookup {
        val step = part(size, "step")
        val zero = part(size, "zero")
        return when {
            step is Bottom -> UnitLookup.Failed(step, "step")
            zero is Bottom -> UnitLookup.Failed(zero, "zero")
            step !is NumberValue || zero !is NumberValue || !isPositive(step) || !zero.value.isFinite() ->
                bad("an offset unit's step and zero are numbers in the measure's base, the step positive")
            else -> {
                unitsSizedByNumber.add(name)
                UnitLookup.Found(UnitDeclaration(name, axis, base, step, zero))
            }
        }
    }

    /** The reference's dimension is checked against the measure's in [measure], once that is known. */
    private fun logarithmic(axis: String, name: String, size: StructValue, bad: (String) -> UnitLookup): UnitLookup {
        val reference = part(size, "ref")
        val decade = part(size, "decade")
        if (reference is Bottom) return UnitLookup.Failed(reference, "ref")
        if (decade is Bottom) return UnitLookup.Failed(decade, "decade")
        fun badReference() = bad("`ref` is a positive amount of ${quoted("~$axis")}, and this is ${valueText(reference)}")
        fun badDecade() = bad("`decade` is a positive amount, a gain such as `10dB`, and this is ${valueText(decade)}")
        if (reference !is QuantityValue) return badReference()
        if (decade !is QuantityValue) return badDecade()
        if (reference.isPoint) return badReference()
        val amount = amountOf(reference) ?: return UnitLookup.Failed(evaluator.budget.bottom())
        if (amount.ratio.signum <= 0) return badReference()
        if (decade.isPoint || !isPositive(decade.number)) return badDecade()
        if (decade.dimension == reference.dimension) {
            return bad("the decade ${valueText(decade)} is of ${quoted("~$axis")} itself — a decade is a gain, such as `10dB`")
        }
        return UnitLookup.Found(unitOf(name, axis, reference.dimension, amount, Decade(decade.number, decade.units)))
    }

    private fun part(size: StructValue, key: String): Value = resolveDefault(size.fields.getValue(key).thunk.force())

    /** An amount's size in its measure's base, exactly; null past the budget. */
    private fun amountOf(quantity: QuantityValue): ExactNumber? = magnitude(quantity, evaluator.budget)

    /** A unit [amount] base units in size: a float's held at its exact binary value, past a double too (SPEC §6.2). */
    private fun unitOf(name: String, axis: String, dimension: Map<String, Int>, amount: ExactNumber, decade: Decade? = null) =
        UnitDeclaration(
            name,
            axis,
            dimension,
            size = (amount.toNumber() as? Outcome.Ok)?.value ?: NumberValue.exactly(amount.ratio),
            decade = decade,
            floatSize = amount.ratio.takeIf { amount.fromFloat },
        )

    /** Whether [unit] is a name a number can be followed by and read as that one unit (SPEC §6.2). */
    private fun namesUnit(unit: String): Boolean = parseUnit(unit)?.singleOrNull()?.let { it.power == 1 && it.name == unit } == true

    /** `~speed.kmh`: a unit of a measure, its name quoted where no quantity could write it. */
    private fun unitPath(axis: String, unit: String): String = axisPath(axis) + "." + if (namesUnit(unit)) unit else stringText(unit)

    /** Where a measure's unit is declared, from the root, as a reference writes it: `~temperature.°C`, `~ratio."%"` (SPEC §12.2). */
    private fun unitAt(axis: String, unit: String): String = pathJoin(axisPath(axis), unit)

    /** A size a conversion can divide by. */
    private fun isPositive(number: NumberValue): Boolean = number.exact?.let { it.signum > 0 } ?: (number.value > 0)
}
