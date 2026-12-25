package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.clipped
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.number.floatOf
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.COLOR_TAG
import dev.everydaythings.treadle.syntax.CORE_TAGS
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.EachItem
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.FloatLiteral
import dev.everydaythings.treadle.syntax.INSTANT_TAG
import dev.everydaythings.treadle.syntax.IntegerLiteral
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.PATTERN_TAG
import dev.everydaythings.treadle.syntax.QuantityLiteral
import dev.everydaythings.treadle.syntax.SequenceLiteral
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.holdsOnlyAnnotations
import dev.everydaythings.treadle.syntax.refusedBy
import dev.everydaythings.treadle.taggedText
import dev.everydaythings.treadle.tailPath
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.readerText
import dev.everydaythings.treadle.value.valueText

/** Literals: numbers, quantities, strings, tagged literals, structs, sequences and lists. */
internal class Literals(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget

    fun integer(literal: IntegerLiteral, role: Role): Value = budget.readingAt(literal.span) {
        if (!budget.numberLiteral(literal.digits.length)) {
            budget.bottom()
        } else {
            evaluator.sized(Outcome.Ok(NumberValue.integer(literal.toBigInteger())), literal.span, role)
        }
    }

    fun float(literal: FloatLiteral, role: Role): Value = budget.readingAt(literal.span) {
        evaluator.sized(floatOf(literal.value), literal.span, role)
    }

    /** Read as any number literal is, sized against the budget, exact or not by its notation (SPEC §5.2), then in its unit. */
    fun quantity(literal: QuantityLiteral, role: Role): Value {
        val number = when (val written = literal.number) {
            is IntegerLiteral -> integer(written, role)
            is FloatLiteral -> float(written, role)
        }
        if (number !is NumberValue) return number
        return evaluator.quantities.literal(Outcome.Ok(number.copy(span = literal.span)), literal.terms, literal.unit, literal.span, role)
    }

    /** Its tag judged first, whatever its payload reads; then its payload interpolated to a string, read by its tag (SPEC §8.1, §10.4). */
    fun tagged(literal: TaggedLiteral, scope: Scope, role: Role): Value {
        val hostTags = evaluator.world.tags
        if (literal.tag !in CORE_TAGS && literal.tag !in hostTags) {
            return Bottom.of(
                ErrorCode.UNKNOWN_TAG,
                literal.span,
                "${quoted(literal.tag)} names no tag — the tags are ${listed((CORE_TAGS + hostTags.keys).map { "`$it`" }, last = " and ")}",
            )
        }
        val payload = evaluator.evaluate(literal.payload, scope, role)
        if (payload is Bottom) return payload
        // In a shape, a payload reading what the shape leaves open is no string yet, and the literal no value, nor an error (SPEC §3.5).
        if (role == Role.VOCABULARY && isLeftOpen(payload)) return awaiting(literal.span, role, literal.payload to payload)
        if (payload !is StringValue) {
            return Bottom.of(
                ErrorCode.TYPE_MISMATCH,
                literal.span,
                "a ${literal.tag}`…` payload must be a string, not ${valueText(payload)}",
            )
        }
        val text = payload.value
        if (literal.tag == INSTANT_TAG) {
            return when (val reading = readInstant(text)) {
                is InstantReading.Read -> InstantValue.of(reading.epochMillis, literal.span, "instant`${clipped(text)}`", role)
                is InstantReading.Refused -> Bottom.of(ErrorCode.INSTANT_SYNTAX, literal.span, reading.why)
            }
        }
        if (literal.tag != PATTERN_TAG) return heldByText(literal, text, role)
        return when (val compiled = evaluator.compiledPattern(text, literal.span)) {
            is Compiled.Ok -> PatternValue(compiled.pattern, span = literal.span, role = role)
            is Compiled.Refused -> Bottom(literal.refusedBy(text, compiled.refusal))
        }
    }

    /** A colour, or a value of a host's tag, read from its payload [text]: ⊥ where it is none of the tag's, or the parser cannot answer (SPEC §8.1, §8.4). */
    private fun heldByText(literal: TaggedLiteral, text: String, role: Role): Value {
        val tag = literal.tag
        val written = taggedText(tag, text)
        val canonical = try {
            canonicalText(tag, text, evaluator.world.tags)
        } catch (failure: Exception) {
            val reason = runCatching { failure.message }.getOrNull()
            return Bottom.of(ErrorCode.HOST_FAILURE, literal.span, "the host could not read $written" + reason?.let { " — $it" }.orEmpty())
        }
        return when {
            canonical != null -> TaggedValue(tag, canonical, literal.span, role)
            tag == COLOR_TAG -> Bottom.of(ErrorCode.COLOR_SYNTAX, literal.span, "$written is not a colour — $COLOR_HINT")
            else -> Bottom.of(ErrorCode.TAG_SYNTAX, literal.span, "$written is no payload of the host's tag ${quoted(tag)}")
        }
    }

    fun string(literal: StringLiteral, scope: Scope, role: Role): Value {
        literal.literal?.let { return StringValue(it, literal.span, role) }
        val pieces = ArrayList<String>(literal.parts.size)
        var length = 0L
        for (part in literal.parts) {
            val text = when (part) {
                is StringLiteral.Part.Text -> part.text
                // Text takes a default (SPEC §3.4), and in a shape awaits what the shape leaves open (SPEC §3.5).
                is StringLiteral.Part.Interpolation -> when (
                    val value = evaluator.operand(part.expression, scope, role, literal.span) { return it }
                ) {
                    is StringValue -> value.value
                    is NumberValue -> readerText(value)
                    is BooleanValue -> value.value.toString()
                    is QuantityValue -> readerText(value.number) + value.unit
                    is AxisKeyValue -> value.key
                    else -> return typeError(
                        part.expression.span,
                        "interpolation writes numbers, quantities, strings, booleans and keys, not ${valueText(value)}",
                    )
                }
            }
            length += text.length
            // Checked before building: the budget exists to prevent the allocation.
            if (!budget.string(length)) return budget.bottom()
            pieces.add(text)
        }
        return StringValue(pieces.joinToString(""), literal.span, role)
    }

    fun container(
        literal: ContainerLiteral,
        scope: Scope,
        role: Role,
        place: Place? = null,
        site: LiteralSite = LiteralSite.FIELD,
        named: String? = null,
        selected: List<String> = emptyList(),
    ): Value = when (literal) {
        is StructLiteral -> struct(literal, scope, role, place, site, named, selected)
        is SequenceLiteral -> sequence(literal, scope, role, place, site, named, selected)
    }

    private fun struct(
        literal: StructLiteral,
        scope: Scope,
        role: Role,
        place: Place?,
        site: LiteralSite,
        named: String?,
        selected: List<String>,
    ): Value {
        // A field binds its annotation-only braces first (SPEC §4.4), so here they have nothing to describe.
        if (literal.holdsOnlyAnnotations) {
            return typeError(
                literal.span,
                "braces holding only annotations describe no field here — " +
                    "write them in a field's value, as `name: … & { @name: … }`",
            )
        }
        // Definitions read what the literal's fields read, the container as the bundle has it: their thunks read it when forced.
        var inner: Scope = scope
        var fields: Scope? = null
        // Each named by its path in the bundle, `x.#d` (SPEC §2.3).
        val within = place?.path ?: named ?: Thunk.buildingPath().orEmpty()
        // A definition's literal reads the definition as the container holds it, an edit's replacement's where one replaced it (SPEC §9).
        val definitions = evaluator.binder.collectDefinitions(literal.entries, { name -> place?.definition(name) }, within) {
            fields ?: inner
        }.mapValues { (_, declared) -> evaluator.meet.composed(declared) }
        // A read selects a field and lands it elsewhere, so the definitions beside it are the load's to sweep (SPEC §3.5, §12.2).
        if (selected.isNotEmpty() && evaluator.moment.answers == null) {
            definitions.forEach { (name, definition) ->
                evaluator.world.definitionsSelectedFrom +=
                    definitionPath(within, name) to definition
            }
        }
        // In scope are the whole container's definitions: every fragment's and every shape's (SPEC §3.5).
        if (definitions.isNotEmpty() || place != null) inner = Scope(scope, emptyMap(), mergedDefinitions(place, definitions))
        val bound = evaluator.binder.bindStruct(Literal(literal), inner, role, place, site, named, selected) { fields = it }
        if (bound !is StructValue) return bound
        // A shape's `{}` is the empty value, written (SPEC §4.3).
        val empty = role == Role.VOCABULARY && literal.entries.isEmpty()
        return if (definitions.isNotEmpty() || empty) bound.copy(definitions = definitions, isWrittenEmpty = empty) else bound
    }

    private fun sequence(
        literal: SequenceLiteral,
        scope: Scope,
        role: Role,
        place: Place?,
        site: LiteralSite,
        named: String?,
        selected: List<String>,
    ): Value {
        val bound = evaluator.binder.bindStruct(Literal(literal), scope, role, place, site, named, selected)
        if (bound !is StructValue) return bound
        return SequenceValue(
            bound.fields,
            bound.keyRules,
            bound.isClosed,
            annotations = bound.annotations,
            fieldAnnotations = bound.fieldAnnotations,
            declares = bound.declares,
            span = literal.span,
            role = role,
            path = bound.path,
        )
    }

    /** An item reaching back to the field holding the list is a cycle, not a list containing itself (`l: [l]`); one a read [selected] lands there. */
    fun list(literal: ListLiteral, scope: Scope, role: Role, place: Place?, selected: List<String> = emptyList()): Value {
        // A list's tail belongs to a shape, as `?` does: in a claim it is reported and admits nothing (SPEC §2.4).
        if (literal.tail != null && role == Role.CLAIM) {
            evaluator.errors.report(
                TreadleError(ErrorCode.VOCABULARY_IN_CLAIM, "a claim holds no list tail — write it in a definition", literal.tail.span),
            )
        }
        val items = ArrayList<Thunk>(literal.items.size)
        val path = place?.path ?: Thunk.buildingPath().orEmpty()
        // Where a definition writes the list, where a claim reads that definition's text here (SPEC §12.2).
        val defined = place?.origin?.path ?: Thunk.definedPath()

        // Lazy, so a shape may refer to itself (SPEC §3.2); named, so a cycle an item closes is said at its line.
        fun give(item: Expr, within: Scope) {
            val index = items.size
            val itemPlace = place?.item(index)
            // The item a read selects lands where the read does, and so does what the read selects through it (SPEC §3.5).
            val selects = place == null && selected.firstOrNull() == itemPath("", index)
            items +=
                Thunk.lazy(
                    name = itemPlace?.path ?: if (selects) path else itemPath(path, index),
                    span = item.span,
                    definedAt = defined?.let { itemPath(it, index) },
                ) {
                    val held = evaluator.evaluateField(item, within, role, itemPlace, if (selects) selected.drop(1) else emptyList())
                    // A claim's item holds a claim: a shape it names, the claim of it (SPEC §3.2).
                    if (role == Role.CLAIM) evaluator.meet.fold.claimed(held) else held
                }
        }
        // An `each` gives its items where it is written, among the others (SPEC §7.2).
        for (item in literal.items) {
            if (item is EachItem) {
                evaluator.comprehensions.each(item, scope, role) { frame -> Thunk.inBody(item.body.span) { give(item.body, frame) } }
                    ?.let { return it }
            } else {
                give(item, scope)
            }
        }
        return ListValue(
            itemThunks = items,
            tailThunk = literal.tail?.takeIf { role != Role.CLAIM }?.let { tail ->
                Thunk.lazy(name = tailPath(path), definedAt = defined?.let(::tailPath)) {
                    evaluator.evaluateField(tail, scope, Role.VOCABULARY)
                }
            },
            role = role,
            span = literal.span,
        )
    }
}
