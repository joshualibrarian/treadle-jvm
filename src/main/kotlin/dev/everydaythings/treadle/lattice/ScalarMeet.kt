package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.codePointName
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.number.compareQuantities
import dev.everydaythings.treadle.number.compareTo
import dev.everydaythings.treadle.number.numbersEqual
import dev.everydaythings.treadle.number.sameQuantity
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.COLOR_TAG
import dev.everydaythings.treadle.syntax.nfc
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.dimensionText
import dev.everydaythings.treadle.value.map
import dev.everydaythings.treadle.value.then
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.withRole
import dev.everydaythings.treadle.value.writtenOf
import dev.everydaythings.treadle.withArticle

/** The meet's leaves, where a conflict is a pair of values: scalars, constraints, and values checked against them. */
internal class ScalarMeet(private val meet: Meet) {
    private val budget: Budget get() = meet.budget

    fun meetScalars(left: ScalarValue, right: ScalarValue): Value {
        if (left is QuantityValue || right is QuantityValue) return meetQuantities(left, right)
        // Reported at the right operand, the later fragment, which introduced the conflict (SPEC §12.2).
        if (sameValue(left, right, budget) != true) {
            return differentData(
                left,
                right,
                acrossTheTower = left is NumberValue && right is NumberValue && left.isExact != right.isExact && numbersEqual(left, right),
            )
        }
        // One value, the claim's where a shape's meets it, so it stays where the claim wrote it (SPEC §12.2).
        val kept = if (left.role == Role.VOCABULARY && right.role == Role.CLAIM) right else left
        return kept.withRole(left.role meet right.role)
    }

    /** Quantities meet when equal in the left's unit, which is kept: order changes only the spelling (SPEC §6.2). */
    private fun meetQuantities(left: ScalarValue, right: ScalarValue): Value {
        if (left !is QuantityValue || right !is QuantityValue) {
            val quantity = (left as? QuantityValue) ?: (right as QuantityValue)
            val other = if (left === quantity) right else left
            // A quantity against a string, a boolean, `null`, an instant or a colour: two different values (SPEC §3.3).
            if (other !is NumberValue) return differentData(left, right)
            return meet.differ(ErrorCode.UNIT_MISMATCH, left, right) {
                "${valueText(quantity)} has a unit and ${valueText(other)} has none"
            }
        }
        if (left.dimension != right.dimension) {
            return meet.differ(ErrorCode.UNIT_MISMATCH, left, right) {
                "${valueText(right)} measures ${dimensionText(right.dimension)}, and ${valueText(left)} ${dimensionText(left.dimension)}"
            }
        }
        // Named as a conflict names them, the later first (SPEC §12.2).
        val (later, earlier) = namedInOrder(left, right)
        val same = when (val outcome = sameQuantity(later, earlier, budget)) {
            is Outcome.Ok -> outcome.value
            is Outcome.Refused -> return meet.differ(outcome.code, left, right) { outcome.message }
        }
        if (!same) {
            val equal = left.number.isExact != right.number.isExact && (compareQuantities(left, right, budget) as? Outcome.Ok)?.value == 0
            return differentData(left, right, acrossTheTower = equal)
        }
        return left.withRole(left.role meet right.role)
    }

    /** Two different data for one field; [acrossTheTower] where they differ only in exactness. */
    private fun differentData(left: Value, right: Value, acrossTheTower: Boolean = false): Value {
        val (first, second) = namedInOrder(left, right)
        return meet.differ(ErrorCode.CONFLICT, left, right, hint = meet.editHint(left, right)) {
            "${valueText(first)} and ${valueText(second)} are different values" +
                if (acrossTheTower) " (one is exact, the other a float)" else differingCodePoints(first, second)
        }
    }

    /** Two values a conflict names: the later first. */
    private fun <T : Value> namedInOrder(left: T, right: T): Pair<T, T> = right to left

    fun meetConstraints(left: ConstraintValue, right: ConstraintValue): Value {
        // Two ranges written apart meet to a range of their own, written at neither (SPEC §3.3).
        val twoRanges = left is RangeValue && right is RangeValue && left.span != right.span
        if (!twoRanges && sameConstraint(left, right)) return left.withRole(left.role meet right.role)
        if (left is TypeValue && right is TypeValue) {
            val type = narrowerType(left.type, right.type) ?: return shareNoValue(left, right, ErrorCode.TYPE_MISMATCH)
            return (if (type == left.type) left else right).withRole(left.role meet right.role)
        }
        // Constraints on different kinds of value, a measure's included, are ⊥: no value satisfies both (SPEC §3.3).
        val leftKind = admittedKind(left)
        val rightKind = admittedKind(right)
        if (leftKind != null && rightKind != null && leftKind != rightKind) {
            // Two constraints on quantities of two dimensions: each measures its own (SPEC §6.2).
            if (leftKind is AdmittedKind.Quantity && rightKind is AdmittedKind.Quantity) {
                return constraintsDiffer(ErrorCode.UNIT_MISMATCH, left, right) {
                    "${measured(right)} measures ${dimensionText(rightKind.dimension)}, and ${measured(left)} " +
                        "${dimensionText(leftKind.dimension)}"
                }
            }
            val measures = leftKind is AdmittedKind.Quantity || rightKind is AdmittedKind.Quantity
            val numbers = listOf(leftKind, rightKind).all { it == AdmittedKind.Number || it is AdmittedKind.Quantity }
            val unitsDiffer = measures && (numbers || left is MeasureValue || right is MeasureValue)
            return shareNoValue(left, right, if (unitsDiffer) ErrorCode.UNIT_MISMATCH else ErrorCode.TYPE_MISMATCH)
        }
        if (left is RangeValue && right is RangeValue) {
            val role = left.role meet right.role
            // A comparison with no answer is ⊥, so the meet never depends on which range is on which side (SPEC §3.3).
            val met = tighter(left.low, right.low, higher = true).then { low ->
                tighter(left.high, right.high, higher = false).map { high ->
                    // The narrower keeps its place, the later where they are one; one made of both is placed at the later (SPEC §12.2).
                    when {
                        sameBound(low, right.low) && sameBound(high, right.high) -> right.copy(role = role)
                        low === left.low && high === left.high -> left.copy(role = role)
                        else -> RangeValue(low, high, right.span, role)
                    }
                }
            }
            fun refused(refusal: Outcome.Refused) = constraintsDiffer(refusal.code, left, right) { refusal.message }
            val range = when (met) {
                is Outcome.Ok -> met.value
                is Outcome.Refused -> return refused(met)
            }
            return when (val empty = range.admitsNothing(budget)) {
                is Outcome.Refused -> refused(empty)
                is Outcome.Ok -> if (!empty.value) range else shareNoValue(left, right, ErrorCode.OUT_OF_RANGE)
            }
        }
        // Everything else conjoins (`#int & 0..59`); a conjunction meets part by part before this ([Meet.meetByKind]).
        return ConjunctionValue(listOf(left, right), role = left.role meet right.role)
    }

    /** One constraint wherever it is written, in either role: an idempotent meet keeps it once (SPEC §3.3). */
    private fun sameConstraint(left: Value, right: Value): Boolean = sameArm(left, right.withRole(left.role), budget, meet.readToCompare)

    private sealed interface AdmittedKind {
        data object Number : AdmittedKind

        data object Text : AdmittedKind

        data object Instant : AdmittedKind

        data class Tagged(val tag: String) : AdmittedKind

        data object Pattern : AdmittedKind

        data object Function : AdmittedKind

        data class Quantity(val dimension: Map<String, Int>) : AdmittedKind
    }

    /** Null for a constraint that could admit several kinds, or a facet. */
    private fun admittedKind(constraint: Value): AdmittedKind? = when (constraint) {
        is TypeValue -> when (constraint.type) {
            PrimitiveType.INT, PrimitiveType.RATIONAL, PrimitiveType.FLOAT -> AdmittedKind.Number
            PrimitiveType.STRING -> AdmittedKind.Text
            PrimitiveType.INSTANT -> AdmittedKind.Instant
            PrimitiveType.COLOR -> AdmittedKind.Tagged(COLOR_TAG)
            PrimitiveType.PATTERN -> AdmittedKind.Pattern
            PrimitiveType.FUNCTION -> AdmittedKind.Function
        }
        is RangeValue -> when (val bound = constraint.bound) {
            is NumberValue -> AdmittedKind.Number
            is QuantityValue -> AdmittedKind.Quantity(bound.dimension)
            is InstantValue -> AdmittedKind.Instant
            else -> null
        }
        is TagTypeValue -> AdmittedKind.Tagged(constraint.tag)
        is PatternValue -> AdmittedKind.Text
        is MeasureValue -> AdmittedKind.Quantity(constraint.dimension)
        else -> null
    }

    /** The narrower primitive: `#int & #rational` is `#int`, and `#int & #float` has none. */
    private fun narrowerType(left: PrimitiveType, right: PrimitiveType): PrimitiveType? = when {
        left == right -> left
        left == PrimitiveType.INT && right == PrimitiveType.RATIONAL -> left
        left == PrimitiveType.RATIONAL && right == PrimitiveType.INT -> right
        else -> null
    }

    /** Two constraints no value satisfies both of. */
    private fun shareNoValue(left: Value, right: Value, code: ErrorCode) =
        constraintsDiffer(code, left, right) { "${valueText(right)} and ${valueText(left)} share no value" }

    /** Two constraints that share no value, each noted by what it is (SPEC §12.2). */
    private fun constraintsDiffer(code: ErrorCode, left: Value, right: Value, message: () -> String) =
        meet.differ(code, left, right, ::constraintNote, { if (it is MeasureValue) "the measure" else "the constraint" }, message = message)

    /** A constraint on quantities as a message names it: a measure `` `~m` ``, else `the range …`. */
    private fun measured(constraint: Value): String =
        if (constraint is MeasureValue) quoted("~${constraint.name}") else "the range ${valueText(constraint)}"

    /** [value] checked against [type]: kept, in the role they meet to, where it holds. */
    fun check(type: TypeValue, value: Value): Value {
        val holds = when (type.type) {
            PrimitiveType.INT -> value is NumberValue && value.isInteger
            PrimitiveType.RATIONAL -> value is NumberValue && value.isExact
            PrimitiveType.FLOAT -> value is NumberValue && value.isFloat
            PrimitiveType.STRING -> value is StringValue
            PrimitiveType.PATTERN -> value is PatternValue
            PrimitiveType.INSTANT -> value is InstantValue
            PrimitiveType.COLOR -> value is TaggedValue && value.tag == COLOR_TAG
            PrimitiveType.FUNCTION -> value is FunctionValue
        }
        if (holds) return value.withRole(type.role meet value.role)
        return notOfType(value, withArticle(type.type.spelled), type, "the type")
    }

    /** [value] checked against a host's tag's [type]: kept, in the role they meet to, where it is a value of that tag (SPEC §8.1). */
    fun check(type: TagTypeValue, value: Value): Value {
        if (value is TaggedValue && value.tag == type.tag) return value.withRole(type.role meet value.role)
        return notOfType(value, withArticle("#${type.tag}"), type, "the type")
    }

    /** [value] is not [type] (`an #int`), said at it, noting as [note] the [constraint] that admits only that type. */
    private fun notOfType(value: Value, type: String, constraint: Value, note: String) =
        meet.refuse(ErrorCode.TYPE_MISMATCH, value, constraint, note) {
            "${valueText(value)} is not $type"
        }

    /** [value] within [range]: kept, in the role they meet to, where it holds. */
    fun check(range: RangeValue, value: Value): Value {
        fun refused(code: ErrorCode, message: String) = meet.refuse(code, value, range, "the range") { message }
        val instants = range.bound is InstantValue
        val ofItsKind = if (instants) value is InstantValue else isNumeric(value)
        if (!ofItsKind) {
            val kind = when {
                instants -> "an #instant"
                range.bound is QuantityValue -> "a quantity"
                else -> "a #number"
            }
            return notOfType(value, kind, range, "the range")
        }
        // Each bound against the value, named first as the later operand (SPEC §12.2); no answer for a level of a non-positive quantity.
        val lowOrder = range.low?.let { compared(it, value, budget) }
        val highOrder = range.high?.let { compared(it, value, budget) }
        val refused = listOf(lowOrder, highOrder).firstNotNullOfOrNull { it as? Outcome.Refused }
        if (refused != null) return refused(refused.code, refused.message)
        val lowAbove = (lowOrder as? Outcome.Ok)?.value
        val highBelow = (highOrder as? Outcome.Ok)?.value
        if ((range.low?.rangeBound != null && lowAbove == null) || (range.high?.rangeBound != null && highBelow == null)) {
            val bound = range.low?.takeIf { it.rangeBound != null } ?: range.bound
            return refused(ErrorCode.UNIT_MISMATCH, unitsDisagree(value, "the range ${valueText(range)}", bound))
        }
        if ((lowAbove != null && lowAbove > 0) || (highBelow != null && highBelow < 0)) {
            return refused(ErrorCode.OUT_OF_RANGE, "${valueText(value)} is outside ${valueText(range)}")
        }
        return value.withRole(range.role meet value.role)
    }

    /** Why [value] and [other], written as [otherText], do not compare: one has a unit and one none, or two dimensions. */
    private fun unitsDisagree(value: Value, otherText: String, other: Value): String = when {
        value is QuantityValue && other is QuantityValue ->
            "${valueText(value)} measures ${dimensionText(value.dimension)}, and $otherText ${dimensionText(other.dimension)}"
        value is QuantityValue -> "${valueText(value)} has a unit and $otherText has none"
        else -> "$otherText has a unit and ${valueText(value)} has none"
    }

    /** A pattern against anything (SPEC §8.2): tests a string, refines `#string`, is data to `#pattern`, else ⊥; [onLeft] if earlier. */
    fun meetPattern(pattern: PatternValue, other: Value, onLeft: Boolean): Value = when {
        // A pattern given as data is a value (SPEC §8.2): one with another pattern of the same text, else a conflict.
        other is PatternValue && (pattern.isDatum || other.isDatum) ->
            when {
                pattern.pattern == other.pattern -> pattern.copy(isDatum = true).withRole(pattern.role meet other.role)
                onLeft -> differentData(pattern.copy(isDatum = true), other.copy(isDatum = true))
                else -> differentData(other.copy(isDatum = true), pattern.copy(isDatum = true))
            }
        other is PatternValue ->
            if (pattern.pattern == other.pattern) {
                pattern.withRole(pattern.role meet other.role)
            } else {
                ConjunctionValue(listOf(pattern, other), role = pattern.role meet other.role)
            }
        other is StringValue -> checkPattern(pattern, other)
        // A measure against anything but its quantities is decided by their kinds (SPEC §3.3).
        other is MeasureValue -> if (onLeft) meetConstraints(pattern, other) else meetConstraints(other, pattern)
        other is TypeValue && other.type == PrimitiveType.STRING -> pattern.withRole(pattern.role meet other.role)
        other is TypeValue && other.type == PrimitiveType.PATTERN -> pattern.copy(isDatum = true).withRole(pattern.role meet other.role)
        // Another kind of constraint shares no value; a pattern given as data refuses what is not a string, as a shape does (SPEC §8.2).
        other is ConstraintValue ->
            if (onLeft) shareNoValue(pattern, other, ErrorCode.TYPE_MISMATCH) else shareNoValue(other, pattern, ErrorCode.TYPE_MISMATCH)
        else -> meet.clash(ErrorCode.TYPE_MISMATCH, other, pattern, "the pattern") {
            "${valueText(other)} is not a #string"
        }
    }

    /** `#pattern` from the type side: a pattern satisfies it and becomes data (SPEC §8.2). */
    private fun checkPattern(pattern: PatternValue, value: Value): Value {
        if (value !is StringValue) return notOfType(value, "a #string", pattern, "the pattern")
        if (!pattern.pattern.matches(value.value, budget)) {
            if (budget.isExhausted) return budget.bottom()
            return meet.refuse(ErrorCode.PATTERN_MISMATCH, value, pattern, "the pattern") {
                "${valueText(value)} does not match ${valueText(pattern)}"
            }
        }
        return value.withRole(pattern.role meet value.role)
    }

    /** An axis's keys admit its keys, a measure's any unit of its dimension, and meet the same keys (SPEC §6.1). */
    fun meetKeys(keys: AxisKeysValue, other: Value, onLeft: Boolean): Value = when {
        other is AxisKeysValue && keys.sameKeys(other) -> keys.withRole(keys.role meet other.role)
        other is AxisKeyValue && keys.admits(other) -> other.withRole(keys.role meet other.role)
        other is ConstraintValue ->
            if (onLeft) shareNoValue(keys, other, ErrorCode.TYPE_MISMATCH) else shareNoValue(other, keys, ErrorCode.TYPE_MISMATCH)
        else -> meet.refuse(ErrorCode.TYPE_MISMATCH, other, keys, "the keys") {
            "${valueText(other)} is no key of ${quoted("~${keys.axis}")}"
        }
    }

    /** A measure admits any quantity of its dimension, in any unit, keeping its spelling (SPEC §6.2). */
    fun check(measure: MeasureValue, value: Value): Value = when {
        value is QuantityValue && value.dimension == measure.dimension -> value.withRole(measure.role meet value.role)
        else -> meet.refuse(ErrorCode.UNIT_MISMATCH, value, measure, "the measure") {
            if (value is QuantityValue) {
                "${valueText(value)} measures ${dimensionText(value.dimension)}, and ${quoted("~${measure.name}")} " +
                    "${dimensionText(measure.dimension)}"
            } else {
                "${valueText(value)} is not a quantity of ${quoted("~${measure.name}")}"
            }
        }
    }

    /** Whether two bounds are one: alike open, or equal. */
    private fun sameBound(left: Value?, right: Value?): Boolean = when {
        left === right -> true
        left?.rangeBound != null && right?.rangeBound != null -> (compared(left, right, budget) as? Outcome.Ok)?.value == 0
        else -> left?.rangeBound == null && right?.rangeBound == null
    }

    /** The [higher] of two lows or the lower of two highs, or why they do not compare; one left out, or not a number, constrains nothing. */
    private fun tighter(left: Value?, right: Value?, higher: Boolean): Outcome<Value?> {
        if (left?.rangeBound == null) return Outcome.Ok(right)
        if (right?.rangeBound == null) return Outcome.Ok(left)
        // Compared later first, as a refusal names them.
        return (compared(right, left, budget) ?: Outcome.Ok(0)).map { order -> if ((order <= 0) == higher) left else right }
    }

    /** Two kinds that never meet, said as two values that differ are (SPEC §12.2). */
    fun mismatch(left: Value, right: Value): Value {
        untranslated(left, right)?.let { message ->
            return meet.differ(ErrorCode.CONFLICT, left, right, hint = {
                "give it for each key, or once for all"
            }) { message }
        }
        val (first, second) = namedInOrder(left, right)
        return meet.differ(ErrorCode.CONFLICT, left, right, hint = meet.editHint(left, right)) {
            "${valueText(first)} and ${valueText(second)} are different kinds of value"
        }
    }

    /** A value given for no key of a facet, which makes it every key's, against values given for some keys (SPEC §6.4); null otherwise. */
    private fun untranslated(left: Value, right: Value): String? {
        val keyed = left as? KeyedValue ?: right as? KeyedValue ?: return null
        val text = (if (keyed === left) right else left).takeIf { it is ScalarValue } ?: return null
        // The keys it writes, read unread: a shape writes none, nor does a slot it leaves open (SPEC §7.4).
        val written = if (keyed.role == Role.VOCABULARY) emptySet() else writtenOf(keyed.fields).filterValues { !it.isUnfilled }.keys
        // Named by the facet whose stamp made the struct, never by keys that only look like a facet's (SPEC §6.3).
        val stamps = (keyed as? StructValue)?.stamps.orEmpty()
        val facet = meet.facets().firstOrNull { facet -> stamps.any { it.facet == facet.name } && written.all { facet.admits(it, budget) } }
            ?: return null
        // Where it writes none, it is the text its stamps mark (SPEC §6.3).
        val keys = written.ifEmpty { stamps.filter { it.facet == facet.name }.map { it.key }.toSet() }
        return "${valueText(text)}, given for no ${quoted("~${facet.name}")} key, is not the text for " +
            "${listed(keys.map(::stringText))}"
    }
}

/** Whether its low bound lies above its high one, so it admits nothing (SPEC §5.3); refused where the bounds have no order. */
internal fun RangeValue.admitsNothing(budget: Budget): Outcome<Boolean> {
    if (low == null || high == null) return Outcome.Ok(false)
    return (compared(low, high, budget) ?: Outcome.Ok(0)).map { it > 0 }
}

/** Its low bound, or its high one where it is open below: either says what it runs between (SPEC §5.3). */
internal val RangeValue.bound: Value get() = low ?: high!!

/** Whether two scalars meet as one value (SPEC §3.3): numbers only within one exactness; null across kinds or dimensions. */
internal fun sameValue(left: Value, right: Value, budget: Budget): Boolean? = when {
    left is NumberValue && right is NumberValue -> left.isExact == right.isExact && numbersEqual(left, right)
    left is QuantityValue && right is QuantityValue ->
        if (left.dimension != right.dimension) null else (sameQuantity(left, right, budget) as? Outcome.Ok)?.value == true
    else -> sameData(left, right)
}

/** Strings, booleans, `null`, instants, colours and an axis's keys, each one value wherever written; an instant by its point, a colour by its channels. */
internal fun sameData(left: Value, right: Value): Boolean? = when {
    left is StringValue && right is StringValue -> left.value == right.value
    left is BooleanValue && right is BooleanValue -> left.value == right.value
    left is NullValue && right is NullValue -> true
    left is InstantValue && right is InstantValue -> left.epochMillis == right.epochMillis
    left is TaggedValue && right is TaggedValue -> left.tag == right.tag && left.text == right.text
    left is AxisKeyValue && right is AxisKeyValue -> left.sameKey(right)
    else -> null
}

/** A number or a quantity, what arithmetic takes (SPEC §6.2). */
internal fun isNumeric(value: Value): Boolean = value is NumberValue || value is QuantityValue

/** What a range may run between (SPEC §5.3). */
internal enum class RangeBound { NUMBER, QUANTITY, INSTANT }

/** The bound a range may run from at this value, or null. */
internal val Value.rangeBound: RangeBound?
    get() = when (this) {
        is NumberValue -> RangeBound.NUMBER
        is QuantityValue -> RangeBound.QUANTITY
        is InstantValue -> RangeBound.INSTANT
        else -> null
    }

/** Exact on the tower, float if either is, in the left's unit, or why [right] has no number there; null for two kinds (SPEC §5.3, §6.2). */
private fun compared(left: Value, right: Value, budget: Budget): Outcome<Int>? = when {
    left is NumberValue && right is NumberValue -> Outcome.Ok(left.compareTo(right))
    left is InstantValue && right is InstantValue -> Outcome.Ok(left.epochMillis.compareTo(right.epochMillis))
    left is QuantityValue && right is QuantityValue && left.dimension == right.dimension -> compareQuantities(left, right, budget)
    else -> null
}

/** How a constraint's error notes the other constraint: a measure by its role, as a value meeting it notes it (SPEC §12.2). */
private fun constraintNote(other: Value): String = if (other is MeasureValue) "the measure" else "the other constraint"

/** Where two strings that read alike differ, the [later] first: the first code point that does, as each holds it. */
private fun differingCodePoints(later: Value, earlier: Value): String {
    if (later !is StringValue || earlier !is StringValue) return ""
    if (nfc(later.value) != nfc(earlier.value) && valueText(later) != valueText(earlier)) return ""
    val mine = later.value.codePoints().toArray()
    val theirs = earlier.value.codePoints().toArray()
    var at = 0
    while (at < mine.size && at < theirs.size && mine[at] == theirs[at]) at++
    fun named(points: IntArray) = points.getOrNull(at)?.let(::codePointName) ?: "the end"
    return " — at code point ${at + 1}, ${named(mine)} and ${named(theirs)}"
}
