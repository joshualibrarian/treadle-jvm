package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span

/** An answer, or the error's code and message that say why there is none. */
internal sealed interface Outcome<out T> {
    data class Ok<out T>(val value: T) : Outcome<T>

    data class Refused(val code: ErrorCode, val message: String) : Outcome<Nothing> {
        /** Its ⊥ at [span]; a budget's has no place, as it belongs to the load or the run (SPEC §11). */
        fun bottomAt(span: Span): Bottom = Bottom.of(code, if (code.isBudget) Span.SYNTHETIC else span, message)
    }
}

internal inline fun <T, R> Outcome<T>.then(next: (T) -> Outcome<R>): Outcome<R> = when (this) {
    is Outcome.Ok -> next(value)
    is Outcome.Refused -> this
}

internal inline fun <T, R> Outcome<T>.map(transform: (T) -> R): Outcome<R> = when (this) {
    is Outcome.Ok -> Outcome.Ok(transform(value))
    is Outcome.Refused -> this
}

/** The budget's refusal, in its own code and message once it has latched. */
internal fun Budget.refused(): Outcome.Refused {
    val reason = exhaustion ?: return Outcome.Refused(ErrorCode.BUDGET_STEPS, "the evaluation budget is spent")
    return Outcome.Refused(reason.code, reason.message)
}

/** ⊥ for an exhausted budget, unplaced: exhaustion belongs to the whole load or run, reported once (SPEC §11). */
internal fun Budget.bottom(): Bottom = refused().let { Bottom.of(it.code, Span.SYNTHETIC, it.message) }

/** [value], the host's data read; where a budget refused it, that exhausts this load's or run's, as any exhaustion does (SPEC §11). */
internal fun Budget.spentOn(value: Value): Value {
    val past = (value as? Bottom)?.error?.takeIf { it.code.isBudget } ?: return value
    exhaust(past.code, past.message)
    return bottom()
}
