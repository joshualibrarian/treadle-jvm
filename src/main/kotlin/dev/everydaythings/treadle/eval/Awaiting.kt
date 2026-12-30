package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.accessed
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.alreadySaid
import dev.everydaythings.treadle.value.answers

/** Open to an operator in a shape: no value yet, and no error, as the field reading it is read again where the shape is met (SPEC §3.5). */
internal fun isLeftOpen(value: Value): Boolean = when (value) {
    is Top, is Awaiting -> true
    is ConstraintValue -> !value.answers
    is DisjunctionValue -> true
    else -> false
}

/** Open to a host's function in a shape: what is open to an operator, or a container the shape writes that does not answer (SPEC §4.3, §10.2). */
internal fun holdsLeftOpen(value: Value): Boolean = isLeftOpen(value) ||
    (value is ListValue || value is KeyedValue) && value.role == Role.VOCABULARY && !value.alreadySaid && !value.answers

/** A shape's value read from what it leaves open: none yet, awaiting what [reads] await. */
internal fun awaiting(span: Span, role: Role, vararg reads: Pair<Expr?, Value>): Value =
    Awaiting(reads.flatMapTo(linkedSetOf()) { (expression, value) -> awaitedBy(expression, value) }, span = span, role = role)

/** If [value] is open, the field [expression] reads or an access's receiver's, else what [value] awaits; no [expression] for the host's. */
internal fun awaitedBy(expression: Expr?, value: Value): Set<String> {
    if (!isLeftOpen(value)) return emptySet()
    val read = expression?.accessed
    return if (read is Reference && !read.isDefinition) setOf(read.name) else (value as? Awaiting)?.names.orEmpty()
}
