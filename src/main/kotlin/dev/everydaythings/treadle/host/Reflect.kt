package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ExportOptions
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.schema.SchemaAxis
import dev.everydaythings.treadle.schema.SchemaConditional
import dev.everydaythings.treadle.schema.SchemaDecade
import dev.everydaythings.treadle.schema.SchemaDefinition
import dev.everydaythings.treadle.schema.SchemaField
import dev.everydaythings.treadle.schema.SchemaKeyRule
import dev.everydaythings.treadle.schema.SchemaShape
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.schema.SchemaUnit
import dev.everydaythings.treadle.schema.UnknownNote
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.KeyPredicate
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.annotationBindings
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.unitText
import java.util.IdentityHashMap

/** Every definition by its path, one met in another a [SchemaType.Reference]; annotations past [most] values reflect as none (SPEC §12.3). */
internal fun reflectDefinitions(
    definitions: Map<String, Definition>,
    most: Long,
    read: Map<Value, Definition> = emptyMap(),
): Map<String, SchemaDefinition> {
    val reflector = Reflector(definitions.mapValues { it.value.value }, most, read = read)
    return definitions.mapValues { reflector.definition(it.value) }
}

/** Every definition [root] holds, [definitions] the root's, each once by the path it is written at: a container's definitions, each with
 * those it holds, before its fields; walked, not recursed, as the document decides the depth (SPEC §12.3). */
internal fun heldDefinitions(root: Value, definitions: Map<String, Definition>): Map<String, Definition> {
    val found = LinkedHashMap<String, Definition>()
    val reached = identitySet<Any>()
    val unread = ArrayDeque<Any>()
    fun reach(parts: List<Any>) = parts.asReversed().forEach(unread::addLast)

    // A definition a container is met with is the one written where it was written (SPEC §4.1).
    fun held(declared: Collection<Definition>): List<Definition> = declared.filter(reached::add)
    reach(held(definitions.values) + root)
    while (unread.isNotEmpty()) {
        when (val next = unread.removeLast()) {
            is Definition -> {
                found[next.path] = next
                reach(listOf(next.value))
            }
            is Value -> if (reached.add(next)) {
                reach(
                    when (next) {
                        is StructValue -> held(next.definitions.values) + next.fields.values.map { it.thunk.force() }
                        is SequenceValue -> next.fields.values.map { it.thunk.force() }
                        is ListValue -> (next.itemThunks + listOfNotNull(next.tailThunk)).map { it.force() }
                        is DisjunctionValue -> next.arms.map { it.thunk.force() }
                        is ConjunctionValue -> next.parts
                        else -> emptyList()
                    },
                )
            }
        }
    }
    return found
}

/** The paths of a struct's provenance (SPEC §4.5); empty for anything else. */
internal fun provenance(value: Value): List<String> = (value as? StructValue)?.provenance.orEmpty().map { it.path }

/** [value]'s own annotations, or, given [field], what describes that field of it (SPEC §4.4); null where none. */
internal fun annotations(value: Value, field: String?): StructValue? {
    if (field == null) return ownAnnotations(value)
    val keyed = value as? KeyedValue ?: return null
    val held = keyed.fields[field]?.thunk?.force()
    // A container says what describes it itself, an edit's replacement anew; what braces said of the field describes only a scalar.
    if (held is KeyedValue) return ownAnnotations(held)
    return held?.let(::ownAnnotations) ?: keyed.fieldAnnotations[field]?.thunk?.force() as? StructValue
}

/** What [definition] says of itself: its value's own annotations, else those its braces of only annotations say (SPEC §4.4). */
internal fun definitionAnnotations(definition: Definition): StructValue? =
    ownAnnotations(definition.value) ?: annotationsApart(definition)?.let { valued(it.annotations, it.span) }

/** The braces of only annotations [definition] is written with where its value is no container to hold them (SPEC §4.4). */
private fun annotationsApart(definition: Definition): Top? = definition.annotationsApart() as? Top

/** A struct's or a sequence's own annotations, or those of a `_` that only names itself, each that has a value (SPEC §12.1, §12.3). */
private fun ownAnnotations(value: Value): StructValue? = value.annotationBindings?.let { valued(it, value.span) }

/** The [annotations] that have a value, as a struct; null where none has. */
private fun valued(annotations: Map<String, Binding>, span: Span): StructValue? {
    val own = annotations.filterValues { annotation ->
        val held = annotation.thunk.force()
        // One its declaration refuses is ⊥, a field it does not admit or refuses included, and reflects as none (SPEC §4.4, §12.3).
        exported(held, ExportOptions()) !== ExportOptions.OMIT && !holdsRefusal(held)
    }
    return if (own.isEmpty()) null else StructValue(own, span = span)
}

/** Whether [value] holds, at any depth, a field no shape admits, or one whose value is ⊥; [known], what each value walked holds. */
private fun holdsRefusal(value: Value, known: MutableMap<Value, Boolean> = IdentityHashMap()): Boolean {
    if (value !is KeyedValue) return false
    known[value]?.let { return it }
    // Met again on its own path, it holds nothing more.
    known[value] = false
    return value.fields.values.any { field ->
        field.refusal != null || field.thunk.isForced && field.thunk.force().let { it is Bottom || holdsRefusal(it, known) }
    }.also { known[value] = it }
}

/** [value]'s type, a definition of [definitions] where it is one by its path. */
internal fun reflectType(value: Value, definitions: Map<String, Value>, most: Long, read: Map<Value, Definition> = emptyMap()): SchemaType =
    Reflector(definitions, most, read = read).type(value, identitySet())

/** Every axis, in declaration order (SPEC §6.1, §6.4). */
internal fun reflectAxes(declarations: Declarations): List<SchemaAxis> = declarations.axes.map { axis ->
    when (axis) {
        is Axis.Measure -> SchemaAxis.Measure(
            name = axis.name,
            units = axis.units.values.map { unit ->
                SchemaUnit(
                    name = unit.name,
                    kind = unit.kind,
                    size = unit.size.exportNumber(),
                    zero = unit.zero?.exportNumber(),
                    decade = unit.decade?.let { SchemaDecade(it.number.exportNumber(), unitText(it.units)) },
                )
            },
            dimension = axis.dimension,
            isDerived = axis.isDerived,
            base = axis.base?.name,
        )
        is Axis.Facet -> SchemaAxis.Facet(
            name = axis.name,
            keys = axis.keys,
            pattern = (axis.range as? PatternValue)?.pattern?.source,
        )
    }
}

/** Every oracle's contract (SPEC §10.3); one naming a definition, which it reads apart as [readApart] has it, is a reference to it. */
internal fun reflectContracts(
    contracts: Map<String, Value>,
    definitions: Map<String, Value>,
    readApart: Map<String, Value>,
    most: Long,
    read: Map<Value, Definition> = emptyMap(),
): Map<String, SchemaType> {
    val reflector = Reflector(definitions, most, readApart, read)
    return contracts.mapValues { (_, shape) -> reflector.type(shape, identitySet()) }
}

/** Values described as types, each once, linear in a value's graph, which shares its parts, not in its paths (SPEC §11, §12.3). */
private class Reflector(
    /** Each definition's value, by its path. */
    private val definitions: Map<String, Value>,
    /** The most values annotations may export to, each counted once for every path that reaches it, as the load's export is (SPEC §11). */
    private val most: Long,
    /** Each definition as the contracts read it, apart from the claims' reading, which a contract naming it holds (SPEC §10.3). */
    private val readApart: Map<String, Value> = emptyMap(),
    /** Each definition's value a reference placed where it reads it, by identity, with the definition it read: its provenance (SPEC §4.5). */
    private val read: Map<Value, Definition> = emptyMap(),
) {
    private val interned = InternedTypes()

    /** Each value's type with its annotations, and without, worked out once where no cycle cut it short. */
    private val typed = IdentityHashMap<Value, SchemaType>()
    private val typedBare = IdentityHashMap<Value, SchemaType>()

    /** Each annotation value as data and its size, or null where it reflects as none, worked out once (SPEC §11, §12.3). */
    private val measured = IdentityHashMap<Value, Pair<Any?, Long>?>()

    /** Whether each value holds a refusal, worked out once. */
    private val refusing = IdentityHashMap<Value, Boolean>()

    /** How often a walk has met a value on its own path, or a definition inside its own comparison: what reads either is not kept. */
    private var cuts = 0

    /** Each definition's path by its value, the first winning, and by the value a `#name` brings, without its annotations (SPEC §4.4). */
    private val names = linkedMapOf<Value, String>().apply {
        // A contract's reading of a definition is named as the definition, but where that reading is ⊥ (SPEC §10.3, §12.3).
        for ((path, value) in definitions.toList() + readApart.filterValues { it !is Bottom }.toList()) {
            putIfAbsent(value, path)
            if (value is SequenceValue) putIfAbsent(value.copy(annotations = emptyMap()), path)
        }
    }

    /** The definitions a struct is being compared with, which a struct written against one met inside that comparison is taken as. */
    private val comparing = hashSetOf<String>()

    /** The definition of `_` a reference to it brings [value] as, by the one definition its provenance holds (SPEC §4.5). */
    private fun definitionOfUnderscore(value: Top): String? {
        val path = value.provenance.singleOrNull()?.path ?: return null
        val written = definitions[path] ?: readApart[path]?.takeIf { it !is Bottom } ?: return null
        val brought =
            (written is Top || written is Awaiting) && value.annotations.isEmpty() && value.declares.isEmpty() && value.span == written.span
        return path.takeIf { brought && value.role == Role.VOCABULARY }
    }

    /** The definition [value] is, where it is one, with what it says beside it; a struct by its provenance and its shape, not by equality. */
    private fun referenceTo(value: Value): SchemaType? {
        if (value is Top) return (definitionOfUnderscore(value) ?: names[value])?.let(::reference)
        if (value !is StructValue) return (readAs(value) ?: names[value])?.let(::reference)
        val path = value.provenance.singleOrNull()?.path ?: return null
        val definition = readingOf(value, path) ?: return null
        val reference = reference(path)
        return described(value, definition)?.let { interned.of(SchemaType.All(listOf(reference, it))) } ?: reference
    }

    /** The path of the definition a reference read [value] as, placed where it reads it: its provenance, where another fragment met it (SPEC §4.5). */
    private fun readAs(value: Value): String? = read[value]?.path?.takeIf { it in definitions || it in readApart }

    /** The reading of the definition at [path] that [value] is: by its very fields, else by its shape (SPEC §12.3). */
    private fun readingOf(value: StructValue, path: String): StructValue? {
        val definition = definitions[path] as? StructValue ?: return null
        val readings = listOfNotNull(definition, readApart[path] as? StructValue)
        readings.firstOrNull { reading ->
            value.fields === reading.fields && value.keyRules === reading.keyRules &&
                value.conditionals === reading.conditionals && value.isClosed == reading.isClosed
        }?.let { return it }
        // A shape that holds itself is the definition as far as the comparison has gone; what reads that is not kept.
        if (!comparing.add(path)) {
            cuts++
            return definition
        }
        return try {
            definition.takeIf { sameShape(value, definition) }
        } finally {
            comparing.remove(path)
        }
    }

    /** What [value]'s annotations and its fields' say where they are not [definition]'s, as an open struct whose fields admit anything (SPEC §4.4). */
    private fun described(value: StructValue, definition: StructValue): SchemaType? {
        val fields = value.fields.mapNotNull { (key, field) ->
            val theirs = definition.fields[key]
            val annotations = said(annotationsAt(value, key, field), theirs?.let { annotationsAt(definition, key, it) })
            val docs = if (field.docs === theirs?.docs) emptyList() else field.docs
            if (annotations.isEmpty() && docs.isEmpty()) null else SchemaField(key, SchemaType.AnyValue, false, docs, annotations)
        }
        val annotations = said(arrayOf(value.annotations), arrayOf(definition.annotations))
        if (fields.isEmpty() && annotations.isEmpty()) return null
        return interned.of(SchemaType.Struct(interned.of(SchemaShape(fields, emptyList(), false, emptyList(), annotations))))
    }

    /** What [sources] say as data, but where they are [theirs] themselves. */
    private fun said(sources: Array<Map<String, Binding>?>, theirs: Array<Map<String, Binding>?>?): Map<String, Any?> {
        val same = theirs != null && sources.size == theirs.size && sources.indices.all { sources[it] === theirs[it] }
        return if (same) emptyMap() else annotationData(*sources)
    }

    /** The definition [value] was written with from [index] on, a disjunction whose arms it holds there, in its order and with its
     * defaults: how many arms, and its path (SPEC §12.3). */
    private fun heldAt(value: DisjunctionValue, index: Int): Pair<Int, String>? {
        val union = value.arms[index].via ?: return null
        val path = readAs(union) ?: names[union] ?: return null
        val holds = union.arms.withIndex().all { (offset, arm) ->
            val held = value.arms.getOrNull(index + offset)
            held != null && held.via === union && held.thunk.force() === arm.thunk.force() && held.isDefault == arm.isDefault
        }
        return if (holds) union.arms.size to path else null
    }

    /** A disjunction's arms, each run of them that is a definition's arms as that definition; an ambiguous default is none (SPEC §3.4, §12.3). */
    private fun union(value: DisjunctionValue, seen: MutableSet<Value>): SchemaType {
        val arms = mutableListOf<SchemaType>()
        val oneDefault = value.defaults.size == 1
        var defaultIndex: Int? = null
        var index = 0
        while (index < value.arms.size) {
            val held = heldAt(value, index)
            val length = held?.first ?: 1
            if (oneDefault && value.arms.subList(index, index + length).any { it.isDefault }) defaultIndex = arms.size
            arms += if (held != null) reference(held.second) else type(value.arms[index].thunk.force(), seen)
            index += length
        }
        return SchemaType.Union(arms, defaultIndex)
    }

    private fun reference(path: String): SchemaType = interned.of(SchemaType.Reference(path))

    /** The same shape by its parts, each field of one type at its own path, however the walk reached it (SPEC §12.3). */
    private fun sameShape(value: StructValue, definition: StructValue): Boolean = value.isClosed == definition.isClosed &&
        value.fields.keys == definition.fields.keys &&
        value.keyRules.size == definition.keyRules.size &&
        value.conditionals.map { it.whenPresent } == definition.conditionals.map { it.whenPresent } &&
        identitySet<Value>().let { seen ->
            value.fields.all { (key, field) ->
                val defined = definition.fields.getValue(key)
                defined.isRequired == field.isRequired && type(field.thunk.force(), seen) === type(defined.thunk.force(), seen)
            }
        }

    fun definition(definition: Definition): SchemaDefinition {
        val value = definition.value
        // `#vegan: { @name: … }` constrains nothing and names itself (SPEC §4.4).
        val annotations = annotationData(value.annotationBindings, annotationsApart(definition)?.annotations)
        return SchemaDefinition(
            path = definition.path,
            scope = definition.path.removeSuffix(definitionPath("", definition.name)).removeSuffix("."),
            name = definition.name,
            docs = definition.docs,
            annotations = annotations,
            type = type(value, identitySet(), named = false, annotated = false),
        )
    }

    /** [annotated] false leaves a definition's own annotations to the definition. */
    private fun shapeOf(shape: KeyedValue, seen: MutableSet<Value>, annotated: Boolean = true): SchemaShape = interned.of(
        SchemaShape(
            // An annotation describes a field, and declares none (SPEC §4.4).
            fields = shape.fields.filterValues { !it.annotationsOnly }.map { (key, field) ->
                SchemaField(
                    key,
                    type(field.thunk.force(), seen),
                    field.isRequired,
                    field.docs,
                    annotationData(*annotationsAt(shape, key, field)),
                )
            },
            // The rules its literals write, and those its computed keys give once it is settled (SPEC §2.3, §4.2).
            keyRules = (shape.keyRules + settlingOf(shape.fields)?.also { it.settle() }?.producedRules.orEmpty()).map { rule ->
                val predicate = rule.predicate
                val pattern = when (predicate) {
                    is KeyPredicate.Matching -> predicate.pattern.source
                    is KeyPredicate.Excluding -> predicate.pattern.source
                    is KeyPredicate.AnyKey, is KeyPredicate.AxisKeys -> null
                }
                SchemaKeyRule(
                    pattern = pattern,
                    axis = (predicate as? KeyPredicate.AxisKeys)?.axis?.name,
                    isNegated = predicate is KeyPredicate.Excluding,
                    type = rule.shapeThunk?.let { type(it.force(), seen) } ?: SchemaType.AnyValue,
                )
            },
            isClosed = shape.isClosed,
            conditionals = (shape as? StructValue)?.conditionals.orEmpty().map { requirement ->
                val required = requirement.shapeThunk.force() as? StructValue
                SchemaConditional(
                    requirement.whenPresent,
                    // The fields it then requires (SPEC §4.3).
                    required?.fields.orEmpty().filterValues { it.isRequired }.map { (key, field) ->
                        SchemaField(key, type(field.thunk.force(), seen), field.isRequired, field.docs)
                    },
                )
            },
            annotations = if (annotated) annotationData(shape.annotationBindings) else emptyMap(),
        ),
    )

    /** What describes [shape]'s [field], the first that says anything: a container's own annotations, a scalar's what braces said of it (SPEC §4.4). */
    private fun annotationsAt(shape: KeyedValue, key: String, field: Binding): Array<Map<String, Binding>?> {
        val held = field.thunk.force()
        if (held is KeyedValue) return arrayOf(held.annotations)
        return arrayOf(held.annotationBindings, (shape.fieldAnnotations[key]?.thunk?.force() as? StructValue)?.fields)
    }

    /** The first of [sources] with an annotation that exports, as data; a set past [most] values reflects as none (SPEC §4.4, §12.1). */
    private fun annotationData(vararg sources: Map<String, Binding>?): Map<String, Any?> {
        for (annotations in sources) {
            val data = linkedMapOf<String, Any?>()
            var size = 1L
            for ((name, annotation) in annotations.orEmpty()) {
                val (datum, held) = measuredOf(annotation.thunk.force()) ?: continue
                data[name] = datum
                size += held
            }
            if (data.isNotEmpty()) return if (size > most) emptyMap() else data
        }
        return emptyMap()
    }

    /** [value] as an annotation's data, and how many values it holds, once for each value; null where it reflects as none (SPEC §11). */
    private fun measuredOf(value: Value): Pair<Any?, Long>? {
        if (value in measured) return measured[value]
        return exportedSized(value)?.takeUnless { holdsRefusal(value, refusing) }.also { measured[value] = it }
    }

    /** [named] false describes a definition's own shape, rather than a reference to it. */
    fun type(value: Value, seen: MutableSet<Value>, named: Boolean = true, annotated: Boolean = true): SchemaType {
        if (named) referenceTo(value)?.let { return it }
        val memo = if (annotated) typed else typedBare
        memo[value]?.let { return it }
        if (!seen.add(value)) {
            cuts++
            return SchemaType.Unknown(UnknownNote.CYCLIC)
        }
        val cutsBefore = cuts
        val type = try {
            when (value) {
                // A shape's field with no value yet is what it is kept to (SPEC §3.5).
                is Top -> SchemaType.AnyValue
                is Awaiting -> value.constraint?.let { type(it, seen) } ?: SchemaType.AnyValue
                is TypeValue -> if (value.type == PrimitiveType.FUNCTION) SchemaType.Function else SchemaType.Scalar(value.type)
                is TagTypeValue -> SchemaType.Tag(value.tag)
                is RangeValue -> if (listOfNotNull(value.low, value.high).all { it is NumberValue }) {
                    SchemaType.Range((value.low as NumberValue?)?.exportNumber(), (value.high as NumberValue?)?.exportNumber())
                } else {
                    SchemaType.Unknown(UnknownNote.RANGE)
                }
                is PatternValue ->
                    if (value.isDatum) SchemaType.Literal(value.pattern.source) else SchemaType.Pattern(value.pattern.source)
                is MeasureValue -> SchemaType.Measure(value.name)
                is AxisKeyValue -> SchemaType.Key(value.axis, value.key)
                is AxisKeysValue -> SchemaType.Keys(value.axis)
                // One constraint kept alone, as a contract keeps where it is written, is that constraint.
                is ConjunctionValue -> value.parts.singleOrNull()?.let { type(it, seen) }
                    ?: SchemaType.All(value.parts.map { type(it, seen) })
                is DisjunctionValue -> union(value, seen)
                is NumberValue -> SchemaType.Literal(value.exportNumber())
                is StringValue -> SchemaType.Literal(value.value)
                is BooleanValue -> SchemaType.Literal(value.value)
                is NullValue -> SchemaType.Literal(null)
                is InstantValue -> SchemaType.Literal(value.epochMillis)
                is TaggedValue -> SchemaType.Literal(value.text)
                is QuantityValue -> SchemaType.Quantity(value.number.exportNumber(), value.unit)
                is StructValue -> SchemaType.Struct(shapeOf(value, seen, annotated))
                is SequenceValue -> SchemaType.Sequence(shapeOf(value, seen, annotated))
                is ListValue -> {
                    val items = value.itemThunks.map { type(it.force(), seen) }
                    val tail = value.tailThunk?.let { type(it.force(), seen) }
                    // A list holding a ⊥ item or tail is ⊥ (SPEC §12.1, §12.3).
                    val error = SchemaType.Unknown(UnknownNote.ERROR)
                    if (items.any { it == error } || tail == error) error else SchemaType.ListOf(items, tail)
                }
                is FormulaValue -> SchemaType.Formula
                is FunctionValue -> SchemaType.Function
                is Bottom -> SchemaType.Unknown(UnknownNote.ERROR)
            }
        } finally {
            seen.remove(value)
        }
        // A type a cycle cut short is worked out anew wherever else it is reached, as it may reach further there.
        return interned.of(type).also { if (cuts == cutsBefore) memo[value] = it }
    }
}

/** Equal types as one object: built from parts already interned, two are equal exactly where their parts are the same objects. */
private class InternedTypes {
    private val types = hashMapOf<List<Any?>, SchemaType>()
    private val shapes = hashMapOf<List<Any?>, SchemaShape>()

    fun of(type: SchemaType): SchemaType = types.getOrPut(keyOf(type)) { type }

    fun of(shape: SchemaShape): SchemaShape = shapes.getOrPut(keyOf(shape)) { shape }

    private fun keyOf(type: SchemaType): List<Any?> = when (type) {
        is SchemaType.Struct -> listOf(type::class, Same(type.shape))
        is SchemaType.Sequence -> listOf(type::class, Same(type.shape))
        is SchemaType.ListOf -> listOf(type::class, type.items.map(::Same), Same(type.tail))
        is SchemaType.Union -> listOf(type::class, type.arms.map(::Same), type.defaultIndex)
        is SchemaType.All -> listOf(type::class, type.parts.map(::Same))
        // The rest hold no type: they are equal by what they hold.
        else -> listOf(type)
    }

    private fun keyOf(shape: SchemaShape): List<Any?> = listOf(
        shape.fields.map { listOf(it.name, Same(it.type), it.isRequired, it.docs, it.annotations) },
        shape.keyRules.map { listOf(it.pattern, it.axis, it.isNegated, Same(it.type)) },
        shape.isClosed,
        shape.conditionals.map { conditional ->
            listOf(conditional.whenPresent, conditional.requires.map { listOf(it.name, Same(it.type), it.isRequired, it.docs) })
        },
        shape.annotations,
    )

    /** A part by its identity. */
    private class Same(private val part: Any?) {
        override fun equals(other: Any?): Boolean = other is Same && other.part === part

        override fun hashCode(): Int = System.identityHashCode(part)
    }
}
