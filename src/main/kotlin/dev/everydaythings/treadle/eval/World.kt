package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TagParser
import dev.everydaythings.treadle.Term
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.annotationPath
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.host.ContractPart
import dev.everydaythings.treadle.host.WrittenContract
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.lattice.Written
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.pattern.PatternException
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.tailPath
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Containment
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.FacetStamp
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.identitySet
import java.util.IdentityHashMap

/** What a load decides once and every run of it shares: among it, the host's [tags] (SPEC §8.1). */
internal class World(val tags: Map<String, TagParser> = emptyMap()) : Written {
    /** Where the document writes its edits, whose data no `=` replaces (SPEC §9). */
    val editsWritten = arrayListOf<Span>()

    override fun inEdit(place: Span): Boolean = place.isWritten && editsWritten.any { place.startsWithin(it) }

    /** Each function on a call-graph cycle, by body: every call to one is ⊥ with the load's error (SPEC §7.1). */
    var recursion: Map<Expr, TreadleError> = emptyMap()

    /** None while the axes are read, the host's while units resolve, then every axis, and then the contracts (SPEC §3.6). */
    var declarations: Declarations = Declarations.EMPTY

    /** What each unit name means: each measure's units from where it is declared; none before the axes are read. */
    var units: UnitTable? = null

    /** Literals a `$` contract writes, which declare but do not close (SPEC §10.3), by identity. */
    val contractLiterals: MutableSet<Expr> = identitySet()

    /** Literals a stamp wraps a value in, by identity, each with its facet and the keys it lists, in order (SPEC §3.3, §6.3). */
    val stamps: MutableMap<Expr, FacetStamp> = IdentityHashMap()

    /** Each function the bundle writes, by identity, with the path that declares it, as a message names it. */
    val functionPaths: MutableMap<FunctionLiteral, String> = IdentityHashMap()

    /** The patterns the load compiled, which its runs read. */
    val patterns = PatternCache()

    /** Each fragment's contract for each name, in load order: where a host's answer that fails it is said (SPEC §10.3, §12.2). */
    val contractsWritten = hashMapOf<String, MutableList<WrittenContract>>()

    /** Each definition as the contracts read it, apart from the claims' reading (SPEC §10.3): a contract naming one reflects as it. */
    var contractDefinitions: Map<String, Definition> = emptyMap()

    /** Each definition's value a reference placed where it reads it, met from more than one entry and so written nowhere, by identity, with
     * the definition it read: its provenance, as a struct's names the definition it was written against (SPEC §4.5). */
    val definitionsRead: MutableMap<Value, Definition> = IdentityHashMap()

    /** Where each field a comprehension or a conditional entry gave holds its value: no field written under a literal name (SPEC §3.5). */
    private val generatedValues: MutableSet<Span> = hashSetOf()

    /** Notes [field] as one a generator gave. */
    fun generated(field: Binding) {
        generatedValues.addAll(field.valueSpans)
    }

    /** Whether only generators gave [field], and no entry writes it under a literal name (SPEC §3.5). */
    fun isGenerated(field: Binding): Boolean = field.valueSpans.let { spans -> spans.isNotEmpty() && spans.all { it in generatedValues } }

    /** Each container an oracle's contract holds, with the part that holds it: what a read into it may name (SPEC §10.3). */
    val contractParts: MutableMap<Value, ContractPart> = IdentityHashMap()

    /** The definitions of each literal a read selected a field from, by path: the value holds none; the load sweeps them (SPEC §3.5). */
    val definitionsSelectedFrom = arrayListOf<Pair<String, Definition>>()

    /** Where each fragment writes each root definition, by its path: the text whose faults are that definition's own (SPEC §12.2). */
    var definitionsWritten: Map<String, List<Span>> = emptyMap()

    /** The root's definitions, by name, and its claims as merged so far: where a field's own text is found by its path (SPEC §12.2). */
    var definitions: Map<String, Definition> = emptyMap()
    var claims: () -> Value? = { null }

    /** [error]'s fault as the field at [path] says it, where that field's own text makes it ⊥ by it, read closing no cycle (SPEC §12.2). */
    fun saidAt(path: String, error: TreadleError): TreadleError? {
        fun leadsTo(at: String) = path.startsWith(at) && (path.length == at.length || path[at.length] == '.' || path[at.length] == '[')
        fun found(at: String, thunk: Thunk): TreadleError? {
            if (!leadsTo(at) || thunk.isForcing) return null
            val value = Thunk.comparing { thunk.force() } ?: return null
            if (at == path) return (value as? Bottom)?.error?.takeIf { it.code == error.code && it.terms == error.terms }
            return partsOf(value, at).firstNotNullOfOrNull { (step, part) -> found(step, part) }
        }
        val root = definitions.map { (name, definition) -> definitionPath("", name) to definition.thunk } +
            definitionsSelectedFrom.map { (at, definition) -> at to definition.thunk } +
            (claims() as? StructValue)?.fields.orEmpty().map { (key, field) -> key to field.thunk }
        return root.firstNotNullOfOrNull { (at, thunk) -> found(at, thunk) }
    }

    /** What [value] at [path] holds, each by its path: fields, annotations, definitions, a requirement's body's fields, items, a tail. */
    private fun partsOf(value: Value, path: String): List<Pair<String, Thunk>> {
        fun fields(of: Map<String, Binding>, step: (String) -> String = { pathJoin(path, it) }) =
            of.map { (key, field) -> Pair(step(key), field.thunk) }
        return when (value) {
            // A facet's stamp adds no step to the path of what it stamps (SPEC §6.3).
            is StructValue -> fields(value.fields) { key -> if (value.stamps.any { it.key == key }) path else pathJoin(path, key) } +
                fields(value.annotations) { annotationPath(path, it) } +
                value.definitions.map { (name, definition) -> definitionPath(path, name) to definition.thunk } +
                value.conditionals.flatMap { fields((Thunk.comparing { it.shapeThunk.force() } as? StructValue)?.fields.orEmpty()) }
            is SequenceValue -> fields(value.fields)
            is ListValue -> value.itemThunks.mapIndexed { index, item -> itemPath(path, index) to item } +
                listOfNotNull(value.tailThunk?.let { tailPath(path) to it })
            else -> emptyList()
        }
    }

    override fun byDefinition(path: String, terms: Set<Term>): Boolean {
        val text = definitionsWritten.entries.firstOrNull { (definition, _) ->
            path == definition || path.startsWith("$definition.") || path.startsWith("$definition[")
        }?.value ?: return false
        return terms.isNotEmpty() && terms.all { term -> term.at != null && text.any(term.at::startsWithin) }
    }

    /** The oracles the host handed over at load, which `$name` reads at the load and its runs, and no run answers (SPEC §10.2). */
    var constants: Map<String, Thunk> = emptyMap()

    /** Each fragment the load read, at its place in the load, as the host gave it. */
    var fragments: List<Fragment> = emptyList()

    /** Whether this load's own text writes [span], not another load's or a host's. */
    fun wroteHere(span: Span): Boolean {
        val written = span.placed ?: return false
        return written.placeInLoad?.let(fragments::getOrNull) === written.given
    }

    /** The claims on containment rings, found through what this load's text writes, never a host's unread data (SPEC §3.2, §10.3). */
    val containment = Containment(::wroteHere)
}

/** The patterns a load or a run compiled, keyed by budgets too, as a run's may differ. */
internal class PatternCache {
    private val cache = hashMapOf<Pair<String, Budgets>, Compiled>()

    /** What compiling [source] within [budgets] gave, where this cache holds it. */
    fun compiled(source: String, budgets: Budgets): Compiled? = cache[source to budgets]

    fun compile(source: String, budgets: Budgets): Compiled = cache.getOrPut(source to budgets) {
        try {
            Compiled.Ok(Pattern.compile(source, budgets))
        } catch (refusal: PatternException) {
            Compiled.Refused(refusal)
        }
    }
}

/** What compiling a pattern gave: the pattern, or why it is refused (SPEC §8.2). */
internal sealed interface Compiled {
    class Ok(val pattern: Pattern) : Compiled

    class Refused(val refusal: PatternException) : Compiled
}
