package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.notedAt

/** This value, a ⊥ with no place of its own, pointed to at [span]; a budget's exhaustion names no place (SPEC §11, §12.2). */
internal fun Value.placedAt(span: Span): Value =
    if (this !is Bottom || error.code.isBudget || this.span.isWritten || !span.isWritten) this else saying(error.copy(span = span))

/** A meet's error about [judged] beside [other] as [note], pointed to at the one [atOther] chooses where written (SPEC §12.2, §12.6). */
internal fun Meet.clash(
    code: ErrorCode,
    judged: Value,
    other: Value?,
    note: String,
    more: List<TreadleError.Related> = emptyList(),
    atOther: Boolean = false,
    valueNoted: Boolean = true,
    judgedNote: String = "the value",
    hint: (() -> String?)? = null,
    message: () -> String,
): Bottom {
    val judgedAt = judged.notedAt
    val otherAt = other?.notedAt ?: Span.SYNTHETIC
    val related = ArrayList<TreadleError.Related>(2 + more.size)
    if (valueNoted) related.add(TreadleError.Related(judgedNote, judged.span))
    if (other != null) related.add(TreadleError.Related(note, otherAt))
    related.addAll(more)
    val (at, beside) = if (atOther) otherAt to judgedAt else judgedAt to otherAt
    val hostBuilt = forHost && (!at.isWritten || other != null && !otherAt.isWritten)
    val span = (if (hostBuilt) null else firstWritten(at, beside)) ?: Span.SYNTHETIC
    return Bottom(TreadleError(code, span, related, hint, compose = message).judgingField().between(judged, other))
}

/** Two values or constraints disagreeing: the claim's judged against a shape's, whichever operand brings it, else [right] (SPEC §12.2). */
internal fun Meet.differ(
    code: ErrorCode,
    left: Value,
    right: Value,
    note: (other: Value) -> String = { THE_OTHER_VALUE },
    judgedNote: (judged: Value) -> String = { "the value" },
    hint: (() -> String?)? = null,
    message: () -> String,
): Bottom {
    val (judged, other) = if (claimsFirstOf(left, right) == true) left to right else right to left
    return clash(code, judged, other, note(other), judgedNote = judgedNote(judged), hint = hint, message = message)
}

/** [value] that [constraint] refuses: pointed to at the value, or at the constraint where a claim wrote that and a shape the value (SPEC §12.2). */
internal fun Meet.refuse(
    code: ErrorCode,
    value: Value,
    constraint: Value,
    note: String,
    hint: (() -> String?)? = null,
    message: () -> String,
): Bottom = clash(code, value, constraint, note, atOther = claimsFirstOf(constraint, value) == true, hint = hint, message = message)

/** Of [first] and [second], the claim's where one is a claim's and the other a shape's; null for both or neither (SPEC §12.2). */
internal fun claimsOf(first: Value, second: Value): Value? = when (claimsFirstOf(first, second)) {
    true -> first
    false -> second
    null -> null
}

/** Whether [first] is the claim's, the other a shape's; null where both or neither are. */
private fun claimsFirstOf(first: Value, second: Value): Boolean? {
    val firstIsNoShape = !first.isGivenByShape
    return if (firstIsNoShape != !second.isGivenByShape) firstIsNoShape else null
}

/** A shape's, unless a facet stamped it as the text of the fragment that wrote it (SPEC §6.3). */
private val Value.isGivenByShape: Boolean get() = isShapeTerm && (this as? StructValue)?.stamps.isNullOrEmpty()

/** How a conflict's note names the value the judged one met. */
private const val THE_OTHER_VALUE: String = "the other value"

internal fun firstWritten(vararg spans: Span?): Span? = spans.firstOrNull { it?.isWritten == true }
