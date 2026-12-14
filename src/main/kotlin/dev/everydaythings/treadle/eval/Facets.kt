package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.axisPath
import dev.everydaythings.treadle.listed
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.AxisEntry
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.ForEntry
import dev.everydaythings.treadle.syntax.IfEntry
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.syntax.UseEntry
import dev.everydaythings.treadle.syntax.describedExpr
import dev.everydaythings.treadle.syntax.foldName
import dev.everydaythings.treadle.syntax.mapInner
import dev.everydaythings.treadle.syntax.meetExpr
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.nfc
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.FacetStamp

/** A fragment's selection of one key of one facet, the [stamp] a value it marks holds, written at [span]. */
internal class Stamp(val stamp: FacetStamp, val span: Span)

/** Facet keys a fragment selects, by `~axis: "key"` or an `axis/key` name; a disagreement is an error (SPEC §6.3). */
internal class FacetSelector(private val errors: Errors, private val declarations: Declarations, private val budget: Budget) {
    fun stampsFor(document: Document, fragment: Fragment): List<Stamp> {
        val explicit = linkedMapOf<String, Stamp>()
        for (entry in document.entries) {
            if (entry !is AxisEntry.Selection) continue
            val axis = declarations[entry.name]
            if (axis !is Axis.Facet) {
                refuse(
                    entry.name,
                    ErrorCode.UNKNOWN_AXIS,
                    entry.span,
                    if (axis == null) noAxis(entry.name) else "${quoted("~${entry.name}")} is a measure, and has no keys to select",
                )
                continue
            }
            // A selection's key is read as every key is (SPEC §2.1).
            val key = foldName(entry.key)
            if (!axis.admits(key, budget)) {
                notInRange(key, axis, entry.span)
                continue
            }
            // A fragment selects a facet once (SPEC §6.3): a second selection conflicts, even of the same key.
            val first = explicit[entry.name]
            if (first != null) {
                refuse(
                    entry.name,
                    ErrorCode.CONFLICTING_STAMP,
                    entry.span,
                    "this fragment already selects ${quoted("~${entry.name}: ${stringText(first.stamp.key)}")} — select each facet once",
                    listOf(TreadleError.Related("the other selection", first.span)),
                )
                continue
            }
            explicit[entry.name] = Stamp(FacetStamp(entry.name, key, axis.keys), entry.span)
        }

        inferFromName(fragment)?.let { inferred ->
            val stated = explicit[inferred.stamp.facet]
            if (stated != null && stated.stamp.key != inferred.stamp.key) {
                refuse(
                    inferred.stamp.facet,
                    ErrorCode.CONFLICTING_STAMP,
                    stated.span,
                    "${quoted("~${inferred.stamp.facet}: ${stringText(stated.stamp.key)}")} disagrees with the fragment's directory, " +
                        "${quoted(nfc(fragment.name))} — make them agree",
                )
            } else if (stated == null) {
                explicit[inferred.stamp.facet] = inferred
            }
        }

        // Declaration order is nesting order, so the stamps sort by the axis's position.
        return declarations.axes.mapNotNull { explicit[it.name] }
    }

    /** Only a name `<facet>/<key>` selects, the facet all before the last `/`, as the host gave it; a bare name never does (SPEC §6.3). */
    private fun inferFromName(fragment: Fragment): Stamp? {
        val name = nfc(fragment.name)
        val slash = name.lastIndexOf('/')
        if (slash < 0) return null
        val facet = name.substring(0, slash)
        val axis = declarations[facet] as? Axis.Facet ?: return null
        val key = foldName(name.substring(slash + 1))
        if (!axis.admits(key, budget)) {
            notInRange(key, axis, Span(fragment, 0, 0))
            return null
        }
        return Stamp(FacetStamp(facet, key, axis.keys), Span.SYNTHETIC)
    }

    /** [key], which [facet] does not have, refused at [span], with its keys where it lists them. */
    private fun notInRange(key: String, facet: Axis.Facet, span: Span) {
        val tail = facet.keys?.distinct()?.let { " — its keys are " + listed(it.map { key -> stringText(key) }) }.orEmpty()
        refuse(
            facet.name,
            ErrorCode.UNKNOWN_AXIS,
            span,
            "${quoted("~${facet.name}")} has no key ${stringText(key)}$tail",
            listOf(TreadleError.Related("the facet", facet.span)),
        )
    }

    /** What is wrong with a selection of [facet], said of the axis (SPEC §6.3, §12.2). */
    private fun refuse(facet: String, code: ErrorCode, span: Span, message: String, related: List<TreadleError.Related> = emptyList()) =
        errors.report(TreadleError(code, message, span, related).about(axisPath(facet)))
}

/** A fragment's facet stamps (SPEC §6.3): leaf claims wrap as `{key: value}`, structure recursing; so do annotation values, not shapes. */
internal class FacetTransform(private val stamps: List<Stamp>, private val stamped: MutableMap<Expr, FacetStamp>) {
    fun apply(document: Document): Document = if (stamps.isEmpty()) {
        document
    } else {
        document.copy(entries = entries(document.entries, inDefinition = false))
    }

    private fun entries(list: List<Entry>, inDefinition: Boolean): List<Entry> = list.map { entry(it, inDefinition) }

    private fun entry(entry: Entry, inDefinition: Boolean): Entry = when (entry) {
        is Field -> field(entry, inDefinition)
        // Vocabulary, statements about shape, or worlds: none is a claim, so none wraps.
        is KeyRuleEntry, is RequirementEntry, is AxisEntry, is ContractEntry, is UseEntry -> entry
        // A comprehension generates claims, so its body is transformed like any other.
        is ForEntry -> entry.copy(body = entry.body.withEntries(entries(entry.body.entries, inDefinition)))
        is IfEntry -> entry.copy(body = entry.body.withEntries(entries(entry.body.entries, inDefinition)))
    }

    private fun field(field: Field, inDefinition: Boolean): Field {
        // A definition and what it writes are shape, an annotation's declaration `@name?: T` among them; an annotation's value is content.
        val isShape = (field.key as? NameKey)?.isDefinition == true || inDefinition && (!field.isAnnotation || field.isOptional)
        return when {
            // What a malformed entry wrote is ⊥, and nothing to stamp (SPEC §12.2).
            field.valueIsMalformed -> field
            isShape -> field.copy(value = value(field.value, inDefinition = true))
            else -> claim(field)
        }
    }

    /** An edit's verb goes to the innermost key, `full: { es = "X" }`, so a fragment replaces only its own line (SPEC §9). */
    private fun claim(field: Field): Field {
        val described = describedExpr(field.value)
        val rest = described.rest
        if (!field.isEdit || rest == null || !isLeaf(rest)) return field.copy(value = value(field.value, inDefinition = false))
        val wrapped = wrap(rest, replaces = true, at = field.span)
        return field.copy(isEdit = false, value = meetExpr(wrapped, described.annotations.map { value(it, inDefinition = false) }))
    }

    private fun isLeaf(expression: Expr): Boolean =
        expression.ungrouped !is ContainerLiteral && !isStructuralMeet(expression) && !namesOnlyDefinitions(expression)

    /** `#A`, or `#A & #B`: definitions alone, which never wrap: a definition does not translate, and what it gives a claim is every key's
     * (SPEC §6.3). */
    private fun namesOnlyDefinitions(expression: Expr): Boolean = meetOperands(expression).all { it is Reference && it.isDefinition }

    /** Describing braces are content, the value transformed alone (SPEC §4.4); the innermost stamp marks the fragment text (SPEC §6.3). */
    private fun value(expression: Expr, inDefinition: Boolean): Expr {
        val described = describedExpr(expression)
        if (described.annotations.isEmpty()) return plain(expression, inDefinition)
        val rest = described.rest?.let { written ->
            if (!inDefinition && written is Reference && written.isDefinition) marked(written) else plain(written, inDefinition)
        }
        val annotations = described.annotations.map { plain(it, inDefinition) }
        return if (rest == null) meetExpr(annotations.first(), annotations.drop(1)) else meetExpr(rest, annotations)
    }

    /** [reference], a copy of its own that the innermost stamp marks. */
    private fun marked(reference: Reference): Reference = reference.copy().also { copy ->
        stamps.lastOrNull()?.let {
            stamped[copy] =
                it.stamp
        }
    }

    private fun plain(expression: Expr, inDefinition: Boolean): Expr {
        val written = expression.ungrouped
        return when {
            written is ContainerLiteral -> written.withEntries(entries(written.entries, inDefinition))
            // A definition a claim names never wraps: what describes it is stamped (SPEC §6.3).
            namesOnlyDefinitions(written) -> written
            isStructuralMeet(written) -> structuralMeet(written, inDefinition)
            // In a shape an annotation is stamped however deep it is written: a list's item, a conditional's branch (SPEC §4.4).
            inDefinition -> written.mapInner { value(it, inDefinition = true) }
            else -> wrap(written)
        }
    }

    /** `#S & { … }` is structure, read as the bare struct is; another kind of operand makes it a leaf (SPEC §6.3). */
    private fun isStructuralMeet(expression: Expr): Boolean {
        if (expression.ungrouped !is MeetChain) return false
        val operands = meetOperands(expression)
        val structural = operands.all { it is ContainerLiteral || (it is Reference && it.isDefinition) }
        return structural && operands.any { it is ContainerLiteral }
    }

    /** One chain, its literals' values stamped; references stay as written: a definition never wraps. */
    private fun structuralMeet(expression: Expr, inDefinition: Boolean): Expr =
        MeetChain(meetOperands(expression).map { if (it is ContainerLiteral) value(it, inDefinition) else it }, expression.span)

    /** First-declared axis outermost; a [replaces] verb, written [at] its field, goes on the innermost key, the outer ones shared. */
    private fun wrap(expression: Expr, replaces: Boolean = false, at: Span? = null): Expr =
        stamps.foldRightIndexed(expression) { index, stamp, inner ->
            val innermost = index == stamps.lastIndex
            val wrapper = StructLiteral(
                listOf(
                    Field(
                        key = NameKey(stamp.stamp.key, isDefinition = false, span = stamp.span),
                        value = inner,
                        isAnnotation = false,
                        optionalSpan = null,
                        isEdit = replaces && innermost,
                        docs = emptyList(),
                        span = at?.takeIf { innermost } ?: inner.span,
                    ),
                ),
                inner.span,
            )
            stamped[wrapper] = stamp.stamp
            wrapper
        }
}
