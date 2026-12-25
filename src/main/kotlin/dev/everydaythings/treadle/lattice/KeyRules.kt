package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.matches

/** The key rules of [rules] that claim [key], a field no shape names: of each literal's, the first that admits it (SPEC §4.2). */
internal fun rulesClaiming(rules: List<KeyRule>, key: String, budget: Budget): List<KeyRule> =
    rules.groupBy { it.sourceLiteral }.values.mapNotNull { written -> written.firstOrNull { it.predicate.matches(key, budget) } }

/** Whether [container], a shape, or a shape a claim met, names [key]: the field is that shape's, and no key rule's (SPEC §4.2). */
internal fun shapeNames(container: KeyedValue, key: String): Boolean = if (container.role == Role.VOCABULARY) {
    container.fields[key]?.annotationsOnly == false
} else {
    (container as? StructValue)?.shapeKeys?.contains(key) == true
}

/** The key rules of [container] that claim [key]: none where a shape names it (SPEC §4.2). */
internal fun rulesClaiming(container: KeyedValue, key: String, budget: Budget): List<KeyRule> =
    if (shapeNames(container, key)) emptyList() else rulesClaiming(container.keyRules, key, budget)

/** What [shape] requires of its field [key]: its value and the rules that claim it, else its claiming rules' shapes (SPEC §4.2). */
internal fun requiredOf(shape: KeyedValue, key: String, budget: Budget): List<Value>? {
    val claiming = rulesClaiming(shape, key, budget)
    val rules = claiming.mapNotNull { it.shapeThunk?.force() }
    shape.fields[key]?.let { field -> return listOf(field.thunk.force()) + rules }
    return if (claiming.isEmpty()) null else rules
}

/** Whether [shapes] admit a field [key]: one is open, names it, or has a key rule that claims it (SPEC §3.3, §4.2). */
internal fun admits(shapes: List<KeyedValue>, key: String, budget: Budget): Boolean =
    shapes.any { shape -> !shape.isClosed || names(shape.fields.keys, shape.keyRules, key, budget) }

/** Whether a shape that names [named] and has [keyRules] names [key], or one of its rules claims it (SPEC §4.2). */
internal fun names(named: Set<String>, keyRules: List<KeyRule>, key: String, budget: Budget): Boolean =
    key in named || rulesClaiming(keyRules, key, budget).isNotEmpty()
