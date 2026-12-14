package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.ContainerReader
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.RuleOperand
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.given
import dev.everydaythings.treadle.value.mapOperands
import dev.everydaythings.treadle.value.notedAt

/** What an operand before an edit still constrains: a shape's constraints without the data it gives, a claim's nothing (SPEC §9). */
internal class Constraint(private val meet: Meet) {
    private val fold: Fold get() = meet.fold

    /** What [operand], before an edit, still constrains: a claim's term nothing, a vocabulary term its constraint part, a shape's field its operands'. */
    fun of(operand: Operand): Value = when {
        operand.kind != Operand.Kind.TEMPLATE || operand.entry.operands.singleOrNull() === operand -> of(
            operand.thunk.force(),
            operand.readsFields,
        )
        else -> operand.entry.operands.mapOperands(::constrained).let { kept ->
            kept.singleOrNull()?.thunk?.force()
                ?: fold.of(kept, operand.entry.thunk.name.orEmpty())
        }
    }

    /** [value], a term that reads the claim's fields where [readsFields]: so computed, it is data, ⊥ or not, but where it constrains (SPEC §9). */
    private fun of(value: Value, readsFields: Lazy<Boolean>?): Value =
        if (value !is ConstraintValue && value !is FunctionValue && readsFields?.value == true) Top(span = value.span) else of(value)

    /** [value] without the data it gives: types, ranges, patterns, measures, `_`, a function and a disjunction without its default stay. */
    fun of(value: Value): Value = when {
        value is Bottom -> Bottom.unsaid(value.error)
        // A disjunction of shapes is a shape wherever it is written (SPEC §3.2, §3.4).
        value is DisjunctionValue && value.isOfShapes -> undefaultedOf(value)
        value.role == Role.CLAIM -> Top(span = value.span)
        // A list of data is a datum, its kind with it; a container's kind, and a list's that holds one, constrain.
        value is KeyedValue || value is ListValue && !value.isDatum -> meet.memory.constrainedOf(value) ?: made(value)
        value is DisjunctionValue -> undefaultedOf(value)
        // What a shape gives is dropped (SPEC §9).
        value.given -> Top(span = value.span).also { meet.memory.made(it, listOf(value)) }
        else -> value
    }

    /** [disjunction] without its default (SPEC §9). */
    private fun undefaultedOf(disjunction: DisjunctionValue): Value =
        undefaulted(disjunction).also { meet.memory.made(it, listOf(disjunction)) }

    private val ListValue.isDatum: Boolean
        get() = tailThunk == null &&
            itemThunks.all { item -> item.force().let { it.given && (it is ScalarValue || it is ListValue && it.isDatum) } }

    private fun made(container: Value): Value {
        val budget = meet.budget
        if (!budget.step()) return budget.bottom()
        val beneath = when (container) {
            is StructValue -> container.copy(fields = fieldsOf(container.fields), keyRules = rulesOf(container.keyRules))
            is SequenceValue -> container.copy(fields = fieldsOf(container.fields), keyRules = rulesOf(container.keyRules))
            is ListValue -> container.copy(
                itemThunks = container.itemThunks.map(::beneath),
                tailThunk = container.tailThunk?.let(::beneath),
            )
            else -> container
        }
        meet.memory.constrained(container, beneath)
        return beneath
    }

    private fun beneath(thunk: Thunk): Thunk = Thunk.lazy(name = thunk.name, span = thunk.span) { of(thunk.force()) }

    /** Each key rule as what its shape constrains: what a rule gives is data an edit replaces (SPEC §4.2). */
    private fun rulesOf(rules: List<KeyRule>): List<KeyRule> = rules.map { rule ->
        val shape = rule.shapeThunk ?: return@map rule
        KeyRule(
            rule.predicate,
            beneath(shape),
            rule.span,
            rule.sourceLiteral,
            rule.readInContainer?.let { read -> { of(read(it)) } },
            rule.origin ?: rule,
        )
    }

    /** Each field as its operands constrain it, wherever it is read: here, or in the container it lands in. */
    private fun fieldsOf(fields: Map<String, Binding>): Map<String, Binding> = fields.mapValues { (_, field) ->
        val operands = field.operands.mapOperands(::constrained)
        field.copy(
            thunk = operands.singleOrNull()?.thunk ?: fold.thunk(operands, field.thunk.name, field.thunk.span),
            readInContainer = fold.reader(operands, field.thunk.name),
            operands = operands,
        )
    }

    /** What [operand] constrains, here and in each container it lands in; a key rule's judging the operands [judging] where given. */
    fun constrained(operand: Operand, judging: List<Operand>? = null): Operand {
        val thunk = Thunk.lazy(name = operand.thunk.name, span = operand.thunk.span) { of(operand) }
        val reader = operand.reader?.let { read -> ContainerReader { container -> of(read(container), operand.readsFields) } }
        return if (operand is RuleOperand) {
            RuleOperand(
                thunk,
                operand.entry,
                operand.rule,
                operand.dataOnly,
                reader,
                operand.judging,
                judging ?: operand.judged,
            )
        } else {
            Operand(thunk, operand.entry, Operand.Kind.HANDED, reader, operand.span)
        }
    }
}

/** [value] without its description: an edit replacing a struct takes what describes it too, and meets only its shapes (SPEC §4.4, §9). */
internal fun undescribed(value: Value): Value = when {
    value !is KeyedValue || value.annotations.isEmpty() -> value
    value is StructValue -> value.copy(annotations = emptyMap(), saidByClaim = emptySet())
    value is SequenceValue -> value.copy(annotations = emptyMap(), saidByClaim = emptySet())
    else -> value
}

/** A disjunction's arms with no default, written nowhere: what a default constrains once an edit replaces the default. */
private fun undefaulted(disjunction: DisjunctionValue): Value = if (disjunction.defaults.isEmpty()) {
    disjunction
} else {
    disjunction.copy(
        arms = disjunction.arms.map { it.copy(isDefault = false, marks = emptySet()) },
        span = Span.SYNTHETIC,
        ambiguity = null,
        madeAt = disjunction.notedAt,
    )
}
