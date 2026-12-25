package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.UnstableTreadleApi
import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.pattern.PatternException

/** A value as SPEC §4.4 reads it: the braces among its `&` terms holding only annotations, and the meet of the rest. */
internal class Described(val annotations: List<ContainerLiteral>, val rest: Expr?)

internal fun describedExpr(expression: Expr): Described {
    val terms = meetOperands(expression)
    val braces = terms.filterIsInstance<ContainerLiteral>().filter { it.holdsOnlyAnnotations }
    if (braces.isEmpty()) return Described(emptyList(), expression)
    return Described(braces, meetExpr(terms.filter { term -> braces.none { it === term } }))
}

/** The operands of [expression]'s chain of `&`, through the parentheses that group it; [expression] alone if it is none. */
internal fun meetOperands(expression: Expr): List<Expr> = flattened(expression) { (it as? MeetChain)?.operands }

/** The definitions [expression] names as terms of its `&` chain: `#len` of `#len & 5` (SPEC §4.4). */
internal fun definitionsNamed(expression: Expr?): List<Reference> =
    expression?.let(::meetOperands).orEmpty().filterIsInstance<Reference>().filter { it.isDefinition }

/** The entries [expression] writes as containers, through a chain of `&`; braces of only malformed entries keep theirs. */
internal fun containerEntries(expression: Expr): List<List<Entry>> = meetOperands(expression).mapNotNull { operand ->
    when (operand) {
        is ContainerLiteral -> operand.entries
        is Invalid -> operand.entries.ifEmpty { null }
        else -> null
    }
}

/** A field's name in its namespace, where a name writes it: `#d`, `@a` and `a` are three. */
private val Field.writtenName: String? get() = (key as? NameKey)?.let {
    (
        if (it.isDefinition) {
            "#"
        } else if (isAnnotation) {
            "@"
        } else {
            ""
        }
        ) +
        it.name
}

/** Whether [entries] may write one name twice: they write one so, or a computed key or a generator writes a name only binding knows (SPEC
 * §2.2). */
internal fun mayWriteANameTwice(entries: List<Entry>): Boolean {
    val named = hashSetOf<String>()
    for (entry in entries) {
        if (entry is GeneratorEntry || entry is Field && entry.key is ComputedKey) return true
        val name = (entry as? Field)?.writtenName ?: continue
        if (!named.add(name)) return true
    }
    return false
}

/** The entries of a literal that bind: every well-formed one, and of a name none writes well-formed, its first malformed one (SPEC §2.2,
 * §12.2). */
internal fun bindingEntries(entries: List<Entry>): List<Entry> {
    val named = entries.mapNotNullTo(hashSetOf()) { entry -> (entry as? Field)?.takeUnless { it.isMalformed }?.writtenName }
    return entries.filter { entry ->
        val name = (entry as? Field)?.takeIf { it.isMalformed }?.writtenName ?: return@filter true
        named.add(name)
    }
}

/** The values [expression]'s struct literals write for the field [key], through a chain of `&`. */
internal fun fieldValuesAt(expression: Expr, key: String): List<Expr> = meetOperands(expression).flatMap { operand ->
    (operand as? StructLiteral)?.entries.orEmpty().filterIsInstance<Field>().filter {
        it.isPlain && (it.key as? NameKey)?.name == key
    }.map { it.value }
}

/** The arms of [expression]'s chain of `|`, through the parentheses that group it. */
internal fun disjunctionArms(expression: Expr): List<Expr> = flattened(expression) { (it as? DisjunctionChain)?.arms }

private inline fun flattened(expression: Expr, chained: (Expr) -> List<Expr>?): List<Expr> {
    val terms = arrayListOf<Expr>()
    val unread = ArrayDeque<Expr>().apply { add(expression) }
    while (unread.isNotEmpty()) {
        val next = unread.removeLast().ungrouped
        val inner = chained(next)
        if (inner == null) terms += next else for (index in inner.indices.reversed()) unread.addLast(inner[index])
    }
    return terms
}

/** [terms] met into one expression; null for none. */
internal fun meetExpr(terms: List<Expr>): Expr? = if (terms.isEmpty()) null else meetExpr(terms[0], terms.drop(1))

/** [first] met with [rest] into one expression. */
internal fun meetExpr(first: Expr, rest: List<Expr>): Expr =
    if (rest.isEmpty()) first else MeetChain(listOf(first) + rest, first.span.through(rest.last().span))

/** A literal holding no other expression, so reading it is no level of depth (SPEC §11). */
internal val Expr.nestsNothing: Boolean
    get() = ungrouped.let {
        it is IntegerLiteral || it is FloatLiteral || it is QuantityLiteral || it is AxisType || it is Invalid ||
            (it is StringLiteral && it.literal != null)
    }

/** The expressions written directly inside this one, in source order; a quantity literal is one token. */
@UnstableTreadleApi
public fun Expr.children(): List<Expr> = when (this) {
    is IntegerLiteral, is FloatLiteral, is QuantityLiteral, is Reference, is OracleRead, is AxisType, is Invalid, is BuiltIn -> emptyList()
    is StringLiteral -> parts.mapNotNull { (it as? StringLiteral.Part.Interpolation)?.expression }
    is TaggedLiteral -> listOf(payload)
    is ContainerLiteral -> entries.flatMap { it.expressions() }
    is ListLiteral -> items + listOfNotNull(tail)
    is EachItem -> listOfNotNull(source, guard, body)
    is Unary -> listOf(operand)
    is DefaultMark -> listOf(operand)
    is Binary -> listOf(left, right)
    is Range -> listOfNotNull(low, high)
    is MeetChain -> operands
    is DisjunctionChain -> arms
    is Ternary -> listOf(condition, then, otherwise)
    is Member -> listOf(base)
    is Index -> listOf(base, index)
    is Call -> listOf(base) + arguments
    is FunctionLiteral -> listOf(body)
    is Group -> listOf(inner)
}

/** This expression with each one written directly inside it replaced by [map]'s; a container's entries stay its own to map. */
internal fun Expr.mapInner(map: (Expr) -> Expr): Expr = when (this) {
    is IntegerLiteral, is FloatLiteral, is QuantityLiteral, is Reference, is OracleRead, is AxisType, is Invalid, is BuiltIn,
    is ContainerLiteral,
    -> this
    is StringLiteral -> copy(
        parts = parts.map {
            if (it is StringLiteral.Part.Interpolation) it.copy(expression = map(it.expression)) else it
        },
    )
    is TaggedLiteral -> copy(payload = map(payload))
    is ListLiteral -> copy(items = items.map(map), tail = tail?.let(map))
    is EachItem -> copy(source = map(source), guard = guard?.let(map), body = map(body))
    is Unary -> copy(operand = map(operand))
    is DefaultMark -> copy(operand = map(operand))
    is Binary -> copy(left = map(left), right = map(right))
    is Range -> copy(low = low?.let(map), high = high?.let(map))
    is MeetChain -> copy(operands = operands.map(map))
    is DisjunctionChain -> copy(arms = arms.map(map))
    is Ternary -> copy(condition = map(condition), then = map(then), otherwise = map(otherwise))
    is Member -> copy(base = map(base))
    is Index -> copy(base = map(base), index = map(index))
    is Call -> copy(base = map(base), arguments = arguments.map(map))
    is FunctionLiteral -> copy(body = map(body))
    is Group -> copy(inner = map(inner))
}

/** The expressions an entry writes, in source order. */
@UnstableTreadleApi
public fun Entry.expressions(): List<Expr> = when (this) {
    is Field -> listOfNotNull((key as? ComputedKey)?.expression, value)
    is KeyRuleEntry -> listOfNotNull(predicate.pattern, shape)
    is RequirementEntry -> listOf(shape)
    is ForEntry -> listOfNotNull(source, guard, body)
    is IfEntry -> listOf(condition, body)
    is AxisEntry.Declaration -> listOf(value)
    is ContractEntry -> listOf(shape)
    is AxisEntry.Selection, is UseEntry -> emptyList()
}

/** The pattern a key rule's predicate matches names by; none for `_`. */
internal val KeyRuleEntry.Predicate.pattern: Expr?
    get() = when (this) {
        KeyRuleEntry.Predicate.AnyKey -> null
        is KeyRuleEntry.Predicate.Matching -> pattern
        is KeyRuleEntry.Predicate.Excluding -> pattern
    }

/** What an access reads into: `a.b[c]` reads into `a`. */
internal val Expr.accessed: Expr
    get() {
        var read = this
        while (true) {
            read = when (read) {
                is Member -> read.base
                is Index -> read.base
                is Group -> read.inner
                else -> return read
            }
        }
    }

/** What this holds inside the parentheses written around it: itself where there are none. */
internal val Expr.ungrouped: Expr
    get() {
        var held = this
        while (held is Group) held = held.inner
        return held
    }

/** Where a pattern refused this literal's [payload] at [offset]: that character, where the payload is its source read, else the literal. */
private fun TaggedLiteral.refusalAt(payload: String, offset: Int?): Span {
    val fragment = span.placed ?: return span
    val written = this.payload.span
    val at = offset?.let { writtenAt(fragment.source, written.start + 1, written.end - 1, payload, it) } ?: return span
    return Span(fragment, at, at + 1)
}

/** Where [payload]'s [offset] is written in [source] from [start] to [end], past each escape's `\` and `\r`; null for other text. */
private fun writtenAt(source: String, start: Int, end: Int, payload: String, offset: Int): Int? {
    var at = start
    var found = if (offset == payload.length) end else null
    for ((index, character) in payload.withIndex()) {
        if (at < end && source[at] != character && source[at] in "\\\r") at++
        if (at >= end || source[at] != character) return null
        if (index == offset) found = at
        at++
    }
    return found.takeIf { at == end }
}

/** [refusal] of this literal's [payload], said where the pattern refuses it; a pattern's size belongs to the whole of it (SPEC §11). */
internal fun TaggedLiteral.refusedBy(payload: String, refusal: PatternException): TreadleError =
    TreadleError(refusal.code, refusal.message.orEmpty(), refusalAt(payload, refusal.offset))

/** What each pattern literal of [document] that interpolates nothing refuses within [budgets], as a load says it (SPEC §8.2). */
internal fun patternRefusals(document: Document, budgets: Budgets): List<TreadleError> {
    val refusals = arrayListOf<TreadleError>()
    val unread = ArrayDeque<Expr>()
    for (entry in document.entries.asReversed()) unread.addAll(entry.expressions().asReversed())
    while (unread.isNotEmpty()) {
        val expression = unread.removeLast()
        val pattern = (expression as? TaggedLiteral)?.takeIf { it.tag == PATTERN_TAG }
        val payload = (pattern?.payload as? StringLiteral)?.literal
        if (pattern != null && payload != null) {
            try {
                Pattern.compile(payload, budgets)
            } catch (refusal: PatternException) {
                refusals += pattern.refusedBy(payload, refusal)
            }
        }
        unread.addAll(expression.children().asReversed())
    }
    return refusals
}
