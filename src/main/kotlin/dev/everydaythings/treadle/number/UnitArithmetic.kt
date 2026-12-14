package dev.everydaythings.treadle.number

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.value.Decade
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.UnitDeclaration
import dev.everydaythings.treadle.value.UnitPart
import dev.everydaythings.treadle.value.refused

internal val UnitDeclaration.exactSize: ExactNumber get() = floatSize?.let { ExactNumber(it, fromFloat = true) } ?: size.toExact()

internal val UnitDeclaration.exactZero: ExactNumber? get() = zero?.toExact()

internal val Decade.exactNumber: ExactNumber get() = number.toExact()

/** The size of these units together in the base units, each power and the product sized against [budget] (SPEC §11). */
internal fun scaleOf(units: List<UnitPart>, budget: Budget): Outcome<ExactNumber> {
    var scale = ExactNumber.ONE
    for (part in units) {
        scale = when (val raised = part.unit.exactSize.pow(part.power, budget)) {
            is Outcome.Ok -> scale * raised.value
            is Outcome.Refused -> return raised
        }
        if (!budget.number(scale.ratio.bitLength)) return budget.refused()
    }
    return Outcome.Ok(scale)
}

/** A product of units (SPEC §6.2), `km * m` as `km²`: the [factor] putting the right's number in the left's [units]. */
internal class UnitProduct(val factor: ExactNumber, val units: List<UnitPart>)

/** [left] times [right] (SPEC §6.2): the product's units, and the factor that puts the right's number in them; past [budget], refused. */
internal fun multiplyUnits(left: List<UnitPart>, right: List<UnitPart>, budget: Budget): Outcome<UnitProduct> {
    val units = ArrayList(left)
    var factor = ExactNumber.ONE
    for (part in right) {
        val index = units.indexOfFirst { it.unit.measure == part.unit.measure }
        if (index < 0) {
            units.add(part)
            continue
        }
        val present = units[index]
        if (present.unit.name != part.unit.name) {
            // `500m` in a product with `km` is `1/2km`: the ratio of the sizes, to the power.
            factor = when (val raised = (part.unit.exactSize / present.unit.exactSize).pow(part.power, budget)) {
                is Outcome.Ok -> factor * raised.value
                is Outcome.Refused -> return raised
            }
            if (!budget.number(factor.ratio.bitLength)) return budget.refused()
        }
        val power = present.power.toLong() + part.power
        if (power != power.toInt().toLong()) {
            budget.exhaust(ErrorCode.BUDGET_NUMBER_BITS, unitPowerPast(budget.budgets))
            return budget.refused()
        }
        units[index] = present.copy(power = power.toInt())
    }
    return Outcome.Ok(UnitProduct(factor, units.filter { it.power != 0 }))
}

/** This number times [factor], exactly; only the exact one leaves it as it is, so a float size makes it a float (SPEC §6.2). */
internal fun NumberValue.rescaled(factor: ExactNumber): ExactNumber = if (factor == ExactNumber.ONE) toExact() else toExact() * factor

internal fun invertUnits(units: List<UnitPart>): List<UnitPart> = units.map { it.copy(power = Math.negateExact(it.power)) }

/** `numberBits` refusing a unit's power, which it bounds as it does an exact number's bits (SPEC §6.2, §11). */
internal fun unitPowerPast(budgets: Budgets): String = "a unit's power is past ${grouped(budgets.numberBits)}"
