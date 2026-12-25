package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.ConditionalRequirement
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue.Arm
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.comparedFields
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.unrunOf
import java.util.IdentityHashMap

/** [arms], each equal to an earlier one merged into it with its marks (SPEC §3.4): a scalar found by key, others among their likes; a step
 * for each arm (SPEC §11). */
internal fun mergedArms(arms: List<Arm>, budget: Budget, read: (Thunk) -> Value?): List<Arm> {
    val merged = ArrayList<Arm>(arms.size)
    val byKey = hashMapOf<ArmKey, Int>()
    val alike = hashMapOf<ArmSignature, Likes>()
    for (arm in arms) {
        if (!budget.step()) return merged
        val value = arm.thunk.force()
        val key = armKey(value)
        val equal = if (key != null) {
            byKey.putIfAbsent(key, merged.size)
        } else {
            alike.getOrPut(armSignature(value)) { Likes(merged, budget, read) }.equalTo(value, merged.size)
        }
        when {
            equal == null -> merged.add(arm)
            arm.marks.isNotEmpty() -> merged[equal] =
                merged[equal].let { it.copy(isDefault = it.isDefault || arm.isDefault, marks = it.marks + arm.marks) }
        }
    }
    return merged
}

/** Arms of one signature, compared only with those whose fields or items hold the same data; one alone is not read. */
private class Likes(private val merged: List<Arm>, private val budget: Budget, private val read: (Thunk) -> Value?) {
    private var alone: Int? = null
    private val byData = hashMapOf<List<Any?>, MutableList<Int>>()

    /** The arm of [merged] equal to [value], or null, [value] then among these as the arm at [index]. */
    fun equalTo(value: Value, index: Int): Int? {
        if (alone == null && byData.isEmpty()) {
            alone = index
            return null
        }
        alone?.let { first -> byData.getOrPut(dataOf(merged[first].thunk.force())) { arrayListOf() } += first }
        alone = null
        val candidates = byData.getOrPut(dataOf(value)) { arrayListOf() }
        return candidates.firstOrNull { sameArm(merged[it].thunk.force(), value, budget, read) }
            .also { if (it == null) candidates += index }
    }

    /** The datum each field or item holds, read as a comparison reads it; null where it holds none. */
    private fun dataOf(value: Value): List<Any?> {
        fun datum(thunk: Thunk?): ArmKey? = thunk?.let { if (value.role == Role.VOCABULARY) read(it) else it.force() }?.let(::armKey)
        return when (value) {
            is KeyedValue -> comparedFields(value).entries.sortedBy { it.key }.map { (key, field) -> key to datum(field.thunk) }
            is ListValue -> value.itemThunks.map(::datum) + datum(value.tailThunk)
            else -> emptyList()
        }
    }
}

/** What finds a number, a string, a truth value or null among the arms without a comparison: the value, data whoever wrote it (SPEC §3.4). */
private data class ArmKey(val datum: Any?)

/** The kind of datum an [ArmKey] holds, so `1` and `1.0` and `"1"` stay apart. */
private enum class Datum { STRING, BOOLEAN, NULL, EXACT, FLOAT }

private fun armKey(value: Value): ArmKey? = when (value) {
    is StringValue -> ArmKey(Datum.STRING to value.value)
    is BooleanValue -> ArmKey(Datum.BOOLEAN to value.value)
    is NullValue -> ArmKey(Datum.NULL)
    is NumberValue -> ArmKey(value.exact?.let { Datum.EXACT to it } ?: (Datum.FLOAT to value.value))
    else -> null
}

/** What two equal arms share: their kind, and but for a scalar their role, and a container's field names, closedness and length. */
private data class ArmSignature(val role: Role, val kind: Any, val isClosed: Boolean = false, val shape: Any? = null)

private fun armSignature(value: Value): ArmSignature = when (value) {
    is StructValue -> ArmSignature(value.role, StructValue::class, value.isClosed, comparedFields(value).keys.sorted())
    is SequenceValue -> ArmSignature(value.role, SequenceValue::class, value.isClosed, comparedFields(value).keys.toList())
    is ListValue -> ArmSignature(value.role, ListValue::class, value.tailThunk == null, value.itemThunks.size)
    is Top, is Awaiting -> ArmSignature(value.role, Top::class)
    is ScalarValue, is PatternValue -> ArmSignature(Role.CLAIM, value::class)
    else -> ArmSignature(value.role, value::class)
}

/** Whether two arms of a disjunction are one: structurally identical, a container in one role, annotations aside (SPEC §3.4). */
internal fun sameArm(left: Value, right: Value, budget: Budget, read: (Thunk) -> Value?): Boolean =
    ArmComparison(budget, read).same(left, right)

/** One comparison of two arms, which may hold themselves; a shape's fields are [read], never closing a cycle. */
private class ArmComparison(private val budget: Budget, private val read: (Thunk) -> Value?) {
    /** The pairs being compared, by how many were under way around each: one met within itself is one, as far as this can tell. */
    private val underway = IdentityHashMap<Value, IdentityHashMap<Value, Int>>()

    /** The pairs decided, each compared once however many paths reach it. */
    private val decided = IdentityHashMap<Value, IdentityHashMap<Value, Boolean>>()

    /** The outermost pair under way that a comparison since took to be one, by how many were under way around it. */
    private var assumedFrom = Int.MAX_VALUE
    private var pairsUnderway = 0

    /** Whether two ranges' bounds at one end are one: both left out, or both the same value. */
    private fun sameBound(left: Value?, right: Value?): Boolean = if (left == null || right == null) left === right else same(left, right)

    /** Whether [left] and [right] are one, a step for each pair compared (SPEC §11). */
    fun same(left: Value, right: Value): Boolean = budget.nested({ false }) {
        when {
            left === right -> true
            !budget.step() -> false
            // A scalar, a quantity, an instant, a colour or a pattern is data whoever wrote it (SPEC §3.4, §12.1).
            left is ScalarValue && right is ScalarValue -> sameValue(left, right, budget) == true
            left is PatternValue && right is PatternValue -> left.pattern == right.pattern && left.isDatum == right.isDatum
            left.role != right.role -> false
            else -> decided[left]?.get(right) ?: underway[left]?.get(right)?.let { around ->
                assumedFrom = minOf(assumedFrom, around)
                true
            } ?: compared(left, right)
        }
    }

    private fun compared(left: Value, right: Value): Boolean {
        val depth = pairsUnderway++
        val outer = assumedFrom
        assumedFrom = Int.MAX_VALUE
        underway.getOrPut(left, ::IdentityHashMap)[right] = depth
        try {
            val same = structurally(left, right)
            // One only by taking a pair around this one to be one, it is decided with that pair.
            if (!same || assumedFrom >= depth) decided.getOrPut(left, ::IdentityHashMap)[right] = same
            return same
        } finally {
            underway[left]?.remove(right)
            pairsUnderway--
            assumedFrom = minOf(outer, if (assumedFrom < depth) assumedFrom else Int.MAX_VALUE)
        }
    }

    private fun structurally(left: Value, right: Value): Boolean = when {
        // Requirements last: their shapes are read only once all else is the same.
        left is StructValue && right is StructValue ->
            left.isClosed == right.isClosed && sameKeyRules(left.keyRules, right.keyRules) &&
                left.conditionals.isEmpty() == right.conditionals.isEmpty() && sameFields(left, right) &&
                sameDefinitions(left.definitions, right.definitions) &&
                sameRequirements(left.conditionals, right.conditionals, left.role)
        // A sequence's entries in one order, and the same orders declared for them by the shapes it met.
        left is SequenceValue && right is SequenceValue ->
            left.isClosed == right.isClosed && sameKeyRules(left.keyRules, right.keyRules) &&
                comparedFields(left).keys.toList() == comparedFields(right).keys.toList() &&
                declaredOrders(left).toSet() == declaredOrders(right).toSet() && sameFields(left, right)
        left is ListValue && right is ListValue ->
            left.itemThunks.size == right.itemThunks.size &&
                left.itemThunks.indices.all { sameOrBothAbsent(left.itemThunks[it], right.itemThunks[it], left.role) } &&
                sameOrBothAbsent(left.tailThunk, right.tailThunk, left.role)
        left is TypeValue && right is TypeValue -> left.type == right.type
        left is TagTypeValue && right is TagTypeValue -> left.tag == right.tag
        left is RangeValue && right is RangeValue -> sameBound(left.low, right.low) && sameBound(left.high, right.high)
        left is MeasureValue && right is MeasureValue -> left.name == right.name
        left is AxisKeysValue && right is AxisKeysValue -> left.axis == right.axis
        // The same constraints, in whatever order they were met (SPEC §3.4).
        left is ConjunctionValue && right is ConjunctionValue ->
            left.parts.size == right.parts.size &&
                left.parts.all { part -> right.parts.any { same(part, it) } } &&
                right.parts.all { part -> left.parts.any { same(it, part) } }
        // Each part the other value, as a value meets itself as itself (SPEC §3.3): a meet still being made reads so.
        left is ConjunctionValue -> left.parts.all { same(it, right) }
        right is ConjunctionValue -> right.parts.all { same(left, it) }
        // The same arms with the same marks, in whatever order a meet left them, a value being the one arm of itself.
        left is DisjunctionValue || right is DisjunctionValue -> sameArms(left, right)
        left is Top && right is Top -> true
        // A field a shape computes has no value yet: it is one only with what the same written expression computes (SPEC §3.4).
        left is Awaiting && right is Awaiting -> left.span.isWritten && left.span == right.span && sameKept(left, right)
        else -> false
    }

    /** Whether [left] and [right], each a disjunction or the one arm of itself, hold the same set of arms: arms that only a comparison
     * finds equal may still be two (SPEC §3.4). */
    private fun sameArms(left: Value, right: Value): Boolean {
        val leftArms = armsOf(left)
        val rightArms = armsOf(right)
        fun Arm.among(arms: List<Arm>) = arms.any { it.isDefault == isDefault && same(thunk.force(), it.thunk.force()) }
        return ((left as? DisjunctionValue)?.ambiguity == null) == ((right as? DisjunctionValue)?.ambiguity == null) &&
            leftArms.all { it.among(rightArms) } && rightArms.all { it.among(leftArms) }
    }

    private fun armsOf(value: Value): List<Arm> = (value as? DisjunctionValue)?.arms ?: listOf(Arm(Thunk.of(value), isDefault = false))

    /** Two values a field or an item holds: a shape may describe itself (SPEC §3.2), so is read, null if not one; a claim's are forced. */
    private fun sameHeld(left: Thunk, right: Thunk, role: Role): Boolean {
        if (left === right) return true
        val definition = left.definition
        if (definition != null && definition === right.definition) return true
        val leftValue = (if (role == Role.VOCABULARY) read(left) else left.force()) ?: return false
        val rightValue = (if (role == Role.VOCABULARY) read(right) else right.force()) ?: return false
        return same(leftValue, rightValue)
    }

    /** Whether two fields awaiting names keep the same constraint for when they have a value. */
    private fun sameKept(left: Awaiting, right: Awaiting): Boolean {
        val kept = left.constraint
        val other = right.constraint
        return if (kept == null || other == null) kept == other else same(kept, other)
    }

    private fun sameOrBothAbsent(left: Thunk?, right: Thunk?, role: Role): Boolean =
        if (left == null || right == null) left == null && right == null else sameHeld(left, right, role)

    /** The same fields, and the same generators still to decide more of them (SPEC §3.4). */
    private fun sameFields(left: KeyedValue, right: KeyedValue): Boolean {
        val leftFields = comparedFields(left)
        val rightFields = comparedFields(right)
        return unrunOf(left) == unrunOf(right) && leftFields.keys == rightFields.keys && leftFields.all { (key, field) ->
            val other = rightFields.getValue(key)
            field.isRequired == other.isRequired && sameHeld(field.thunk, other.thunk, left.role)
        }
    }

    /** The same distinct key rules in one order, shapes compared unread as they may be mid-build ([Thunk.WrittenAs]). */
    private fun sameKeyRules(left: List<KeyRule>, right: List<KeyRule>): Boolean {
        val leftRules = distinct(left)
        val rightRules = distinct(right)
        return leftRules.size == rightRules.size && leftRules.indices.all { sameKeyRule(leftRules[it], rightRules[it]) }
    }

    private fun distinct(rules: List<KeyRule>): List<KeyRule> =
        rules.filterIndexed { index, rule -> (0 until index).none { sameKeyRule(rules[it], rule) } }

    private fun sameKeyRule(left: KeyRule, right: KeyRule): Boolean =
        left.predicate == right.predicate && sameShape(left.shapeThunk, right.shapeThunk)

    private fun sameShape(left: Thunk?, right: Thunk?): Boolean {
        if (left == null || right == null) return left == null && right == null
        if (left === right) return true
        val definition = left.definition
        if (definition != null && definition === right.definition) return true
        val leftValue = left.known ?: return false
        val rightValue = right.known ?: return false
        return same(leftValue, rightValue)
    }

    /** The same definitions, holding equal shapes (SPEC §3.4). */
    private fun sameDefinitions(left: Map<String, Definition>, right: Map<String, Definition>): Boolean = left.keys == right.keys &&
        left.all { (name, definition) -> sameHeld(definition.thunk, right.getValue(name).thunk, Role.VOCABULARY) }

    /** The same conditional requirements in any order, since a meet would add one arm's demand to the other's. */
    private fun sameRequirements(left: List<ConditionalRequirement>, right: List<ConditionalRequirement>, role: Role): Boolean {
        fun sameRequirement(one: ConditionalRequirement, other: ConditionalRequirement) =
            one === other || one.whenPresent == other.whenPresent && sameHeld(one.shapeThunk, other.shapeThunk, role)
        return left.all { one -> right.any { sameRequirement(one, it) } } && right.all { other -> left.any { sameRequirement(it, other) } }
    }
}
