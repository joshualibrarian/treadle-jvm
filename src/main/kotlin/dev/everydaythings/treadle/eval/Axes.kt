package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.axisPath
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.AxisEntry
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.GeneratorEntry
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.PATTERN_TAG
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.UseEntry
import dev.everydaythings.treadle.syntax.foldName
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.valueText

internal fun noAxis(name: String): String = "no fragment declares ${quoted("~$name")}"

/** A facet is read whole; a measure waits, since its units may be sized by one another's. */
internal sealed interface Declared {
    class Facet(val axis: Axis.Facet) : Declared

    /** [strayParts]: each unit whose struct size holds what is no plain field, and the first such part (SPEC §6.2). */
    class Measure(val entry: AxisEntry.Declaration, val units: StructValue, val strayParts: Map<String, String> = emptyMap()) : Declared
}

/** The axes a bundle declares (SPEC §6.1): facets whole, measures as units for a [UnitTable] to resolve. */
internal class Axes(
    private val errors: Errors,
    private val evaluator: Evaluator,
    /** Where a ⊥ met reading a declaration is said, as nothing else would. */
    private val report: Report,
    /** Where each measure's units go as it is declared, for a quantity a later declaration writes (SPEC §6.1). */
    private val units: UnitTable,
) {
    /** In declaration order, which is nesting order; an axis is declared once, by the host or by one entry. */
    fun declare(documents: List<Document>, host: List<Axis>, scope: Scope): List<Declared> {
        val made = arrayListOf<Declared>()
        val names = host.mapTo(hashSetOf()) { it.name }
        val refusedSelections = arrayListOf<RefusedSelection>()
        for (document in documents) {
            for (entry in document.entries) {
                if (entry !is AxisEntry.Declaration) continue
                // What an axis entry writes is named from the axis, `~tally.v`, and what is said of it said there (SPEC §12.2).
                val axis = Thunk.buildingAt(axisPath(entry.name)) { declaredOnce(entry, names, scope, refusedSelections) } ?: continue
                if (axis is Declared.Measure) units.add(axis)
                made.add(axis)
            }
        }
        // A selection suggests its key unless the facet of its name lacks it, whichever fragment declares that (SPEC §6.1, §6.3).
        val facets = host.filterIsInstance<Axis.Facet>() + made.filterIsInstance<Declared.Facet>().map { it.axis }
        for ((declaration, key) in refusedSelections) {
            val named = facets.filter { it.name == declaration.name }
            val offered = key?.takeIf { named.isEmpty() || named.any { facet -> facet.admits(key, evaluator.budget) } }
            val written = offered?.let { " — write ${quoted("~${declaration.name}: ${stringText(it)}")}" }.orEmpty()
            badBody(declaration, "a selection names its key as a string literal$written")
        }
        return made
    }

    /** What [entry] declares, unless its name is [names]' already: a second declaration is a duplicate, whose value is never read (SPEC §2.2). */
    private fun declaredOnce(
        entry: AxisEntry.Declaration,
        names: MutableSet<String>,
        scope: Scope,
        refusedSelections: MutableList<RefusedSelection>,
    ): Declared? {
        fun duplicated(): Boolean {
            if (names.add(entry.name)) return false
            errors.report(
                ErrorCode.DUPLICATE_NAME,
                entry.nameSpan,
                "${quoted("~${entry.name}")} is declared twice — a bundle declares an axis once",
            )
            return true
        }
        if (entry.declaresByForm && duplicated()) return null
        // The standard library's own axes are read under the default budgets, whatever the host gives (SPEC §11).
        val axis = evaluator.budget.readingAt(entry.span) { declared(entry, scope, refusedSelections) } ?: return null
        return if (!entry.declaresByForm && duplicated()) null else axis
    }

    /** A selection written as no string literal, and the [key] it means where its text says one. */
    private data class RefusedSelection(val declaration: AxisEntry.Declaration, val key: String?)

    /** Written as units or keys, so a declaration whatever its value holds: one whose name is taken is never read (SPEC §2.2, §6.1). */
    private val AxisEntry.Declaration.declaresByForm: Boolean
        get() = value.ungrouped.let { it is StructLiteral || it is ListLiteral || (it as? TaggedLiteral)?.tag == PATTERN_TAG }

    /** A string value is a selection; units make a measure, a list or pattern of keys a facet (SPEC §6.1). */
    private fun declared(declaration: AxisEntry.Declaration, scope: Scope, refusedSelections: MutableList<RefusedSelection>): Declared? {
        fun selectionNotLiteral(key: String?): Declared? {
            refusedSelections += RefusedSelection(declaration, key)
            return null
        }

        // A bare reference is a selection without its quotes: a key must be literal, read before anything evaluates.
        val body = declaration.value.ungrouped
        if (body is Reference && !body.isDefinition && !Scope.isPredeclared(body.name)) return selectionNotLiteral(body.name)
        // An interpolated string is a selection but not a literal: axes are read before claims (SPEC §6.1, §3.6).
        if (body is StringLiteral) return selectionNotLiteral(body.literal)
        // Facet keys are uninterpolated string literals (SPEC §6.3): the claims a name would read are not bound yet.
        if (body is ListLiteral && (body.tail != null || body.items.any { (it.ungrouped as? StringLiteral)?.literal == null })) {
            badBody(declaration, keysAreLiterals(declaration))
            // Still declared, with the keys that are valid (SPEC §6.3).
            val keys = body.items.mapNotNull { (it.ungrouped as? StringLiteral)?.literal?.let(::foldName) }.distinct()
            return Declared.Facet(Axis.Facet(declaration.name, keys, range = null, declaration.span))
        }
        // Only plain `name: size` units: `u = 1` is bad-axis, and a measure whose every entry is in error is its own dimension (SPEC §6.2).
        val units = when (body) {
            is StructLiteral -> unitsOf(declaration, body) ?: return Declared.Measure(declaration, StructValue(emptyMap()))
            else -> body
        }
        // Any other string is a selection written wrong, any other kind no axis entry (SPEC §6.1); its units are named `~m.v` (SPEC §6.2).
        val value = when (units) {
            is StructLiteral -> evaluator.evaluateLiteral(
                units,
                scope,
                Role.VOCABULARY,
                LiteralSite.FIELD,
                named = axisPath(declaration.name),
            )
            else -> evaluator.evaluate(units, scope, Role.VOCABULARY)
        }
        return when (value) {
            is Bottom -> {
                report.bottom(value)
                null
            }
            is StructValue -> measure(declaration, value, strayParts(units), malformedSizes(units))
            is ListValue, is PatternValue -> Declared.Facet(facet(declaration, value))
            is StringValue -> selectionNotLiteral(value.value)
            // A disjunction is no axis's value: its default is not taken, and one written as a string reads as a selection (SPEC §6.1).
            is DisjunctionValue -> when (val default = value.defaults.singleOrNull()?.thunk?.force()) {
                is StringValue -> selectionNotLiteral(default.value)
                else -> declaresNothing(declaration, value)
            }
            else -> declaresNothing(declaration, value)
        }
    }

    private fun declaresNothing(declaration: AxisEntry.Declaration, value: Value): Declared? = badBody(
        declaration,
        "${valueText(value, byKeys = true)} declares nothing and selects nothing — " +
            "write units, `{ name: size }`, keys, `[\"a\", \"b\"]`, or a key, `\"a\"`",
    )

    /** The measure [units] declare, however written: each part that is no unit is `bad-axis`, and the rest are declared (SPEC §6.2). */
    private fun measure(
        declaration: AxisEntry.Declaration,
        units: StructValue,
        strayParts: Map<String, String>,
        malformed: Set<String>,
    ): Declared? {
        // A malformed entry, or a size of only malformed entries, declares its key's unit as ⊥, its error its own (SPEC §6.2, §12.2).
        val written = units.fields
        val optional = written.filterKeys { it !in malformed }.filterValues { !it.isRequired && !it.writtenByMalformedEntry }
        val strays = units.definitions.values.map { it.span to noUnit("${quoted("#${it.name}")}, a definition,") } +
            units.keyRules.map { it.span to noUnit("a key rule") } +
            units.conditionals.map { it.span to noUnit("a conditional requirement") } +
            optional.values.map { it.span to noUnit("an optional field") }
        strays.forEach { (span, message) -> badBody(declaration, message, span.takeIf { it.isWritten } ?: declaration.span) }
        if (strays.isEmpty() && units.fields.isEmpty()) return badBody(declaration, "a measure declares at least one unit, as `name: size`")
        return Declared.Measure(declaration, StructValue(written - optional.keys), strayParts)
    }

    /** [body]'s plain `name: size` entries, each other entry reported; null where it writes none. */
    private fun unitsOf(declaration: AxisEntry.Declaration, body: StructLiteral): StructLiteral? {
        val (units, stray) = body.entries.partition { it.isPlainUnit() }
        stray.forEach { errors.report(TreadleError(ErrorCode.BAD_AXIS, noUnit(it.describe()), it.span).of(axisPath(declaration.name))) }
        return when {
            stray.isEmpty() -> body
            units.isEmpty() -> null
            else -> body.withEntries(units)
        }
    }

    /** Each unit of [body] whose size is a struct holding what is no plain field, and what that is, read before evaluation (SPEC §6.2). */
    private fun strayParts(body: Expr): Map<String, String> =
        (body.ungrouped as? StructLiteral)?.entries.orEmpty().filterIsInstance<Field>().mapNotNull { unit ->
            val stray = (unit.value.ungrouped as? StructLiteral)?.entries?.firstOrNull { !it.isPlainUnit() } ?: return@mapNotNull null
            (unit.plainName ?: return@mapNotNull null) to stray.describe()
        }.toMap()

    /** The units of [body] whose size is malformed, which demand nothing and are still units. */
    private fun malformedSizes(body: Expr): Set<String> =
        (body.ungrouped as? StructLiteral)?.entries.orEmpty().filterIsInstance<Field>().filter { it.valueIsMalformed }
            .mapNotNullTo(hashSetOf()) { it.plainName }

    /** [entry], which is no unit, refused in a measure. */
    private fun noUnit(entry: String): String = "$entry is no unit — a measure holds only units, `name: size`"

    private fun keysAreLiterals(declaration: AxisEntry.Declaration): String =
        "a facet's keys are uninterpolated string literals — write ${quoted("~${declaration.name}: [\"a\", \"b\"]")}"

    private fun Entry.isPlainUnit(): Boolean = this is Field && isPlain && !isOptional && !isEdit

    private fun Entry.describe(): String = when (this) {
        is Field -> {
            val definition = (key as? NameKey)?.takeIf { it.isDefinition }
            when {
                definition != null -> "${quoted("#${definition.name}")}, a definition,"
                isAnnotation -> "an annotation"
                isOptional -> "an optional field"
                isEdit -> "an edit"
                else -> "a computed key"
            }
        }
        is KeyRuleEntry -> "a key rule"
        is RequirementEntry -> "a conditional requirement"
        is GeneratorEntry -> "a comprehension"
        is AxisEntry, is ContractEntry, is UseEntry -> "no field"
    }

    private fun badBody(declaration: AxisEntry.Declaration, message: String, at: Span = declaration.span): Declared? {
        errors.report(TreadleError(ErrorCode.BAD_AXIS, message, at).of(axisPath(declaration.name)))
        return null
    }

    private fun facet(declaration: AxisEntry.Declaration, keys: Value): Axis.Facet {
        // A pattern, as `locale`'s, describes keys too many to list; selections and fragments are checked against it.
        val enumerated = (keys as? ListValue)?.itemThunks?.map { it.force() }
        // A facet's keys are read as every key is (SPEC §2.1).
        val named = enumerated?.mapNotNull { (it as? StringValue)?.value?.let(::foldName) }
        // A facet's list names at least one key, each a string, and each once (SPEC §6.3).
        val twice = named?.groupBy { it }?.filterValues { it.size > 1 }?.keys
        when {
            enumerated == null -> Unit
            enumerated.any { it !is StringValue } -> badBody(declaration, keysAreLiterals(declaration))
            enumerated.isEmpty() -> badBody(declaration, "a facet declares at least one key")
            !twice.isNullOrEmpty() -> badBody(declaration, "${stringText(twice.first())} is listed twice")
        }
        // Declared with the keys that are valid, each once (SPEC §6.3).
        return Axis.Facet(declaration.name, named?.distinct(), keys, declaration.span)
    }
}
