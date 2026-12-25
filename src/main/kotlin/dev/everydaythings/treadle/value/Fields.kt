package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Judging
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.pathJoin
import java.util.IdentityHashMap

/** A field of a struct or a sequence: its value, whether a shape still demands one, its doc comments and its place. */
public class Binding internal constructor(
    internal val thunk: Thunk,
    /** Still demanded: a shape asks for it and nothing has answered. */
    public val isRequired: Boolean = false,
    /** Its `///` comments. */
    public val docs: List<String> = emptyList(),
    /** Every contribution was braces holding only annotations (SPEC §4.4). */
    internal val annotationsOnly: Boolean = false,
    internal val admission: Admission = Admission.Open,
    /** In a claim, a field no claim fills: only its shapes wrote it, a value one gives included (SPEC §4.3). */
    public val isUnfilled: Boolean = false,
    /** A definition's field, read again in each container it is met into (SPEC §3.5). */
    internal val readInContainer: ContainerReader? = null,
    /** A `_` declaring what its shapes declare of what is said of it: braces a shape writes for it, and the definitions it is written
     * against (SPEC §4.4). */
    internal val declares: Thunk? = null,
    /** Every contribution to it was a malformed entry's, so it is ⊥ with its error said already (SPEC §12.2). */
    internal val isWrittenOnlyByMalformedEntries: Boolean = false,
    /** Written by a malformed entry, which binds only where no well-formed entry of its literal writes its name (SPEC §12.2). */
    internal val writtenByMalformedEntry: Boolean = false,
    /** Where it and its parts are written. */
    internal val places: FieldPlaces = FieldPlaces(),
    /** Its operands in order, the terms its literals write and the values handed to it, given the field they are operands of. */
    operands: ((Binding) -> List<Operand>)? = null,
) {
    /** Its operands in order: what its value is the meet of, from the last edit on (SPEC §3.3, §9). */
    internal val operands: List<Operand> = operands?.invoke(this) ?: listOf(Operand(thunk, this, Operand.Kind.HANDED))

    /** Its value, read on first use. */
    public val value: Value get() = forced(thunk)

    /** Where it is written. */
    public val span: Span get() = places.span

    /** The last edit among its operands, which replaces what comes before it (SPEC §9). */
    internal val lastEdit: Binding? get() = operands.lastOrNull { it.isEdit }?.entry

    /** Where each fragment wrote it, at its key, where the load says the field's own errors, in load order (SPEC §2.7, §12.2). */
    public val writtenSpans: List<Span>
        get() = eachFragment(
            entriesOf(operands).mapNotNull {
                (it.places.keySpan ?: it.span).takeIf(Span::isWritten)
            },
        ) { first, _ -> first }
            .sortedBy { it.fragmentIndex }

    /** Where each fragment wrote its value, in load order. */
    internal val valueSpans: List<Span> get() = valueSpansOf(operands).sortedBy { it.fragmentIndex }

    /** Where the claims among its operands write it, first to last; none where only shapes do (SPEC §12.2). */
    internal val claimedAt: List<Span>
        get() = operands.filter { it.kind != Operand.Kind.TEMPLATE && it !is RuleOperand }.map { it.entry.span }.filter { it.isWritten }

    internal fun copy(
        thunk: Thunk = this.thunk,
        isRequired: Boolean = this.isRequired,
        docs: List<String> = this.docs,
        annotationsOnly: Boolean = this.annotationsOnly,
        admission: Admission = this.admission,
        isUnfilled: Boolean = this.isUnfilled,
        readInContainer: ContainerReader? = this.readInContainer,
        declares: Thunk? = this.declares,
        isWrittenOnlyByMalformedEntries: Boolean = this.isWrittenOnlyByMalformedEntries,
        writtenByMalformedEntry: Boolean = this.writtenByMalformedEntry,
        places: FieldPlaces = this.places,
        /** Its operands, which stay where its value does: a field given another value is that value, handed over. */
        operands: List<Operand>? = this.operands.takeIf { thunk === this.thunk },
    ): Binding = Binding(
        thunk, isRequired, docs, annotationsOnly, admission, isUnfilled, readInContainer, declares, isWrittenOnlyByMalformedEntries,
        writtenByMalformedEntry, places, operands?.let { { _ -> it } },
    )

    override fun toString(): String = thunk.shown
}

/** One operand of a field's chain: a term the [entry] writes, or a value handed to the field (SPEC §3.3, §9). */
internal open class Operand(
    val thunk: Thunk,
    /** The entry that writes it, at whose places what it brings is said. */
    val entry: Binding,
    val kind: Kind,
    /** How it is read in a container it lands in, where that is not where it is written (SPEC §3.5). */
    val reader: ContainerReader? = null,
    /** Where its term is written. */
    val span: Span = entry.places.valueSpan ?: entry.span,
    /** Whether a shape's term reads a field bound where it lands: then it computes data, ⊥ too (SPEC §9); null where it reads none. */
    val readsFields: Lazy<Boolean>? = null,
    /** The role it is written in, vocabulary for a term naming only definitions, the shapes the field is written against (SPEC §3.3, §9);
     * null where its value says. */
    val writtenRole: Role? = null,
    /** A term of an `=` entry the chain's own text writes, which replaces what is before it (SPEC §9). */
    val isEdit: Boolean = false,
    /** What the field's key rules judged: the shapes they give order its keys first (SPEC §3.7). */
    val ruled: Boolean = false,
    /** The literal it is written in, where that may write its name more than once: its entries there meet in no order (SPEC §2.2). */
    val contribution: Contribution? = null,
) {
    /** The role it is written in: what an edit after it keeps of it (SPEC §3.2, §9). */
    val role: Role get() = writtenRole ?: thunk.force().role

    enum class Kind {
        /** A literal the chain's own text writes, whose entries are its fields' operands. */
        WRITTEN,

        /** A value that came by a name, a call, a ternary, an arm or the host: what it holds is never an edit (SPEC §9). */
        HANDED,

        /** A shape's field, the [entry], read in the field it lands in: what it constrains is its own operands' (SPEC §3.5, §9). */
        TEMPLATE,
    }

    /** This operand read in [container], where it is read where it lands; else itself. */
    fun readIn(container: Map<String, Thunk>): Operand {
        val read = reader?.takeUnless { it.readsAsWritten } ?: return this
        return relocated(Thunk.lazy(span = thunk.span) { read(container) })
    }

    protected open fun relocated(read: Thunk): Operand =
        Operand(read, entry, kind, null, span, readsFields, writtenRole, isEdit, ruled, contribution)

    /** This operand written as [contribution] says. */
    open fun contributed(contribution: Contribution): Operand =
        Operand(thunk, entry, kind, reader, span, readsFields, writtenRole, isEdit, ruled, contribution)

    /** This operand, an edit beside another of its field in one literal, replacing nothing: [refused] (SPEC §2.2, §9). */
    fun refusedEdit(refused: Bottom): Operand =
        Operand(Thunk.of(refused), entry, kind, null, span, null, writtenRole, isEdit = false, ruled = ruled, contribution = contribution)
}

/** One entry of a name in a literal that may write it more than once: the literal's entries of one name meet in no order (SPEC §2.2, §9). */
internal class Contribution(val literal: LiteralOfName, val entry: Any) {
    /** What this entry writes at [key], in the literal of every entry of that name its literal's entries of this name write. */
    fun within(key: String): Contribution = Contribution(literal.within(key), entry)
}

/** The entries of one name in one literal, whichever block of the literal writes them; and so on down (SPEC §2.2). */
internal class LiteralOfName {
    private val named = HashMap<String, LiteralOfName>()

    fun within(key: String): LiteralOfName = named.getOrPut(key) { LiteralOfName() }
}

/** A key rule's shape claiming the field, judging its data only where [dataOnly] (SPEC §4.2). */
internal class RuleOperand(
    shape: Thunk,
    entry: Binding,
    val rule: KeyRule,
    /** Judged only where the field holds a value: a slot only shapes wrote is left as it is. */
    val dataOnly: Boolean,
    reader: ContainerReader?,
    /** The one judging of the field the rules of one meet make, apart from any other's (SPEC §4.2, §12.2). */
    val judging: Judging?,
    /** The operands of the field the rule judges, whose value it judges as that field's; one list for the rules of one meet. */
    val judged: List<Operand>,
) : Operand(shape, entry, Kind.HANDED, reader, rule.span, writtenRole = Role.VOCABULARY) {
    override fun relocated(read: Thunk): Operand = RuleOperand(read, entry, rule, dataOnly, null, judging, judged)

    override fun contributed(contribution: Contribution): Operand = this

    /** This rule judging [operands] instead. */
    fun judging(operands: List<Operand>): RuleOperand = RuleOperand(thunk, entry, rule, dataOnly, reader, judging, operands)

    /** This rule's shape as a term of the field's chain, where a claim holds the field (SPEC §4.2). */
    fun asShape(): Operand = Operand(thunk, entry, Kind.HANDED, reader, span, writtenRole = Role.VOCABULARY, ruled = true)
}

/** These operands each mapped by [transform], what each key rule judges mapped alike, one list for the rules of one meet. */
internal fun List<Operand>.mapOperands(transform: (Operand) -> Operand): List<Operand> {
    val mapped = IdentityHashMap<Operand, Operand>()
    val lists = IdentityHashMap<List<Operand>, List<Operand>>()
    fun of(operand: Operand): Operand = mapped[operand] ?: transform(operand).let { moved ->
        if (moved is RuleOperand) moved.judging(lists.getOrPut(moved.judged) { moved.judged.map(::of) }) else moved
    }.also { mapped[operand] = it }
    return map(::of)
}

/** The role [operands] are written in together, null where one's is known only by its value (SPEC §3.2). */
internal fun writtenRoleOf(operands: List<Operand>): Role? = operands.map { it.writtenRole ?: return null }.reduce(Role::meet)

/** These operands read in [container], where each is read where it lands. */
internal fun List<Operand>.readIn(container: Map<String, Thunk>): List<Operand> = mapOperands { it.readIn(container) }

/** The entries [operands] are written in, each once, in order. */
private fun entriesOf(operands: List<Operand>): List<Binding> = operands.map { it.entry }.distinct()

/** Where each fragment writes the values of [operands], one span for each fragment, as long as all its operands there. */
internal fun valueSpansOf(operands: List<Operand>): List<Span> =
    eachFragment(entriesOf(operands).mapNotNull { (it.places.valueSpan ?: it.span).takeIf(Span::isWritten) }, Span::through)

/** [spans] as one span for each fragment, in the order fragments first appear, a fragment's made one by [merge]. */
private fun eachFragment(spans: List<Span>, merge: (Span, Span) -> Span): List<Span> {
    val byFragment = LinkedHashMap<Any?, Span>()
    for (span in spans) byFragment[span.placed] = byFragment[span.placed]?.let { merge(it, span) } ?: span
    return byFragment.values.toList()
}

/** Where a field is written, and what of it, which its errors point at (SPEC §12.2). */
internal class FieldPlaces(
    val span: Span = Span.SYNTHETIC,
    /** Where its value is written, which an error the field's meet makes points at. */
    val valueSpan: Span? = null,
    /** Where its key is written, which the field's own errors are said at (SPEC §2.7, §12.2). */
    val keySpan: Span? = null,
)

/** The keys of [fields] their shapes declare, a claim's field none admits aside (SPEC §4.2). */
internal fun declaredIn(fields: Map<String, Binding>): Set<String> =
    if (fields.values.none { it.refusal != null }) fields.keys else fields.filterValues { it.refusal == null }.keys

/** Where no shape admitted this field of a claim by the load's end, a malformed entry's aside: ⊥, its container's fault (SPEC §12.2). */
internal val Binding.refusal: Admission.Pending? get() = (admission as? Admission.Pending)?.takeUnless { isWrittenOnlyByMalformedEntries }

/** This field, at a facet's [stamp] key or not, as [container] at [path] reads it, where it is read again in each container; its text's own
 * faults are its own (SPEC §3.5). */
internal fun Binding.readIn(container: Map<String, Thunk>, key: String, path: String? = null, stamp: Boolean = false): Binding {
    val reader = readInContainer?.takeUnless { it.readsAsWritten } ?: return this

    // A facet's stamp adds no step to the path of what it stamps (SPEC §6.3).
    fun step(at: String) = if (stamp) at else pathJoin(at, key)
    val name = path?.let(::step) ?: thunk.name ?: key
    val written = Thunk.definedPath()?.let(::step) ?: thunk.name
    return copy(
        thunk = Thunk.lazy(name = name, span = thunk.span, definedAt = written) {
            reader(container)
        },
        operands = operands.readIn(container),
    )
}

/** What a shape writes, read in a container it is met into, whose fields are those given (SPEC §3.5). */
internal fun interface ContainerReader {
    operator fun invoke(container: Map<String, Thunk>): Value

    /** Whether it now reads what was written, a claim's field whose place is built: one value wherever it is met (SPEC §3.5). */
    val readsAsWritten: Boolean get() = false
}

/** `?name: { … }`: a shape that applies when the field [whenPresent] holds an answer (SPEC §4.3). */
public class ConditionalRequirement internal constructor(
    public val whenPresent: String,
    internal val shapeThunk: Thunk,
    public val span: Span,
    internal val readInContainer: ContainerReader? = null,
) {
    /** What applies while [whenPresent] holds an answer: what it demands and what it constrains. */
    public val shape: Value get() = forced(shapeThunk)

    /** The shape as it applies in the container whose fields are [container]: a malformed entry in it demands nothing (SPEC §12.2). */
    internal fun shapeIn(container: Map<String, Thunk>): Value {
        val shape = readInContainer?.invoke(container) ?: shapeThunk.force()
        return if (shape is StructValue) shape.copy(fields = shape.fields.filterValues { !it.isWrittenOnlyByMalformedEntries }) else shape
    }

    /** The fields this rule requires that [declared] lacks. */
    internal fun undeclaredBy(declared: Set<String>): List<String> =
        (shapeThunk.force() as? StructValue)?.fields?.keys?.filter { it !in declared }.orEmpty()

    /** Whether it names and requires only [declared] fields, so arms where its subject is present; else it is ⊥ (SPEC §4.3). */
    internal fun holdsIn(declared: Set<String>): Boolean = whenPresent in declared && undeclaredBy(declared).isEmpty()

    override fun equals(other: Any?): Boolean =
        this === other || other is ConditionalRequirement && whenPresent == other.whenPresent && shapeThunk == other.shapeThunk &&
            span == other.span && readInContainer == other.readInContainer

    override fun hashCode(): Int = hashOf(whenPresent, shapeThunk, span, readInContainer)

    override fun toString(): String = "?$whenPresent: " + shapeThunk.shown
}
