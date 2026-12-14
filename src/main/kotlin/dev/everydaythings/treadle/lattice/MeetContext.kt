package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Judging
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value

/** How a meet is being made; a meet started now and made later is made as it was started. */
internal data class MeetContext(
    /** Where the meet is written: the shapes it composes there are one value, however often it reaches them (SPEC §3.2). */
    val site: Span? = null,
    /** Probing a disjunction's arm: strict, and nothing distributes into it (SPEC §3.4). */
    val probing: Boolean = false,
    /** The edit whose replacement is being met, which offers no edit of its own (SPEC §9). */
    val edit: Binding? = null,
    /** Between two entries of a field, what `=` at the later would make of it; nothing for one expression's operands (SPEC §9). */
    val laterEntry: LaterEntry = LaterEntry.NONE,
    /** Composing two shapes, whose entries no edit replaces (SPEC §9). */
    val betweenShapes: Boolean = false,
    /** Composing a definition's declarations, whose own annotations are claims an edit could replace (SPEC §4.4, §9). */
    val composingDeclarations: Boolean = false,
    /** Meeting what two sides say of themselves: an annotation outlives an edit, so one an edit writes can be replaced (SPEC §4.4, §9). */
    val annotating: Boolean = false,
    /** The data key rules judged in a claim around this meet, at any depth: judged again here, it would give itself (SPEC §3.2). */
    val judgedAround: List<Judging> = emptyList(),
    /** The judging this meet is part of: a key rule judging a shape's data in one claim's field, set aside by none (SPEC §4.2). */
    val judging: Judging? = null,
    /** Folding one operand of a field by itself: keys its sequences leave unordered are the field's to order (SPEC §3.7, §12.2). */
    val byItself: Boolean = false,
)

/** What `=` at the later of two entries of a field would make of it (SPEC §9). */
internal enum class LaterEntry {
    /** An edit of the earlier: both are literals of the field's own chain. */
    SEPARATE,

    /** No edit: the later was handed over, by a name, a call, a ternary or an arm, from an `=` entry. */
    HANDED_EDIT,

    NONE,
}

internal inline fun <T> Meet.within(context: MeetContext, block: () -> T): T {
    val outer = this.context
    this.context = context
    try {
        return block()
    } finally {
        this.context = outer
    }
}

/** A meet started now and made later, in this context. */
internal fun Meet.lazyMeet(span: Span = Span.SYNTHETIC, name: String? = null, definedAt: String? = null, compute: () -> Value): Thunk {
    val started = context
    return Thunk.lazy(name = name, span = span, definedAt = definedAt) { within(started, compute) }
}

/** [block], within a composition of shapes where [rule] composes, whose entries no edit replaces however deep (SPEC §9). */
internal inline fun <T> Meet.composing(rule: Rule, block: () -> T): T =
    if (rule != Rule.COMPOSE || context.betweenShapes) block() else within(context.copy(betweenShapes = true), block)

/** [block] outside any probe: an expression a probe merely reads first keeps its meets as written. */
internal inline fun <T> Meet.unprobed(block: () -> T): T = within(context.copy(probing = false), block)

/** [block] as an expression of its own: written nowhere yet, in no chain, and no probe. */
internal inline fun <T> Meet.outside(block: () -> T): T = within(MeetContext(edit = context.edit), block)

internal inline fun <T> Meet.inProbe(block: () -> T): T = within(context.copy(probing = true), block)

/** [block] as the meet of [edit]'s replacement. */
internal inline fun <T> Meet.inEdit(edit: Binding?, block: () -> T): T = if (edit ==
    null
) {
    block()
} else {
    within(context.copy(edit = edit), block)
}

/** [block], as the meet a document writes at [site]. */
internal inline fun <T> Meet.written(site: Span, block: () -> T): T = within(context.copy(site = site, laterEntry = LaterEntry.NONE), block)
