package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.hashOf
import dev.everydaythings.treadle.value.notedAt
import dev.everydaythings.treadle.value.valueText

/** What kind of problem an error reports, by its code in SPEC Appendix C. */
public enum class ErrorCode(
    /** The code as SPEC Appendix C spells it: `type-mismatch`. */
    public val text: String,
    /** A budget's code; one exhausted by evaluation belongs to the load or the run as a whole, and has no place (SPEC §11). */
    public val isBudget: Boolean = false,
    /** An error in a source text itself — a character, a literal, the grammar, an import — which is about no field (SPEC §12.2). */
    internal val inSourceText: Boolean = false,
) {
    UNTERMINATED_STRING("unterminated-string", inSourceText = true),
    BAD_ESCAPE("bad-escape", inSourceText = true),
    BIDI_CONTROL("bidi-control", inSourceText = true),
    UNEXPECTED_CHARACTER("unexpected-character", inSourceText = true),
    SYNTAX("syntax", inSourceText = true),
    RESERVED_NAME("reserved-name", inSourceText = true),
    UNKNOWN_NAME("unknown-name"),
    DUPLICATE_NAME("duplicate-name"),
    RECURSION("recursion"),
    ARITY("arity"),
    REFERENCE_CYCLE("reference-cycle"),
    UNRESOLVED_IMPORT("unresolved-import", inSourceText = true),
    SELF_IMPORT("self-import", inSourceText = true),
    CONFLICT("conflict"),
    FIELD_NOT_ALLOWED("field-not-allowed"),
    MISSING_REQUIRED("missing-required"),
    HOST_FAILURE("host-failure"),
    TYPE_MISMATCH("type-mismatch"),
    OUT_OF_RANGE("out-of-range"),
    PATTERN_MISMATCH("pattern-mismatch"),
    NO_DISJUNCT("no-disjunct"),
    UNDECIDED("undecided"),
    AMBIGUOUS_DEFAULT("ambiguous-default"),
    SEQUENCE_ORDER("sequence-order"),
    UNKNOWN_UNIT("unknown-unit"),
    UNIT_MISMATCH("unit-mismatch"),
    UNKNOWN_AXIS("unknown-axis"),
    BAD_AXIS("bad-axis"),
    CONFLICTING_STAMP("conflicting-stamp"),
    PATTERN_SYNTAX("pattern-syntax", inSourceText = true),
    PATTERN_REFUSED("pattern-refused", inSourceText = true),
    INSTANT_SYNTAX("instant-syntax", inSourceText = true),
    COLOR_SYNTAX("color-syntax", inSourceText = true),
    UNKNOWN_TAG("unknown-tag", inSourceText = true),
    TAG_SYNTAX("tag-syntax", inSourceText = true),
    VOCABULARY_IN_CLAIM("vocabulary-in-claim"),
    BUDGET_STEPS("budget-steps", isBudget = true),
    BUDGET_STRING_LENGTH("budget-string-length", isBudget = true),
    BUDGET_DEPTH("budget-depth", isBudget = true, inSourceText = true),
    BUDGET_FIELDS("budget-fields", isBudget = true),
    BUDGET_PATTERN_STEPS("budget-pattern-steps", isBudget = true),
    BUDGET_PATTERN_PROGRAM("budget-pattern-program", isBudget = true, inSourceText = true),
    BUDGET_NUMBER_BITS("budget-number-bits", isBudget = true),
    SCHEMA_MISMATCH("schema-mismatch"),
    ;

    override fun toString(): String = text

    public companion object {
        /** The code spelled [text], or null. */
        @JvmStatic
        public fun fromText(text: String): ErrorCode? = entries.firstOrNull { it.text == text }
    }
}

/** What a document says is wrong, where it says it: never an exception (SPEC §11, §12.2). */
public class TreadleError private constructor(
    /** Its code in SPEC Appendix C. */
    public val code: ErrorCode,
    /**
     * The field it is about, as a reference writes it: `x.a`, `#recipe.serves`, `x.@label`, `""` for the root; null for an error in a
     * source text, whose fragment names it, and for an exhausted budget, a schema check and what is wrong with a call the host makes
     * (SPEC §12.2).
     */
    public val path: String?,
    private val wording: Lazy<Wording>,
    /** Where it is said; [Span.SYNTHETIC] for an error of the load or the run as a whole. */
    public val span: Span,
    /** The other places it involves, each named by what is there: a conflict's other value, the shape, the demand. */
    public val related: List<Related>,
    /** What disagrees, as it was made: with its code and path, the fault it says (SPEC §12.2). */
    internal val terms: Set<Term>,
    /** Where a definition writes the text it was made reading, in a claim: the definition's own fault where it says the same (SPEC §12.2). */
    internal val definedAt: String? = Thunk.definedPath(),
    /** The body it was made reading, which each round or call reads anew: one fault for all of them where they find it alike (SPEC §12.2). */
    internal val body: Span? = Thunk.bodyRead(),
    /** Made judging a field's value, so led by the field's path where it is said. */
    internal val judgesField: Boolean = false,
    /** The key a closed shape refused, for a disjunction's error to name it (`#circle has no `lable``). */
    internal val refusedKey: String? = null,
    /** For a cycle, the places it runs through: one fault, however a walk enters it (SPEC §3.5, §12.2). */
    internal val loop: Loop? = null,
    /** The field a read found its claim leaves missing: where an edit gives the shape that leaves it, said at the edit (SPEC §3.5, §9). */
    internal val missingField: Binding? = null,
    /** Said by no one: what a ⊥ stands for that another says, or nothing does (SPEC §3.5, §12.2). */
    internal val silent: Boolean = false,
) {
    /** An error with [code] saying [message] at [span], with [related] notes on the other places it involves, about the field being read. */
    @JvmOverloads
    public constructor(code: ErrorCode, message: String, span: Span, related: List<Related> = emptyList()) :
        this(code, aboutFieldRead(code, span), lazyOf(Wording(message)), span, related, termsOf(span, related))

    /** An error whose message [compose] writes when first read, and [hint] after a dash: one a probe makes and drops is never written. */
    internal constructor(code: ErrorCode, span: Span, related: List<Related>, hint: (() -> String?)? = null, compose: () -> String) : this(
        code,
        aboutFieldRead(code, span),
        lazy(LazyThreadSafetyMode.PUBLICATION) { Wording(compose(), hint?.invoke()) },
        span,
        related,
        termsOf(span, related),
    )

    /** A reference cycle running through [loop], said as a walk that entered it at its first step says it (SPEC §3.5). */
    internal constructor(loop: Loop, definedAt: String? = Thunk.definedPath(), body: Span? = Thunk.bodyRead()) : this(
        ErrorCode.REFERENCE_CYCLE,
        loop.path(0),
        lazyOf(Wording(loop.message(0))),
        loop.place(0),
        emptyList(),
        loop.places.mapTo(linkedSetOf(), ::Term),
        definedAt,
        body,
        loop = loop,
    )

    /** What it says. */
    public val message: String get() = wording.value.text

    /** What it says is wrong, without what it says to do or why. */
    internal val what: String get() = wording.value.what

    /** One place an error points to beside its own. */
    public class Related(
        /** What is there: `the other value`, `the shape`. */
        public val message: String,
        /** Where it is. */
        public val span: Span,
    ) {
        override fun equals(other: Any?): Boolean = this === other || other is Related && message == other.message && span == other.span

        override fun hashCode(): Int = 31 * message.hashCode() + span.hashCode()

        override fun toString(): String = "$message ($span)"
    }

    /** The fault it says: its code, its terms and its place, a field's path or a body every round reads; a cycle's or an undecided
     * disjunction's by its terms alone, said at the first of its fields (SPEC §12.2). */
    internal val fault: Fault get() = body?.takeIf { path != null && !placedByTerms }?.let { Fault(code, terms, it) } ?: pathFault

    /** The fault it says at its own path, whatever body it read: what a run, whose calls are its own, asks its load (SPEC §10.4). */
    internal val pathFault: Fault get() = Fault(code, terms, path.takeUnless { placedByTerms })

    /** A cycle and an undecided disjunction are one fault by their terms, said at the first of their fields (SPEC §12.2). */
    private val placedByTerms: Boolean
        get() = (code == ErrorCode.REFERENCE_CYCLE || code == ErrorCode.UNDECIDED) && terms.isNotEmpty()

    /** The field whose text it was made reading, where that is not its own: a definition's read in a claim, or a claim's met into another. */
    internal val readFrom: String? get() = definedAt?.takeIf { it != path && body == null }

    /** Whether it is [made], however placed or copied since. */
    internal fun isCopyOf(made: TreadleError): Boolean = wording === made.wording

    /** This error, said by no one. */
    internal fun silenced(): TreadleError = if (silent) this else copy(silent = true)

    /** This error as a read of the missing [field] holds it: said by no one (SPEC §3.5). */
    internal fun readingMissing(field: Binding): TreadleError = copy(missingField = field, silent = true, body = null)

    /** This error with [values], those that disagree, among its terms (SPEC §12.2). */
    internal fun between(vararg values: Value?): TreadleError = copy(terms = values.filterNotNull().mapTo(LinkedHashSet(terms), Term::of))

    /** This error as the definition whose text it was made reading says it, where that is at [path] (SPEC §12.2). */
    internal fun ownedAt(path: String): TreadleError = if (definedAt == path) about(path) else this

    /** This error, said of the value of whatever field holds it. */
    internal fun judgingField(): TreadleError = if (judgesField) this else copy(judgesField = true)

    internal fun refusing(key: String): TreadleError = copy(refusedKey = key)

    /** This error said at the read at [path] of a claim no field holds: each read's own, whatever body it reads (SPEC §3.5, §12.2). */
    internal fun atRead(path: String): TreadleError = copy(path = path, body = null)

    /** This cycle as a walk entering it at the field [path], written at [place], says it; null where its loop has no such step. */
    internal fun enteredAt(place: Span, path: String): TreadleError? = loop?.from(place, path)?.let { TreadleError(it, definedAt, body) }

    /** This cycle as said at its field [rank] puts first, where that is not the field it is said at. */
    internal fun enteredFirst(rank: (String) -> Int): TreadleError =
        loop?.enteredFirst(rank)?.let { TreadleError(it, definedAt, body) } ?: this

    /** This cycle as said at the field it runs through that is written first in the bundle: its member first in field order (SPEC §3.5). */
    internal fun enteredFirst(): TreadleError = loop?.enteredFirstWritten()?.let { TreadleError(it, definedAt, body) } ?: this

    /** This error led by [lead], what it is said of: `` `math.min`: 3m measures length, and 2s duration ``. */
    internal fun ledBy(lead: String): TreadleError =
        copy(wording = lazy(LazyThreadSafetyMode.PUBLICATION) { wording.value.let { Wording("$lead: ${it.what}", it.hint) } })

    /** This error as the fault of the definition's own text at [path] (SPEC §12.2). */
    internal fun definitionsOwn(path: String): TreadleError = copy(path = path, definedAt = path)

    /** This error about the field at [path], or about none where null. */
    internal fun about(path: String?): TreadleError = if (path == this.path) this else copy(path = path)

    /** This error said of the field at [path], where there is one: about it, and led by it, `pancakes.serves: …`, where it is not the root. */
    internal fun of(path: String?): TreadleError = when {
        path == null -> this
        path.isEmpty() -> about(path)
        else -> ledBy(clipped(path)).about(path)
    }

    /** As it is said: a meet's judging a field led by the field's path. */
    internal fun said(): TreadleError = if (!judgesField || path.isNullOrEmpty()) this else ledBy(clipped(path))

    /** `code: fragment:line:column: message`, the code first; no place where it has none. */
    public fun format(): String = if (span.fragment == null) formatWithoutPlace() else "$code: $span: $message"

    /** `code: message`: [format] without the place, for a reader that shows the place itself, as an editor does. */
    public fun formatWithoutPlace(): String = "$code: $message"

    /** The error with its source line and a caret under it, for a terminal. */
    public fun render(): String = buildString {
        append("error[").append(code).append("]: ").append(message)
        val fragment = span.placed
        if (fragment != null) {
            append("\n  --> ").append(span)
            val position = span.position
            val line = fragment.lineText(position.line)
            if (line.isNotEmpty()) {
                val gutter = position.line.toString()
                val margin = " ".repeat(gutter.length + 1)
                val start = span.start.coerceIn(0, fragment.source.length)
                val lineStart = fragment.lineStart(position.line)
                val before = displayWidth(framedText(fragment.source.substring(lineStart, start)))
                val marked = fragment.source.substring(start, minOf(span.end, lineStart + line.length).coerceAtLeast(start))
                val under = displayWidth(framedText(marked))
                append('\n').append(margin).append('|')
                append('\n').append(gutter).append(" | ").append(framedText(line))
                append('\n').append(margin).append("| ").append(" ".repeat(before)).append("^".repeat(under.coerceAtLeast(1)))
            }
        }
        for (note in related) append("\n  note: ").append(note.message).append(" (").append(note.span).append(')')
    }

    /** This error as the load that read [fragments] says it, each of its places there (SPEC §12.6). */
    internal fun among(fragments: List<Fragment>): TreadleError {
        val placed = span.among(fragments)
        val notes = related.map { note -> note.span.among(fragments).let { if (it === note.span) note else Related(note.message, it) } }
        return if (placed === span && notes.zip(related).all { (note, written) -> note === written }) {
            this
        } else {
            copy(span = placed, related = notes)
        }
    }

    internal fun copy(
        path: String? = this.path,
        wording: Lazy<Wording> = this.wording,
        span: Span = this.span,
        related: List<Related> = this.related,
        judgesField: Boolean = this.judgesField,
        refusedKey: String? = this.refusedKey,
        loop: Loop? = this.loop,
        terms: Set<Term> = this.terms,
        definedAt: String? = this.definedAt,
        body: Span? = this.body,
        missingField: Binding? = this.missingField,
        silent: Boolean = this.silent,
    ): TreadleError =
        TreadleError(code, path, wording, span, related, terms, definedAt, body, judgesField, refusedKey, loop, missingField, silent)

    override fun equals(other: Any?): Boolean = this === other ||
        other is TreadleError && code == other.code && path == other.path && message == other.message && span == other.span &&
        related == other.related

    override fun hashCode(): Int = hashOf(code, path, message, span, related)

    override fun toString(): String = format()
}

/** Where what an error made at [span], noting [related], is about is written. */
private fun termsOf(span: Span, related: List<Related>): Set<Term> =
    related.mapTo(linkedSetOf(span)) { it.span }.filter { it.isWritten }.mapTo(linkedSetOf(), ::Term)

private typealias Related = TreadleError.Related

/** What a fault is about: where it is written, and for a scalar, which reads nothing still being built, what it is (SPEC §12.2). */
internal class Term(val at: Span?, private val value: ScalarValue? = null) {
    private val text: String? by lazy(LazyThreadSafetyMode.NONE) { value?.let(::valueText) }

    override fun equals(other: Any?): Boolean = this === other || other is Term && at == other.at && text == other.text

    override fun hashCode(): Int = 31 * at.hashCode() + text.hashCode()

    override fun toString(): String = listOfNotNull(at?.toString(), text).joinToString("=")

    companion object {
        fun of(value: Value): Term = Term(value.notedAt.takeIf { it.isWritten }, value as? ScalarValue)
    }
}

/** One fault, however often said: its code, its terms, and its place, a field's path or a body every round reads; a cycle by its terms. */
internal data class Fault(val code: ErrorCode, val terms: Set<Term>, val place: Any?)

/** The field an error made now is about: the one being read, if any; none in a source text, nor for a budget exhausted at no place. */
private fun aboutFieldRead(code: ErrorCode, span: Span): String? =
    if (code.inSourceText || code.isBudget && !span.isWritten) null else Thunk.aboutPath()

/** What an error says: [what] is wrong, and after a dash a [hint] of what to do or why, where it has one (CONTRIBUTING). */
internal class Wording(val what: String, val hint: String? = null) {
    val text: String = if (hint == null) what else "$what — $hint"
}

/** Key rules, written at [rules], judging the data a shape's field written at [written] gives one field of a claim (SPEC §4.2). */
internal class Judging private constructor(private val written: Span, private val rules: List<Span>) {
    /** The written data and the rules that judge it. */
    val judged: Pair<Span, List<Span>> get() = written to rules

    /** Whether [other] judges the same written data by the same rules: inside this judging, it judges it again. */
    fun judgesAgain(other: Judging): Boolean = other.judged == judged

    companion object {
        /** How [field]'s data is judged by the rules written at [rules]; null for a field written nowhere, as a host's is. */
        fun of(field: Binding, rules: List<Span>): Judging? =
            (field.places.valueSpan ?: field.span).takeIf { it.isWritten }?.let { Judging(it, rules) }
    }
}

/** A reference cycle's loop: each field it runs through, by its path and place, in the order a walk entered them (SPEC §3.5). */
internal class Loop(private val steps: List<Step>) {
    class Step(val name: String?, val place: Span)

    /** The written places it runs through, which tell one cycle from another however a walk enters it. */
    val places: Set<Span> = steps.map { it.place }.filter { it.isWritten }.toSet()

    /** The paths of the fields it runs through. */
    val paths: Set<String> = steps.mapNotNullTo(hashSetOf()) { it.name }

    /** Whether it runs through definitions alone: entered at the first of them in the bundle, whatever read it first (SPEC §3.5). */
    val inDefinitions: Boolean get() = steps.all { step -> step.name.let { it != null && (it.startsWith("#") || ".#" in it) } }

    /** The path of the field it is said of, entered at step [first]: the first it runs through from there. */
    fun path(first: Int): String? = (steps.drop(first) + steps.take(first)).firstNotNullOfOrNull { it.name } ?: Thunk.buildingPath()

    /** By the paths of the fields from step [first] round, the first closing it. */
    fun message(first: Int): String {
        val names = (steps.drop(first) + steps.take(first)).mapNotNull { it.name }.distinct()
        if (names.isEmpty()) return "this value depends on itself"
        val through = names.drop(1)
        return "${clipped(names.first())}: depends on itself" +
            if (through.isEmpty()) "" else " through " + linksText(through.map(::quoted))
    }

    /** Where it is said, entered at step [first]: that field's place, or for one written in several, the next written step. */
    fun place(first: Int): Span = steps.getOrNull(first)?.place?.takeIf { it.isWritten }
        ?: steps.drop(first + 1).firstOrNull { it.place.isWritten }?.place
        ?: steps.getOrNull(first)?.place
        ?: Span.SYNTHETIC

    /** This loop entered at the step whose field [rank] puts first, where that is before the step it is entered at; else null. */
    fun enteredFirst(rank: (String) -> Int): Loop? {
        fun rankOf(step: Step) = step.name?.let(rank) ?: Int.MAX_VALUE
        val first = steps.indices.minByOrNull { rankOf(steps[it]) } ?: return null
        if (rankOf(steps[first]) >= rankOf(steps[0])) return null
        return Loop(steps.drop(first) + steps.take(first))
    }

    /** This loop entered at the step written first in the bundle, where that is not the step it is entered at; else null. */
    fun enteredFirstWritten(): Loop? {
        val written = steps.indices.filter { steps[it].name != null && steps[it].place.isWritten }
        val first =
            written.minWithOrNull(compareBy({ steps[it].place.fragmentIndex ?: Int.MAX_VALUE }, { steps[it].place.start })) ?: return null
        return if (first == 0) null else Loop(steps.drop(first) + steps.take(first))
    }

    /** This loop entered at the step written at [place], else at the step of the field [path]; null where neither is on it. */
    fun from(place: Span, path: String): Loop? {
        val at = steps.indexOfFirst { it.place == place }.takeIf { it >= 0 }
            ?: steps.indexOfFirst { it.name == path }.takeIf { it >= 0 }
            ?: return null
        val holder = steps[(at + steps.size - 1) % steps.size]
        val first = if (steps[at].name == null && holder.name != null && !holder.place.isWritten) (at + steps.size - 1) % steps.size else at
        return Loop(steps.drop(first) + steps.take(first))
    }
}

/** [errors] in the order of their places: by fragment in load order, then by where in it; those with no place last. */
internal fun inPlaceOrder(errors: List<TreadleError>): List<TreadleError> =
    errors.sortedWith(compareBy({ !it.span.isWritten }, { it.span.fragmentIndex ?: Int.MAX_VALUE }, { it.span.start }))

/** [error] with only the notes that point somewhere else in a fragment. */
private fun placedNotes(error: TreadleError): TreadleError {
    val kept = error.related.filter { note ->
        note.span.isWritten && (note.span.placed !== error.span.placed || note.span.start != error.span.start)
    }
    return if (kept.size == error.related.size) error else error.copy(related = kept)
}

/** The errors a load, a run, a host's question or a parse has said, in the order said: each fault once (SPEC §12.2). */
internal class Errors(
    /** What said errors before these, which these never say again: a run's load, or a host's question's (SPEC §10.4, §12.6). */
    private val parent: Errors? = null,
    /** Whether the parent is asked a fault by its code and terms alone, as a host's question, whose paths are its own, asks (SPEC §12.6). */
    private val byTerms: Boolean = false,
    /** An error's fault as the field at a path says it, where that field's own value is ⊥ by it (SPEC §12.2). */
    private val saidAt: ((String, TreadleError) -> TreadleError?)? = parent?.saidAt,
    /** Whether each error is said, alike or not, as a parse says every malformed entry's (SPEC §12.2). */
    private val each: Boolean = false,
) {
    private val items = arrayListOf<TreadleError>()
    private val faults = hashSetOf<Fault>()
    private val alike = hashMapOf<Pair<ErrorCode, Set<Term>>, Int>()

    val all: List<TreadleError> get() = items

    /** Writes what each says, so a host that reads them spends nothing of the load or run that said them (SPEC §11). */
    fun write() {
        items.forEach { it.message }
    }
    val size: Int get() = items.size

    /** How many times an error was said, each said again included: whether a computation said anything. */
    var said: Int = 0
        private set

    /** Says [error], unless its fault was said here or before: a check made again says nothing new. */
    fun report(error: TreadleError) {
        said++
        if (error.silent) return
        val placed = placed(error)
        if (!each && (saidHere(placed) || saidByAnotherLoad(placed))) return
        add(placed)
    }

    /** Whether the load whose text [error] is written in, another than this one's, said it: a value it handed over holds it (SPEC §12.6). */
    private fun saidByAnotherLoad(error: TreadleError): Boolean {
        val owner = error.span.placed?.said ?: return false
        return owner.load !== load && owner.has(error)
    }

    /** What the load these are said in said: the first of their parents. */
    private val load: Errors = parent?.load ?: this

    /** [error] as the field whose text it was made reading says it, where that field said it or its own value is ⊥ by it; else as it is:
     * a fault of a field's own text is that field's, whatever reads it (SPEC §12.2). */
    private fun placed(error: TreadleError): TreadleError {
        val origin = error.readFrom ?: return if (error.loop?.inDefinitions == true) error.enteredFirst() else error
        val there = error.definitionsOwn(origin)
        if (saidHere(there)) return there
        val own = saidAt?.invoke(origin, error) ?: return error
        return if (own.loop == null) own.about(origin) else own.enteredFirst()
    }

    fun report(code: ErrorCode, span: Span, message: String, related: List<TreadleError.Related> = emptyList()) {
        report(TreadleError(code, message, span, related))
    }

    /** Says each of a parse's errors: every malformed entry reports its own error, alike or not (SPEC §12.2). */
    fun reportEach(parsed: List<TreadleError>) {
        parsed.forEach(::add)
    }

    /** Whether [error]'s fault was said, here or before. */
    fun has(error: TreadleError): Boolean = saidHere(placed(error))

    private fun saidHere(error: TreadleError): Boolean = error.fault in faults || parent?.said(error, byTerms) == true

    /** Whether these or their parents said [error] at its path, or [byTerms], by its code and terms alone. */
    private fun said(error: TreadleError, byTerms: Boolean): Boolean =
        (if (byTerms) (error.code to error.terms) in alike else error.pathFault in faults) || parent?.said(error, byTerms) == true

    private fun add(error: TreadleError) {
        faults += error.fault
        faults += error.pathFault
        alike.merge(error.code to error.terms, 1, Int::plus)
        items += placedNotes(error.said())
    }

    /** Forgets what was said since there were [size] errors, for a read that starts again. */
    fun truncate(size: Int) {
        if (size >= items.size) return
        val dropped = items.subList(size, items.size)
        for (error in dropped) {
            faults -= error.fault
            faults -= error.pathFault
            alike.computeIfPresent(error.code to error.terms) { _, count -> (count - 1).takeIf { it > 0 } }
        }
        dropped.clear()
    }

    override fun toString(): String = items.joinToString("\n") { it.format() }
}
