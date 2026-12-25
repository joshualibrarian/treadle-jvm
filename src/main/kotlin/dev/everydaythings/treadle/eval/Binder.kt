package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.syntax.AxisType
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.ComputedKey
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.Described
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.FloatLiteral
import dev.everydaythings.treadle.syntax.Group
import dev.everydaythings.treadle.syntax.IntegerLiteral
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.QuantityLiteral
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.syntax.children
import dev.everydaythings.treadle.syntax.definitionsNamed
import dev.everydaythings.treadle.syntax.describedExpr
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value

/** Where a literal is, which decides how its entries bind. */
internal enum class LiteralSite {
    /** A field's value, or any expression's. */
    FIELD,

    /** The bundle's root, whose scope is already its own fields (SPEC §3.5). */
    ROOT,

    /** A comprehension's or conditional entry's body, whose computed keys name fields (SPEC §7.2). */
    TEMPLATE,

    /** A claim's literal written as a disjunction's arm, at its field's place (SPEC §3.5). */
    ARM,
}

/** Entries bound as one container: a literal [written] in a document, whose fields read each other, or entries reading only their scope. */
internal class Literal(val entries: List<Entry>, val span: Span, val written: ContainerLiteral? = null) {
    constructor(written: ContainerLiteral) : this(written.entries, written.span, written)
}

/** What an entry does where an earlier one writes its name: well-formed entries meet, and a malformed one binds only where none is well
 * formed (SPEC §2.2, §12.2). */
internal enum class Repeat {
    /** No earlier entry writes the name. */
    FIRST,

    /** Malformed, after an entry of its name: it binds nothing. */
    DROPPED,

    /** Well formed, after only a malformed entry of its name, which it replaces. */
    REPLACES,

    /** Well formed, after a well-formed entry of its name: a contribution, which meets it (SPEC §2.2). */
    JOINS,
    ;

    companion object {
        /** An entry, [malformed] or not, after an earlier one of its name that is [earlierMalformed], or after none where that is null. */
        fun of(earlierMalformed: Boolean?, malformed: Boolean): Repeat = when {
            earlierMalformed == null -> FIRST
            malformed -> DROPPED
            earlierMalformed -> REPLACES
            else -> JOINS
        }
    }
}

/** [value] put at [key] as an entry is, after one that is [earlierMalformed] or none: first, over a malformed one, or [joined] with
 * what is there; how it went. */
internal fun <K, V> MutableMap<K, V>.putEntry(
    key: K,
    value: V,
    earlierMalformed: Boolean?,
    malformed: Boolean,
    joined: (V, V) -> V,
): Repeat = Repeat.of(earlierMalformed, malformed).also { repeat ->
    when (repeat) {
        Repeat.FIRST -> put(key, value)
        // Placed where the well-formed entry is, after the malformed one's place.
        Repeat.REPLACES -> {
            remove(key)
            put(key, value)
        }
        Repeat.JOINS -> put(key, get(key)?.let { joined(it, value) } ?: value)
        Repeat.DROPPED -> Unit
    }
}

/** Binds a container's entries; this is where role is decided (vocabulary, claim, annotation-as-claim). */
internal class Binder(val evaluator: Evaluator) {
    private val meet: Meet get() = evaluator.meet

    /** [literal] bound into a struct; as vocabulary it closes and requires every field not marked `?`. */
    fun bindStruct(
        literal: Literal,
        scope: Scope,
        role: Role,
        place: Place? = null,
        site: LiteralSite = LiteralSite.FIELD,
        named: String? = null,
        selected: List<String> = emptyList(),
        seeing: (Scope) -> Unit = {},
    ): Value {
        // A literal with no place, such as a function's result, is named where the field it is built for sits.
        return LiteralBinding(
            this,
            literal,
            scope,
            role,
            place,
            site,
            named ?: Thunk.buildingPath().takeIf { place == null },
            selected,
        ).also { seeing(it.fieldScope) }.bound()
    }

    /** Every declaration of each definition an entry list writes, for the scope its siblings see, each named by its path in the container
     * [within]; one name's compose (SPEC §2.2). */
    fun collectDefinitions(
        entries: List<Entry>,
        place: (String) -> Place? = { null },
        within: String = "",
        scope: () -> Scope,
    ): Map<String, List<Definition>> = buildMap<String, MutableList<Definition>> {
        // Names only a malformed entry has declared so far; a well-formed one replaces it.
        val malformed = hashSetOf<String>()
        for (entry in entries) {
            if (entry !is Field) continue
            val key = entry.key
            if (key !is NameKey || !key.isDefinition) continue
            val earlierMalformed = if (containsKey(key.name)) key.name in malformed else null
            when (Repeat.of(earlierMalformed, entry.isMalformed)) {
                Repeat.FIRST -> if (entry.isMalformed) malformed += key.name
                Repeat.DROPPED -> continue
                Repeat.JOINS -> Unit
                Repeat.REPLACES -> {
                    malformed -= key.name
                    remove(key.name)
                }
            }
            val declared = getOrPut(key.name) { arrayListOf() }
            // A `#` declaration is vocabulary: the one place a shape's role is decided.
            val described = describedExpr(entry.value)
            val definitionPlace = place(key.name)
            val path = definitionPlace?.path ?: definitionPath(within, key.name)
            val against = { definitionsNamed(described.rest).mapNotNull { scope().definition(it.name) } }
            if (described.annotations.isEmpty()) {
                val shape = Thunk.lazy(name = path, span = entry.span) {
                    evaluator.evaluateField(entry.value, scope(), Role.VOCABULARY, definitionPlace)
                }
                declared += Definition(key.name, path, shape, null, entry.span, entry.value.span, entry.docs, writtenAgainst = against)
                continue
            }
            val own = Thunk.lazy { annotationTop(described.annotations, scope(), Role.VOCABULARY) }
            val shape = Thunk.lazy(name = path, span = entry.span) { annotated(described, own, entry.span, scope(), definitionPlace) }
            declared += Definition(key.name, path, shape, own, entry.span, entry.value.span, entry.docs, writtenAgainst = against)
        }
    }

    /** A definition with braces of only annotations: its shape, or `_` where it has none, met with them. */
    private fun annotated(described: Described, own: Thunk, span: Span, scope: Scope, place: Place?): Value {
        val shape = described.rest?.let { evaluator.evaluateField(it, scope, Role.VOCABULARY, place) } ?: Top(span = span)
        return meet.meet(shape, own.force())
    }

    /** Annotation-only braces or brackets as one `_` (SPEC §4.4), in their subject's [role] so a shape keeps its own. */
    fun annotationTop(braces: List<ContainerLiteral>, scope: Scope, role: Role): Value = braces.map { written ->
        when (val bound = bindStruct(Literal(written.entries, written.span), scope, role)) {
            is StructValue -> {
                // A claim's, forced with what it describes, so `b: { @n: b }` is a cycle; a definition's may hold it (SPEC §3.2, §4.4).
                if (role == Role.CLAIM) bound.annotations.values.forEach { it.thunk.force() }
                Top(annotations = bound.annotations, span = written.span, role = role, declares = bound.declares)
            }
            else -> bound
        }
    }.reduce { met, next -> meet.meet(met, next) }

    /** A key rule's [shape], read lazily at its container's [path] and told as written ([Thunk.WrittenAs]) so two rules compare unread. */
    fun ruleShape(shape: Expr, scope: Scope, path: String): Thunk = Thunk.lazy(
        name = path,
        writtenAs = Thunk.WrittenAs(
            namesNothing = isLiteralShape(shape),
            definition = {
                val named = (shape.ungrouped as? Reference)?.takeIf { it.isDefinition && !Scope.isPrimitiveType(it.name) }
                named?.let { scope.definition(it.name)?.thunk }
            },
        ),
    ) { evaluator.evaluateField(shape, scope, Role.VOCABULARY) }

    /** Whether [expression] is a literal type or constraint, naming nothing a document binds: reading it reaches nothing being built. */
    private fun isLiteralShape(expression: Expr): Boolean {
        val unread = ArrayDeque<Expr>().apply { add(expression) }
        while (unread.isNotEmpty()) {
            val next = unread.removeLast()
            val literal = when (next) {
                is IntegerLiteral, is FloatLiteral, is QuantityLiteral, is AxisType -> true
                is StringLiteral -> next.literal != null
                is Reference -> if (next.isDefinition) Scope.isPrimitiveType(next.name) else Scope.isPredeclared(next.name)
                is TaggedLiteral, is DefaultMark, is Unary, is MeetChain, is DisjunctionChain, is Group -> true
                is Range -> true
                is ListLiteral -> true
                is ContainerLiteral -> if (readsAnyName(next)) false else continue
                else -> false
            }
            if (!literal) return false
            unread.addAll(next.children())
        }
        return true
    }

    /** Whether [expression] reads a field or a non-primitive definition at any depth; if not, it reads the same anywhere. */
    fun readsAnyName(expression: Expr): Boolean = when (expression) {
        is Reference -> if (expression.isDefinition) !Scope.isPrimitiveType(expression.name) else !Scope.isPredeclared(expression.name)
        is ContainerLiteral -> expression.entries.any(::readsAnyName)
        else -> expression.children().any(::readsAnyName)
    }

    /** The fields' names [expression] reads at any depth, and whether it reads any name outside the struct and sequence literals it holds. */
    fun fieldsRead(expression: Expr): FieldsRead {
        val fields = linkedSetOf<String>()
        var readsOutsideLiterals = false
        val unread = ArrayDeque<Pair<Expr, Boolean>>().apply { add(expression to false) }
        while (unread.isNotEmpty()) {
            val (next, inLiteral) = unread.removeLast()
            if (next is Reference && readsAnyName(next)) {
                readsOutsideLiterals = readsOutsideLiterals || !inLiteral
                if (!next.isDefinition) fields += next.name
            }
            next.children().forEach { unread.add(it to (inLiteral || next is ContainerLiteral)) }
        }
        return FieldsRead(fields, readsOutsideLiterals)
    }

    fun readsAnyName(entry: Entry): Boolean = when (entry) {
        is Field -> entry.key is ComputedKey || readsAnyName(entry.value)
        is KeyRuleEntry -> entry.shape?.let(::readsAnyName) == true || entry.predicate !is KeyRuleEntry.Predicate.AnyKey
        is RequirementEntry -> readsAnyName(entry.shape)
        else -> true
    }
}

/** The fields an expression reads, and whether it reads a name outside the literals it holds. */
internal class FieldsRead(val names: Set<String>, val outsideLiterals: Boolean)
