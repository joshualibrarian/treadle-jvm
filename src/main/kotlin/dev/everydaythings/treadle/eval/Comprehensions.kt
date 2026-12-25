package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.EachItem
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.ForEntry
import dev.everydaythings.treadle.syntax.GeneratorEntry
import dev.everydaythings.treadle.syntax.IfEntry
import dev.everydaythings.treadle.syntax.Iteration
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.Generator
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.valueText
import java.math.BigInteger

/** Comprehensions, conditional entries and `each` (SPEC §7.2, §7.3): a comprehension's fields generated at load from load-known data. */
internal class Comprehensions(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget

    /** The fields [generator] generates into [into] at [named], in order, and into [failures] those a ⊥ left deciding none (SPEC §12.2). */
    fun generate(
        generator: GeneratorEntry,
        scope: Scope,
        role: Role,
        bodyScope: Scope,
        named: String,
        into: MutableMap<String, Binding>,
        failures: MutableList<Pair<Generator, Bottom>>,
        /** A round's field at a key, as one of the entries of its name the literal writes. */
        contributed: (String, Binding) -> Binding,
    ): Bottom? {
        val generated = linkedMapOf<String, Binding>()

        // A key two rounds generate is one field, their values met (SPEC §2.2, §7.2).
        fun emit(fields: Map<String, Binding>) = fields.forEach { (key, written) ->
            val field = contributed(key, written)
            val earlier = generated[key]?.writtenByMalformedEntry
            // A field a well-formed entry gives is one the load creates; a malformed entry's creates none (SPEC §11, §12.2).
            if (earlier == null && !field.writtenByMalformedEntry && !budget.field()) return@forEach
            generated.putEntry(key, field, earlier, field.writtenByMalformedEntry) { met, next ->
                evaluator.meet.gather.joined(key, met, next, role)
            }
        }

        // A round emits its template's fields, or gives the ⊥ that ends the comprehension; each of a `for` reads its body anew.
        fun round(frame: Scope): Bottom? {
            val read = { evaluator.evaluateLiteral(generator.body, frame, role, LiteralSite.TEMPLATE, named) }
            val body = if (generator is ForEntry) Thunk.inBody(generator.body.span, read) else read()
            if (body is Bottom) return body
            (body as? KeyedValue)?.let {
                emit(it.fields)
                settlingOf(it.fields)?.let { settling -> failures += settling.failures }
            }
            return null
        }

        when (generator) {
            // `if condition { … }` is one guarded round spliced in place; what the condition reads, its container reads (SPEC §3.5).
            is IfEntry -> when (val verdict = fieldGuard(generator.condition, scope, role)) {
                is Guard.Refused -> return verdict.bottom
                Guard.Fails -> Unit
                Guard.Passes -> round(bodyScope)?.let { return it }
            }
            is ForEntry -> {
                val source = Thunk.deciding { iterated(generator.source, scope, role) }
                val built = generator.source.buildsWhatItReads
                for ((key, value) in evaluator.elementsOf(source, generator.source.span, "a comprehension", named, built) { return it }) {
                    if (!budget.step()) return budget.bottom()
                    val bindings = bindings(generator, key, read(value))
                    when (val verdict = fieldGuard(generator.guard, scope.child(bindings), role)) {
                        is Guard.Refused -> return verdict.bottom
                        Guard.Fails -> continue
                        Guard.Passes -> Unit
                    }
                    round(bodyScope.child(bindings))?.let { return it }
                }
            }
        }
        if (budget.isExhausted) return budget.bottom()
        into.putAll(generated)
        return null
    }

    /** Gives [each]'s list, through [give], the frame of each element its guard admits; null, or what the list is instead (SPEC §7.2). */
    fun each(each: EachItem, scope: Scope, role: Role, give: (Scope) -> Unit): Value? {
        // Its items name nothing a load must know, so a source or a guard that reads an oracle waits for the run.
        val source = Thunk.deciding { iterated(each.source, scope, role) }
        awaitingSource(source, each.source, each.span, role)?.let { return it }
        val built = each.source.buildsWhatItReads
        for ((key, value) in evaluator.elementsOf(source, each.source.span, "an `each`", built = built) { return it }) {
            if (!budget.step()) return budget.bottom()
            val frame = scope.child(bindings(each, key, read(value)))
            when (val verdict = guard(each.guard, frame, role)) {
                is Guard.Refused -> return verdict.bottom
                is Guard.Open -> return awaiting(each.span, role, verdict.guard to verdict.verdict)
                Guard.Fails -> continue
                Guard.Passes -> give(frame)
            }
        }
        return null
    }

    /** In a shape, what an `each`, a sum or a fold gives where its source reads what the shape leaves open: no value yet (SPEC §3.5). */
    fun awaitingSource(source: Value, written: Expr?, span: Span, role: Role): Value? =
        // Only such a read is open: a range is iterated, never read as the constraint it also is.
        if (role == Role.VOCABULARY && (source is Top || source is Awaiting)) awaiting(span, role, written to source) else null

    /** [written] as an iteration reads its source: a range is its integers, and `5..3` has none (SPEC §7.2). */
    fun iterated(written: Expr, scope: Scope, role: Role): Value = when (val source = written.ungrouped) {
        is Range -> evaluator.operators.range(source, scope, role, iterated = true)
        else -> evaluator.defaulted(evaluator.evaluate(source, scope, role), source.span)
    }

    /** [element], read as its round reaches it: a ⊥ one is said there, of what it is about, and bound as it is (SPEC §7.2, §12.2). */
    private fun read(element: Thunk): Thunk = element.also {
        val value = it.force()
        if (value is Bottom && !value.error.code.isBudget) evaluator.errors.report(value.error)
    }

    /** [iteration]'s variables bound to an element, its [key] and its [value]; `_` binds nothing (SPEC §2.3). */
    private fun bindings(iteration: Iteration, key: Value, value: Thunk): Map<String, Thunk> {
        val bindings = LinkedHashMap<String, Thunk>(2)
        iteration.keyVariable?.name?.takeIf { it != "_" }?.let { bindings[it] = Thunk.of(key) }
        iteration.valueVariable.name.takeIf { it != "_" }?.let { bindings[it] = value }
        return bindings
    }

    private sealed interface Guard {
        /** A verdict that decides, as a comprehension's guard must, since it decides which fields exist (SPEC §7.3). */
        sealed interface Decided : Guard

        data object Passes : Decided

        data object Fails : Decided

        class Refused(val bottom: Bottom) : Decided

        /** In a shape, a [guard] whose [verdict] reads what the shape leaves open: none yet (SPEC §3.5). */
        class Open(val guard: Expr, val verdict: Value) : Guard
    }

    /** Whether [guard], a #bool, admits the element [frame] binds (SPEC §7.2). */
    private fun guard(guard: Expr?, frame: Scope, role: Role): Guard {
        if (guard == null) return Guard.Passes
        return when (val verdict = evaluator.defaulted(Thunk.deciding { evaluator.evaluate(guard, frame, role) }, guard.span)) {
            is Bottom -> Guard.Refused(verdict)
            is KeyedValue -> Guard.Refused(stillDeciding(verdict, guard.span) ?: notABool(guard, verdict))
            is BooleanValue -> if (verdict.value) Guard.Passes else Guard.Fails
            is Top, is Awaiting -> if (role == Role.VOCABULARY) Guard.Open(guard, verdict) else Guard.Refused(notABool(guard, verdict))
            else -> Guard.Refused(notABool(guard, verdict))
        }
    }

    /** A guard that decides which fields exist: known at load, and a #bool in a shape too (SPEC §7.3). */
    private fun fieldGuard(guard: Expr?, frame: Scope, role: Role): Guard.Decided {
        if (guard == null) return Guard.Passes
        // Caught, or the comprehension, and the shape with it, would become a formula.
        val verdict = try {
            guard(guard, frame, role)
        } catch (_: WaitsForRun) {
            return Guard.Refused(typeError(guard.span, "a condition must be known at load, and this one reads an oracle"))
        }
        return when (verdict) {
            is Guard.Decided -> verdict
            is Guard.Open -> Guard.Refused(notABool(guard, verdict.verdict))
        }
    }

    private fun notABool(guard: Expr, verdict: Value): Bottom = typeError(guard.span, notABool(verdict))
}

/** What a condition must be, and what [condition] is instead (SPEC §7.3). */
internal fun notABool(condition: Value): String = "a condition must be a #bool, ${instead(condition)}"

/** What a read gives instead of what it must: a constraint, or what reads one, is no value to name (SPEC §3.5). */
private fun instead(value: Value): String {
    val isConstraint =
        value is Awaiting || value is DisjunctionValue || value is ConstraintValue && !(value is PatternValue && value.isDatum)
    return if (isConstraint) "and this one reads a constraint" else "not ${valueText(value)}"
}

/** [source]'s elements, each a key and its value, in order, as [iterator] iterates them (SPEC §7.2); else the ⊥ handed to [refuse]. */
internal inline fun Evaluator.elementsOf(
    source: Value,
    span: Span,
    iterator: String,
    readBy: String? = null,
    /** Whether the source's own expression built it, so no field holds it or its items (SPEC §3.5). */
    built: Boolean = false,
    refuse: (Bottom) -> Nothing,
): Sequence<Pair<Value, Thunk>> {
    if (source is Bottom) refuse(source)
    stillDeciding(source, span)?.let(refuse)
    world.containment.ringOf(source)?.let(refuse)
    val reader = readBy ?: Thunk.buildingPath().orEmpty()
    return when (source) {
        is KeyedValue -> {
            judgedAtRead(source, span, reader, built)
            fieldsAsRead(source).map { (key, field) -> StringValue(key) to field }
        }
        // A claim an iterated list it built holds is judged where it is iterated, as one read by name is (SPEC §3.5).
        is ListValue -> source.itemThunks.asSequence().mapIndexed { index, item ->
            if (built) judgedAtRead(item.force(), span, reader, built = true)
            NumberValue.integer(index.toLong()) to item
        }
        is RangeValue -> integers(source, span, iterator, refuse)
        else -> refuse(typeError(span, "$iterator iterates a struct, a sequence, a list or a range, ${instead(source)}"))
    }
}

/** A range's integers, ends included (SPEC §7.2): refused before the first when longer than the steps left (SPEC §11). */
internal inline fun Evaluator.integers(
    range: RangeValue,
    span: Span,
    iterator: String,
    refuse: (Bottom) -> Nothing,
): Sequence<Pair<Value, Thunk>> {
    val low = (range.low as? NumberValue)?.takeIf { it.isInteger }?.exact?.numerator
    val high = (range.high as? NumberValue)?.takeIf { it.isInteger }?.exact?.numerator
    if (low == null || high == null) {
        refuse(typeError(span, "a range iterates between two #ints, not ${valueText(range)}"))
    }
    val count = (high - low + BigInteger.ONE).max(BigInteger.ZERO)
    if (count > BigInteger.valueOf(budget.stepsLeft)) {
        budget.exhaust(ErrorCode.BUDGET_STEPS, "$iterator's range of ${grouped(count)} integers is longer than the steps left")
        refuse(budget.bottom())
    }
    return generateSequence(low) { it + BigInteger.ONE }
        .takeWhile { it <= high }
        .mapIndexed { index, integer -> NumberValue.integer(index.toLong()) to Thunk.of(NumberValue.integer(integer)) }
}

/** A container read whole while what decides its fields runs: that read is part of the deciding, so a cycle (SPEC §3.5). */
internal fun stillDeciding(read: Value, span: Span): Bottom? {
    val fields = (read as? KeyedValue)?.fields ?: return null
    if (settlingOf(fields)?.isBuilding != true) return null
    return Bottom.of(ErrorCode.REFERENCE_CYCLE, span, "this reads its whole container, whose fields it is deciding")
}
