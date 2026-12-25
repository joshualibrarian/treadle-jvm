package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.annotationPath
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.UnsettledFields
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.AxisEntry
import dev.everydaythings.treadle.syntax.AxisType
import dev.everydaythings.treadle.syntax.ComputedKey
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.Described
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.ForEntry
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.GeneratorEntry
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.PATTERN_TAG
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.StructLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.syntax.UseEntry
import dev.everydaythings.treadle.syntax.definitionsNamed
import dev.everydaythings.treadle.syntax.describedExpr
import dev.everydaythings.treadle.syntax.foldName
import dev.everydaythings.treadle.syntax.mayWriteANameTwice
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.nestsNothing
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ClaimFields
import dev.everydaythings.treadle.value.ConditionalRequirement
import dev.everydaythings.treadle.value.ContainerReader
import dev.everydaythings.treadle.value.Contribution
import dev.everydaythings.treadle.value.FieldPlaces
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.Generator
import dev.everydaythings.treadle.value.KeyPredicate
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.LiteralId
import dev.everydaythings.treadle.value.LiteralOfName
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.PendingGenerator
import dev.everydaythings.treadle.value.Placed
import dev.everydaythings.treadle.value.Produced
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.SettlingFields
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.declares
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.pendingOf
import dev.everydaythings.treadle.value.resolveDefault
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.writtenOf

/** An entry run when the container settles, and the written key it follows: a field whose key is computed, or a generator. */
private sealed class DeferredEntry(val after: String?) {
    class ComputedField(after: String?, val field: Field, val key: ComputedKey) : DeferredEntry(after)

    class Generating(after: String?, val generator: GeneratorEntry) : DeferredEntry(after)
}

/** One literal's entries as they bind, the generated ones deferred until its container settles. */
internal class LiteralBinding(
    private val binder: Binder,
    private val literal: Literal,
    private val scope: Scope,
    private val role: Role,
    private val place: Place?,
    private val site: LiteralSite,
    /** A template's: the path of the container its fields are given to, which names them where it has no [place]. */
    private val named: String?,
    /** The keys a read selects through it, from its field down: those fields are named where the read lands, as [named] (SPEC §3.5). */
    private val selected: List<String>,
) {
    private val evaluator: Evaluator get() = binder.evaluator
    private val errors: Errors get() = evaluator.errors
    private val budget: Budget get() = evaluator.budget
    private val meet: Meet get() = evaluator.meet

    /** Where the container it builds is, from the root: its place, the container its template gives fields to, or what is being read. */
    private val path: String = place?.path ?: named ?: Thunk.buildingPath().orEmpty()

    /** Where what decides its fields reads, and what that says is said: where a definition wrote it, else [path] (SPEC §7.3, §12.2). */
    private val decidingPath: String get() = place?.origin?.path ?: path

    /** Where a definition writes the container, where a claim reads that definition's text here (SPEC §12.2). */
    private val definedPath: String? = place?.origin?.path ?: Thunk.definedPath()

    /** Of each literal's key rules, the first to admit a name applies (SPEC §4.2). */
    private val fields = linkedMapOf<String, Binding>()
    private val id = LiteralId { fields.keys }

    /** The container the literal builds: [fields], then settled with what its generators give. */
    private var container: Map<String, Binding> = fields

    /** Values read the container as the bundle has it (SPEC §3.5), and these fields until that is built. */
    val fieldScope: Scope = if (literal.written == null) {
        scope
    } else {
        besideWritten(scope, place).child(
            mergedView(place, inClaim = role == Role.CLAIM, meet.taking::of) { container },
            writtenAt = place?.origin?.let { origin ->
                besideWritten(scope.whereWritten(), origin).child(mergedView(origin, inClaim = false, meet.taking::of) { container })
            },
        )
    }

    /** The key of the facet this literal stamps what it holds with, where a selecting fragment wrote it so (SPEC §6.3). */
    private val stampKey: String? = literal.written?.let { evaluator.world.stamps[it] }?.key

    private val deferred = arrayListOf<DeferredEntry>()
    private var lastWritten: String? = null
    private val annotations = linkedMapOf<String, Binding>()

    /** What a shape's `@name?` entries write, which declare what is said of it (SPEC §4.4). */
    private val declared = linkedMapOf<String, Binding>()

    /** Every entry of a name this literal writes more than once, where it may (SPEC §2.2). */
    private val repeating: LiteralOfName? = if (mayWriteANameTwice(literal.entries)) LiteralOfName() else null
    private val fieldAnnotations = linkedMapOf<String, Binding>()
    private val keyRules = arrayListOf<KeyRule>()
    private val conditionals = arrayListOf<ConditionalRequirement>()

    /** A cycle a key that tests names closes through the container: the container is on it, and ⊥ (SPEC §3.5). */
    private var cycle: Bottom? = null

    /** The container the literal builds; what binding it says is said of it (SPEC §12.2). */
    fun bound(): Value = Thunk.buildingAt(path) { built() }

    private fun built(): Value {
        collect(literal.entries)
        cycle?.let { return it }
        // A template's fields are counted where its rounds give them; a malformed entry's field is none the load creates (SPEC §11).
        if (site != LiteralSite.TEMPLATE && !budget.field(fields.values.count { !it.writtenByMalformedEntry })) return budget.bottom()
        // Vocabulary closes, a contract's literals excepted; `_: _` admits all by a key rule, leaving this flag set.
        val closed = role == Role.VOCABULARY && literal.written?.let { it in evaluator.world.contractLiterals } != true
        // Generated entries await every fragment's written fields (SPEC §3.5); where written, a field is not read anew.
        val pending = if (deferred.isEmpty()) {
            emptyList()
        } else {
            listOf(
                PendingGenerator(
                    LiteralGenerator(),
                    fields.filterValues { !it.annotationsOnly }.keys.toList(),
                    fromShape = role == Role.VOCABULARY,
                ),
            )
        }
        container =
            meet.settler.fieldsOf(UnsettledFields(fields, pending, meet.gather.literal(fields, role), role, readsDefinitionFields = false))
        return StructValue(
            fields = container,
            keyRules = keyRules,
            isClosed = closed,
            annotations = meet.gather.heldTo(annotations, declared),
            declares = declared,
            conditionals = conditionals,
            role = role,
            span = literal.span,
            fieldAnnotations = fieldAnnotations,
            stamps = listOfNotNull(literal.written?.let { evaluator.world.stamps[it] }),
            path = (place?.path ?: named).takeIf { role == Role.CLAIM },
        )
    }

    private fun collect(entries: List<Entry>) {
        for (entry in entries) {
            when (entry) {
                is Field -> when (val key = entry.key) {
                    // A pattern key shapes what the container admits, so binds before anything meets it.
                    is ComputedKey ->
                        if (testsNames(key.expression)) {
                            bindComputedKey(entry, key, scope, fields, keyRules)
                        } else {
                            deferred.add(DeferredEntry.ComputedField(lastWritten, entry, key))
                        }
                    is NameKey -> {
                        if (!key.isDefinition) bind(entry, key.name, fields)
                        if (!key.isDefinition && !entry.isAnnotation) lastWritten = key.name
                    }
                }
                is KeyRuleEntry -> bindKeyRule(entry)
                is RequirementEntry -> bindRequirement(entry)
                is GeneratorEntry -> {
                    if (role == Role.VOCABULARY && site != LiteralSite.TEMPLATE) refuseTemplateEdits(entry.body)
                    deferred.add(DeferredEntry.Generating(lastWritten, entry))
                }
                // Axes and contracts are read in their own phase; `use` was spliced by the loader (SPEC §2.8).
                is AxisEntry, is ContractEntry, is UseEntry -> Unit
            }
        }
    }

    /** A computed key that plainly tests names: a `` pattern`…` ``, a `#definition` or an axis `~f`. */
    private fun testsNames(written: Expr): Boolean = written.ungrouped.let { key ->
        (key is Reference && key.isDefinition) || (key is TaggedLiteral && key.tag == PATTERN_TAG) || key is AxisType
    }

    /** A computed key's entry (SPEC §2.3): a string names a field, a pattern or an axis's keys a key rule. */
    private fun bindComputedKey(
        field: Field,
        key: ComputedKey,
        keyScope: Scope,
        into: MutableMap<String, Binding>,
        rules: MutableList<KeyRule>,
    ) {
        val test = key.expression.ungrouped
        if (test is AxisType) {
            axisKeys(test)?.let { bindComputedKeyRule(field, key, rules, it) }
            return
        }
        // A key is one value, so a disjunction gives its default (SPEC §3.4).
        val computed = resolveDefault(Thunk.buildingAt(decidingPath, deciding = true) { evaluator.evaluateField(test, keyScope, role) })
        val name = when (computed) {
            // Normalized like any written name (SPEC §2.1).
            is StringValue -> foldName(computed.value)
            is PatternValue -> return bindComputedKeyRule(field, key, rules, KeyPredicate.Matching(computed.pattern))
            is Bottom -> {
                errors.report(computed.error)
                if (computed.error.code == ErrorCode.REFERENCE_CYCLE && testsNames(test)) cycle = computed
                return
            }
            // Which fields exist is known at load (SPEC §7.2, §10.4).
            is FormulaValue -> {
                errors.report(ErrorCode.TYPE_MISMATCH, key.span, "a computed key must be known at load, and this one reads an oracle")
                return
            }
            else -> {
                errors.report(
                    ErrorCode.TYPE_MISMATCH,
                    key.span,
                    "a computed key must yield a string or a pattern, not ${valueText(computed)}",
                )
                return
            }
        }
        // A malformed entry beside an entry of its name binds nothing (SPEC §2.2, §12.2).
        if (field.isMalformed && (into[name] ?: fields[name]) != null) return
        bind(field, name, into)
    }

    /** [field] bound as [name] into [into], or among the annotations if it is one, meeting the entries of its name bound before it (SPEC
     * §2.2). */
    private fun bind(field: Field, name: String, into: MutableMap<String, Binding>) {
        // An annotation's value is content, so it binds as a claim even inside a definition (SPEC §4.4).
        val declares = field.isAnnotation && field.isOptional && role == Role.VOCABULARY
        val target = when {
            declares -> declared
            field.isAnnotation -> annotations
            else -> into
        }
        if (bindsNothing(field, name, target)) return
        if (field.isEdit) evaluator.world.editsWritten += field.span
        val valueRole = if (field.isAnnotation && !declares) Role.CLAIM else role
        val described = describedExpr(field.value)
        val describing = describing(field, described, valueRole)
        val fieldPlace = when {
            field.isAnnotation -> null
            name == stampKey -> place?.child(name, path)
            else -> place?.child(name)
        }
        // The field a read selects lands where the read does, and so does what the read selects through it.
        val selects = !field.isAnnotation && selected.firstOrNull() == name
        val within = if (selects) selected.drop(1) else emptyList()
        val valueIn = { valueScope: Scope, valuePlace: Place? ->
            if (describing == null) {
                evaluator.evaluateField(field.value, valueScope, valueRole, valuePlace, within)
            } else {
                val rest =
                    described.rest?.let { evaluator.evaluateField(it, valueScope, valueRole, valuePlace) } ?: Top(span = field.span)
                meet.meet(rest, describing.force())
            }
        }
        // A shape's fields are required unless `?`; a claim's, annotations and a malformed entry demand nothing (SPEC §12.2).
        val required =
            role == Role.VOCABULARY && !field.isAnnotation && !field.isOptional && described.rest != null && !field.valueIsMalformed
        val fieldPath = when {
            field.isAnnotation -> annotationPath(path, name)
            // A facet's stamp adds no step to the path of what it stamps (SPEC §6.3).
            name == stampKey -> path
            selects && place?.path == null -> path
            else -> pathJoin(path, name)
        }
        // Where the definition writes it, or, in the definition itself, its own path.
        val definedFieldPath = when {
            field.isAnnotation -> definedPath?.let { annotationPath(it, name) }
            name == stampKey -> definedPath
            else -> definedPath?.let { pathJoin(it, name) }
        }
        // A claim holds claims: what names a shape there is the claim of it, its operand still the shape it names (SPEC §3.2, §9).
        val held = { value: Value -> if (role == Role.CLAIM) meet.fold.claimed(value) else value }
        val heldIn = { valueScope: Scope, valuePlace: Place? -> held(valueIn(valueScope, valuePlace)) }
        // A chain of `&` is its terms, each an operand of the field (SPEC §3.3); braces describing the field are met in whole.
        val terms = described.rest?.takeIf { describing == null }?.let(::meetOperands)?.takeIf { it.size > 1 }
        lateinit var bound: Binding
        val written = if (role == Role.CLAIM && terms == null && !isLiteral(field.value)) {
            Thunk.lazy(span = field.value.span, writtenAs = writtenAs(field, describing)) { valueIn(fieldScope, fieldPlace) }
        } else {
            null
        }
        val thunk = if (terms == null) {
            Thunk.lazy(name = fieldPath, span = field.span, writtenAs = writtenAs(field, describing), definedAt = definedFieldPath) {
                written?.let { held(it.force()) } ?: valueIn(fieldScope, fieldPlace)
            }
        } else {
            Thunk.lazy(name = fieldPath, span = field.span, definedAt = definedFieldPath) {
                held(evaluator.evaluateChain(field.value, bound.operands, fieldScope, valueRole, fieldPlace))
            }
        }
        fun readerOf(value: Expr, read: (Scope, Place?) -> Value) =
            if (field.isAnnotation) null else fieldReader(value, name, fieldPlace, definedFieldPath ?: fieldPath, read)
        val reader = readerOf(field.value, heldIn)
        // Each term read where it is written, or as its own reader reads it in a container it lands in.
        val reads = terms?.map { term ->
            val read = { termScope: Scope, termPlace: Place? -> evaluator.evaluateTerm(term, termScope, valueRole, termPlace) }
            val termThunk = Thunk.lazy(span = term.span) { evaluator.unlessOnRing(term, read(fieldScope, fieldPlace)) }
            Triple(term, termThunk, readerOf(term, read))
        } ?: listOf(written?.let { Triple(field.value, it, readerOf(field.value, valueIn)) } ?: Triple(field.value, thunk, reader))
        val declarations = if (field.isAnnotation) null else declaresOf(describing.takeIf { role == Role.VOCABULARY }, described.rest)
        bound = Binding(
            thunk = thunk,
            isRequired = required,
            docs = field.docs,
            annotationsOnly = describing != null && described.rest == null,
            readInContainer = reader,
            declares = declarations,
            isWrittenOnlyByMalformedEntries = field.valueIsMalformed,
            writtenByMalformedEntry = field.isMalformed,
            places = FieldPlaces(
                span = field.span,
                valueSpan = field.value.span,
                keySpan = field.key.span,
            ),
            operands = { entry ->
                val contribution = repeating?.let { Contribution(it.within(if (field.isAnnotation) "@$name" else name), entry) }
                reads.map { (term, termThunk, termReader) ->
                    termOperand(term, termThunk, entry, field.isEdit, termReader, valueRole, contribution)
                }
            },
        )
        target[name] = target[name]?.let { joined(name, it, bound, annotation = field.isAnnotation) } ?: bound
        if (describing != null) {
            val said = fieldAnnotationsFrom(describing, declarations, described.annotations.first().span, fieldPath)
            fieldAnnotations[name] = fieldAnnotations[name]?.let { joined(name, it, said, annotation = true) } ?: said
        }
    }

    /** Two entries of [name] in this literal, an [annotation]'s or a field's, as one: they meet as two literals' do (SPEC §2.2). */
    private fun joined(name: String, earlier: Binding, later: Binding, annotation: Boolean): Binding = if (annotation) {
        meet.gather.pooledAnnotations(mapOf(name to earlier), mapOf(name to later)).getValue(name)
    } else {
        meet.gather.joined(name, earlier, later, role)
    }

    /** [field], a template's or a computed key's, given at [key] as one of the entries of its name this literal writes (SPEC §2.2). */
    private fun contributed(key: String, field: Binding): Binding {
        val contribution = Contribution(repeating?.within(key) ?: return field, field)
        return field.copy(operands = field.operands.map { it.contributed(contribution) })
    }

    /** [term], written at [entry], as an operand: a literal is the field's own text, anything else a value handed to it (SPEC §9). */
    private fun termOperand(
        term: Expr,
        thunk: Thunk,
        entry: Binding,
        isEdit: Boolean,
        reader: ContainerReader?,
        valueRole: Role,
        contribution: Contribution?,
    ): Operand {
        val readsFields = if (valueRole == Role.VOCABULARY) binder.fieldsRead(term).takeIf { it.outsideLiterals }?.names else null
        return Operand(
            thunk,
            entry,
            if (isLiteral(term)) Operand.Kind.WRITTEN else Operand.Kind.HANDED,
            reader,
            term.span,
            readsFields?.let { names -> lazy { names.any(fieldScope::binds) } },
            Role.VOCABULARY.takeIf { namesShapes(term) } ?: valueRole,
            isEdit,
            contribution = contribution,
        )
    }

    /** Whether [term] is written out, not named: what it holds is the field's own text, a claim's a claim. */
    private fun isLiteral(term: Expr): Boolean = describedExpr(term).rest?.ungrouped.let { written ->
        written is ContainerLiteral || written is ListLiteral || written is StringLiteral || written is TaggedLiteral ||
            written?.nestsNothing == true || written is Unary && written.operand.nestsNothing
    }

    /** Whether [term] names only shapes: definitions, and disjunctions and chains of them, the shapes the field is written against, which
     * an edit after it still meets (SPEC §3.3, §9). */
    private fun namesShapes(term: Expr): Boolean = when (val written = term.ungrouped) {
        is Reference -> written.isDefinition
        is DefaultMark -> namesShapes(written.operand)
        is DisjunctionChain -> written.arms.all(::namesShapes)
        is MeetChain -> written.operands.all(::namesShapes)
        else -> false
    }

    /** Annotation-only braces describe a field, never an annotation, and are met into its value (SPEC §4.4). */
    private fun describing(field: Field, described: Described, valueRole: Role): Thunk? {
        val braces = if (!field.isAnnotation) described.annotations else emptyList()
        return if (braces.isEmpty()) null else Thunk.lazy { binder.annotationTop(braces, fieldScope, valueRole) }
    }

    /** A bare definition is told as written, without reading it ([Thunk.definition]). */
    private fun writtenAs(field: Field, describing: Thunk?): Thunk.WrittenAs? {
        val named = (field.value.ungrouped as? Reference)?.takeIf {
            describing == null && it.isDefinition && !Scope.isPrimitiveType(it.name)
        }
        return named?.let { Thunk.WrittenAs(namesNothing = false, definition = { fieldScope.definition(it.name)?.thunk }) }
    }

    /** How [value], a field's or a term of it, read by [valueIn], is read in a container it lands in, where that is not where it was written (SPEC §3.4, §3.5). */
    private fun fieldReader(
        value: Expr,
        name: String,
        fieldPlace: Place?,
        definedAt: String,
        valueIn: (Scope, Place?) -> Value,
    ): ContainerReader? = when {
        // A definition's field is reread in each container it meets, a `#name` among that container's definitions (SPEC §3.5, §7.3).
        role == Role.VOCABULARY && binder.readsAnyName(value) -> ContainerReader { frame ->
            Thunk.definedAs(definedAt) {
                valueIn(
                    scope.child(frame, writtenAt = fieldScope, definitions = (frame as? ClaimFields)?.definitions.orEmpty()),
                    Place.movedFrom(fieldPlace) { Place.valueUnlessBuilding(frame[name]) },
                )
            }
        }
        // A claim's field, an arm's too, is read in each container its field's chain makes while its place is built, then as built.
        place != null && fieldPlace != null && site != LiteralSite.ROOT && binder.readsAnyName(value) -> object : ContainerReader {
            override val readsAsWritten: Boolean get() = !place.isBuilding()

            override fun invoke(container: Map<String, Thunk>): Value =
                valueIn(besideWritten(scope, place).child(container), fieldPlace.orElse { Place.valueUnlessBuilding(container[name]) })
        }
        else -> null
    }

    /** Whether [field] binds nothing as written: malformed beside an entry of its [name], or `=` in a shape, a malformed entry that writes
     * its field ⊥ (SPEC §2.2, §9, §12.2). */
    private fun bindsNothing(field: Field, name: String, target: MutableMap<String, Binding>): Boolean {
        val refusal = if (field.isMalformed) null else refusedForm(field, name)
        // A template's were said before it generated anything ([refuseTemplateEdits]).
        if (refusal != null && site != LiteralSite.TEMPLATE) errors.report(refusal)
        when (Repeat.of(target[name]?.writtenByMalformedEntry, field.isMalformed || refusal != null)) {
            Repeat.FIRST, Repeat.JOINS -> Unit
            Repeat.DROPPED -> return true
            Repeat.REPLACES -> target.remove(name)
        }
        if (refusal == null) return false
        // Refused before its template generates anything, it gives no field (SPEC §7.2, §9).
        if (site == LiteralSite.TEMPLATE) return true
        // Written ⊥, as a malformed entry's field: demanding nothing, judged by no shape (SPEC §9, §12.2).
        target[name] = Binding(
            thunk = Thunk.of(Bottom(refusal)),
            isWrittenOnlyByMalformedEntries = true,
            writtenByMalformedEntry = true,
            places = FieldPlaces(span = field.span, valueSpan = field.value.span, keySpan = field.key.span),
        )
        return true
    }

    /** What [field]'s form gets wrong: `=` in a shape, its refusal, to say (SPEC §9); `?` on a claim, said, yet bound (SPEC §4.3). */
    private fun refusedForm(field: Field, name: String): TreadleError? {
        // A shape changes by composing, not by edits (SPEC §9).
        if (field.isEdit && role == Role.VOCABULARY && !field.isAnnotation) return shapeEditRefusal(field, name)
        // `?` releases a demand, and only a shape demands (SPEC §4.3); on a claim it is said, then ignored.
        if (role == Role.CLAIM && field.isOptional) {
            val written = when {
                field.isAnnotation -> "@${keyText(name)}"
                field.key is ComputedKey -> "(…)"
                else -> keyText(name)
            }
            val refused =
                TreadleError(ErrorCode.VOCABULARY_IN_CLAIM, "a claim's field is never optional — write ${quoted("$written:")}", field.span)
            errors.report(refused.about(if (field.isAnnotation) annotationPath(path, name) else pathJoin(path, name)))
        }
        return null
    }

    /** `name =` or `f(x) =` in a shape, refused, its key written as it is: a computed one `(…)` (SPEC §9). */
    private fun shapeEditRefusal(field: Field, name: String): TreadleError {
        val key = if (field.key is ComputedKey) "(…)" else keyText(name)
        val head = (field.value as? FunctionLiteral)?.let { "$key(${it.parameterNames.joinToString(", ")})" } ?: key
        return TreadleError(ErrorCode.SYNTAX, "a shape's field is never edited — write ${quoted("$head:")}", field.span)
    }

    /** A shape template's edits, said where written before anything is generated, so once each, a computed key as written (SPEC §9). */
    private fun refuseTemplateEdits(body: StructLiteral) {
        for (entry in body.entries) {
            when {
                entry is GeneratorEntry -> refuseTemplateEdits(entry.body)
                entry is Field && entry.isEdit && !entry.isAnnotation ->
                    errors.report(shapeEditRefusal(entry, (entry.key as? NameKey)?.name.orEmpty()))
            }
        }
    }

    /** What a field declares of what is said of it, as a `_`: what a shape's braces for it, [declaring], declare, and the definitions
     * [rest] names, whatever its value; none where it names none (SPEC §4.4). */
    private fun declaresOf(declaring: Thunk?, rest: Expr?): Thunk? {
        val against = definitionsNamed(rest)
        if (declaring == null && against.isEmpty()) return null
        return Thunk.lazy {
            val declares = against.fold(declaring?.force()?.declares.orEmpty()) { all, shape ->
                all + fieldScope.definition(shape.name)?.declares.orEmpty()
            }
            Top(span = Span.SYNTHETIC, declares = declares)
        }
    }

    /** What a field's annotation-only braces, [describing], say of it, as a struct, held to what the field [declares] (SPEC §4.4). */
    private fun fieldAnnotationsFrom(describing: Thunk, declares: Thunk?, span: Span, path: String): Binding = Binding(
        thunk = Thunk.lazy(name = path) {
            when (val said = describing.force()) {
                is Top -> meet.gather.describedUnder(
                    StructValue(said.annotations, declares = said.declares, role = Role.CLAIM, span = said.span),
                    declares,
                )
                else -> said
            }
        },
        places = FieldPlaces(span = span),
    )

    /** A computed key that tests names: a key rule of its shape, never optional, an edit or in a template (SPEC §2.3, §7.2). */
    private fun bindComputedKeyRule(field: Field, key: ComputedKey, rules: MutableList<KeyRule>, predicate: KeyPredicate) {
        val template = site == LiteralSite.TEMPLATE
        if (template || field.isOptional || field.isEdit) {
            errors.report(
                ErrorCode.TYPE_MISMATCH,
                key.span,
                if (template) {
                    "a computed key that yields a pattern or an axis makes a key rule, and a template holds no key rule"
                } else {
                    "a computed key that yields a pattern or an axis makes a key rule — " +
                        "write it `(k): T`, without ${if (field.isOptional) "`?`" else "`=`"}"
                },
            )
            return
        }
        if (role == Role.CLAIM) return refuseKeyRuleOnClaim(field.span)
        rules.add(
            KeyRule(
                predicate = predicate,
                shapeThunk = binder.ruleShape(field.value, fieldScope, path),
                span = field.span,
                sourceLiteral = id,
                readInContainer = shapeReader(field.value),
            ),
        )
    }

    /** `(~a)`: the axis's keys as a key rule's test, a facet's or the names of a measure's units (SPEC §6.3). */
    private fun axisKeys(test: AxisType): KeyPredicate? = when (val axis = evaluator.declarations[test.name]) {
        is Axis.Facet -> KeyPredicate.AxisKeys(axis)
        is Axis.Measure -> KeyPredicate.AxisKeys(axis) { name -> evaluator.world.units?.dimensionSpelled(name) }
        null -> {
            errors.report(ErrorCode.UNKNOWN_AXIS, test.span, noAxis(test.name))
            null
        }
    }

    private fun bindKeyRule(rule: KeyRuleEntry) {
        // A key rule belongs to a shape (SPEC §4.2): a claim states fields and admits nothing.
        if (role == Role.CLAIM) return refuseKeyRuleOnClaim(rule.span)
        val predicate = when (val written = rule.predicate) {
            is KeyRuleEntry.Predicate.AnyKey -> KeyPredicate.AnyKey
            is KeyRuleEntry.Predicate.Matching -> compiledPredicate(written.pattern) { KeyPredicate.Matching(it) }
            is KeyRuleEntry.Predicate.Excluding -> compiledPredicate(written.pattern) { KeyPredicate.Excluding(it) }
        } ?: return
        keyRules.add(
            KeyRule(
                predicate = predicate,
                shapeThunk = rule.shape?.let { binder.ruleShape(it, fieldScope, path) },
                span = rule.span,
                sourceLiteral = id,
                readInContainer = rule.shape?.let(::shapeReader),
            ),
        )
    }

    /** A key rule's shape, read again in each container its literal is met into, as its fields are (SPEC §3.5). */
    private fun shapeReader(shape: Expr): ContainerReader =
        ContainerReader { frame -> evaluator.evaluateField(shape, scope.child(frame), Role.VOCABULARY) }

    private fun refuseKeyRuleOnClaim(span: Span) {
        errors.report(ErrorCode.VOCABULARY_IN_CLAIM, span, "a claim holds no key rule — write it in a definition")
    }

    private fun compiledPredicate(pattern: Expr, make: (Pattern) -> KeyPredicate): KeyPredicate? {
        val value = evaluator.evaluateField(pattern, scope, Role.VOCABULARY)
        if (value is PatternValue) return make(value.pattern)
        // A pattern refused or malformed carries its own code (SPEC §8.2), and nothing else reports it.
        if (value is Bottom) {
            errors.report(value.error)
            return null
        }
        // A pattern that reads an oracle is a formula, which tests no key at load.
        errors.report(ErrorCode.TYPE_MISMATCH, pattern.span, "a key rule's test must be a pattern, not ${valueText(value)}")
        return null
    }

    private fun bindRequirement(requirement: RequirementEntry) {
        // `?name: { … }` belongs to a shape (SPEC §4.3): in a claim it is said and dropped.
        if (role == Role.CLAIM) {
            errors.report(
                ErrorCode.VOCABULARY_IN_CLAIM,
                requirement.span,
                "a claim holds no conditional requirement — write it in a definition",
            )
            return
        }
        val ruleSource = LiteralId()
        // An always-true key rule: it adds demands without closing the container; names read where it arms (SPEC §3.5).
        val required = Literal(requirement.shape.entries, requirement.shape.span)
        fun body(bodyScope: Scope): Value = when (val bound = binder.bindStruct(required, bodyScope, Role.VOCABULARY)) {
            is StructValue -> bound.copy(
                keyRules = bound.keyRules + KeyRule(
                    KeyPredicate.AnyKey,
                    null,
                    requirement.span,
                    sourceLiteral = bound.keyRules.firstOrNull()?.sourceLiteral ?: ruleSource,
                ),
            )
            else -> bound
        }
        conditionals.add(
            ConditionalRequirement(
                whenPresent = requirement.whenPresent,
                shapeThunk = Thunk.lazy(name = path) { body(fieldScope) },
                span = requirement.span,
                readInContainer = ContainerReader { frame -> Thunk.definedAs(definedPath ?: path) { body(scope.child(frame)) } },
            ),
        )
    }

    /** Runs deferred entries in order: guards, sources and keys read the written fields; bodies the whole (SPEC §3.5). */
    private inner class LiteralGenerator : Generator {
        /** Names these entries could give, or null if any; a lookup of another name need not run them. */
        private val names: Set<String>? by lazy {
            val written = hashSetOf<String>()
            for (deferredEntry in deferred) {
                when (deferredEntry) {
                    is DeferredEntry.ComputedField -> return@lazy null
                    is DeferredEntry.Generating -> if (!addNamesWritten(deferredEntry.generator.body, written)) return@lazy null
                }
            }
            written
        }

        /** The names these entries gave where they ran, a computed key's among them. */
        private val computedSoFar = hashSetOf<String>()

        override fun mayGive(key: String): Boolean = names?.contains(key) ?: true

        override fun gives(key: String): Boolean = key in namesWritten || key in computedSoFar

        /** Names the entries' bodies write literally, whatever a computed key gives: what deciding does not see (SPEC §3.5). */
        private val namesWritten: Set<String> by lazy {
            hashSetOf<String>().also { written ->
                deferred.filterIsInstance<DeferredEntry.Generating>().forEach { addNamesWritten(it.generator.body, written) }
            }
        }

        /** What these entries gave the container where the literal lands, once that has settled. */
        private var givenWhereWritten: Produced? = null

        /** What deciding a claim's arm where it is written found, said once a read of it there asks (SPEC §3.5, §12.2). */
        private val unsaid = arrayListOf<TreadleError>()

        override fun sayFound(container: SettlingFields) {
            if (container !== this@LiteralBinding.container) return
            unsaid.forEach(errors::report)
            unsaid.clear()
        }

        /** A definition decides its fields where it is written, before a shape it is met into settles (SPEC §3.5, §7.3). */
        override fun decideWhereWritten(container: SettlingFields) {
            if (role == Role.VOCABULARY) place?.fields()?.takeIf { it !== container }?.let { settlingOf(it)?.settle() }
        }

        /** What these entries give [container]; what deciding it says is said of it (SPEC §12.2). */
        override fun produce(container: SettlingFields): Produced = Thunk.buildingAt(decidingPath) {
            val home = place?.fields()
            if (home === container) return@buildingAt produceIn(container).also { givenWhereWritten = it }
            // A shape the definition is met into takes what it gave as it does its written fields; while it decides, this reads it so.
            if (role == Role.VOCABULARY && home != null) givenWhereWritten?.let { return@buildingAt it }
            produceIn(container)
        }

        private fun produceIn(container: SettlingFields): Produced {
            // Reads look past the container's own fields (SPEC §3.5), which at the root are its scope.
            val outward = besideMalformed(if (site == LiteralSite.ROOT) scope.withoutValues() else scope, place)
            // Where the literal lands, as written fields read, or the container it settles if that is ⊥ or building (SPEC §3.5, §12.2).
            val landed = { place?.fields() ?: container }
            // What decides a definition's fields reads where it is written, not in each claim it is met into (SPEC §7.3).
            val origin = place?.origin
            val decidingOutward = if (origin == null) outward else besideMalformed(scope.whereWritten(), origin)
            // What decides fields sees what everything met here writes under a literal name, nothing a generator gives (SPEC §3.5).
            val deciding = { writtenOf(origin?.fields() ?: landed()) }
            val writtenScope = decidingOutward.child(
                liveView(inClaim = role == Role.CLAIM, take = meet.taking::of) {
                    LiterallyWritten(deciding(), evaluator.world::isGenerated)
                },
                generated = { name ->
                    name in namesWritten || pendingOf(landed()).any { it.generator.gives(name) } ||
                        deciding()[name]?.let { evaluator.world.isGenerated(it) } == true
                },
            )
            val wholeScope = outward.child(generatingView(inClaim = role == Role.CLAIM, meet.taking::of, landed))
            // A claim's arm decided where it is written, not where it lands, keeps what it finds until a read of it there (SPEC §3.5, §12.2).
            val say: (TreadleError) -> Unit =
                if (site == LiteralSite.ARM && container === this@LiteralBinding.container) unsaid::add else errors::report
            val placed = ArrayList<Placed>(deferred.size)
            val rules = arrayListOf<KeyRule>()
            val given = linkedMapOf<String, Binding>()
            val failures = arrayListOf<Pair<Generator, Bottom>>()
            val generatedBy = deferred.map { deferredEntry ->
                linkedMapOf<String, Binding>().also { generated ->
                    when (deferredEntry) {
                        is DeferredEntry.ComputedField ->
                            bindComputedKey(deferredEntry.field, deferredEntry.key, writtenScope, generated, rules)
                        is DeferredEntry.Generating -> {
                            val failure = generate(deferredEntry.generator, writtenScope, wholeScope, generated, failures, say)
                            failure?.let { failures += this to it }
                        }
                    }
                }
            }
            // A key given twice is one field, its entries met, placed where the first gives it; a key written computed binds before what a
            // generator gives (SPEC §2.2, §3.7).
            val replacedMalformed = deferred.map { hashSetOf<String>() }
            val placedBy = hashMapOf<String, Int>()
            val computedFirst = deferred.indices.sortedBy { deferred[it] !is DeferredEntry.ComputedField }
            for (index in computedFirst) {
                for ((key, field) in generatedBy[index]) {
                    val earlier = (given[key] ?: fields[key])?.writtenByMalformedEntry
                    when (
                        given.putEntry(key, field, earlier, field.writtenByMalformedEntry) { met, next ->
                            joined(key, met, next, false)
                        }
                    ) {
                        Repeat.REPLACES -> {
                            replacedMalformed[index] += key
                            placedBy[key] = index
                        }
                        Repeat.FIRST, Repeat.JOINS -> placedBy.putIfAbsent(key, index)
                        Repeat.DROPPED -> Unit
                    }
                }
            }
            computedSoFar += given.keys
            for ((index, deferredEntry) in deferred.withIndex()) {
                val own = generatedBy[index].keys.filter { placedBy[it] == index }.associateWith { given.getValue(it) }
                if (deferredEntry is DeferredEntry.Generating) own.values.forEach(evaluator.world::generated)
                placed.add(Placed(deferredEntry.after, own, replacedMalformed[index]))
            }
            return Produced(placed, rules, failures)
        }
    }

    /** Adds the names [body] writes to [into]; false where one is computed. */
    private fun addNamesWritten(body: StructLiteral, into: MutableSet<String>): Boolean {
        for (entry in body.entries) {
            when (entry) {
                is Field -> when (val key = entry.key) {
                    is NameKey -> if (!key.isDefinition && !entry.isAnnotation) into.add(key.name)
                    else -> return false
                }
                is GeneratorEntry -> if (!addNamesWritten(entry.body, into)) return false
                else -> Unit
            }
        }
        return true
    }

    /** A generator's fields into [into], guard and source in [writtenScope], body in [wholeScope], [failures] those a ⊥ left none, which [say] says. */
    private fun generate(
        generator: GeneratorEntry,
        writtenScope: Scope,
        wholeScope: Scope,
        into: MutableMap<String, Binding>,
        failures: MutableList<Pair<Generator, Bottom>>,
        say: (TreadleError) -> Unit,
    ): Bottom? {
        val produced = try {
            evaluator.comprehensions.generate(generator, writtenScope, role, wholeScope, path, into, failures, ::contributed) ?: return null
        } catch (_: WaitsForRun) {
            // Which fields exist is known at load (SPEC §7.2, §10.4).
            Bottom.of(
                ErrorCode.TYPE_MISMATCH,
                (generator as? ForEntry)?.source?.span ?: generator.span,
                "a comprehension's source must be known at load, and this one reads an oracle",
            )
        }
        // A ⊥ the generator read of a field is that field's, said there; whatever reads it says nothing of its own (SPEC §4.2, §12.2).
        if (!produced.span.isWritten || produced.span.startsWithin(generator.span)) say(produced.error)
        return produced
    }
}
