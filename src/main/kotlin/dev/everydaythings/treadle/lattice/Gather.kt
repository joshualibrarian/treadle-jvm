package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Judging
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.annotationPath
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.tailPath
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Contribution
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.FieldPlaces
import dev.everydaythings.treadle.value.KeyPredicate
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.LiteralOfName
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.PendingGenerator
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.RuleOperand
import dev.everydaythings.treadle.value.SequencePart
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.annotationBindings
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.claimsSay
import dev.everydaythings.treadle.value.closedBy
import dev.everydaythings.treadle.value.declares
import dev.everydaythings.treadle.value.following
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.notedAt
import dev.everydaythings.treadle.value.pendingOf
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.refusingShapeAt
import dev.everydaythings.treadle.value.saidByClaim
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.writtenOf
import dev.everydaythings.treadle.value.writtenRoleOf

/** A container a gather meets, in chain order: its value, whether it was handed over, each of its fields one operand, and whether key
 * rules judged it, the shapes they give ordering its keys first (SPEC §3.3, §3.7, §9). */
internal class Gathered(
    val value: Value,
    val handed: Boolean = false,
    val ruled: Boolean = false,
    /** The entry of its field it is written in, among the entries of that name in one literal (SPEC §2.2). */
    val contribution: Contribution? = null,
)

/** A field naming a key a gather makes, at its [order] in the chain: a container's, or what a generator gave, whose operands it splices. */
internal class Naming(val field: Binding, val order: Order, val generated: Boolean = false, val handed: Boolean = false)

/** Where an operand is in its gather's chain: its container's place, then its place among what that container writes. */
internal data class Order(val term: Int, val within: Int) : Comparable<Order> {
    override fun compareTo(other: Order): Int = if (term != other.term) term.compareTo(other.term) else within.compareTo(other.within)
}

/** What a gather's operands give each key of the container it makes, those its generators give among them (SPEC §3.3, §4.2, §9). */
internal interface Joining {
    /** The field [key] comes to with [generated] in its chain at their order, judged by [rules] too. */
    fun field(key: String, generated: List<Naming>, rules: List<KeyRule> = emptyList()): Binding
}

/** Containers of one kind met in one pass, in chain order: each key's operands those of every container naming it, and the key rules that
 * claim it; what describes, admits and decides them unioned; a claim's fields its shapes' first (SPEC §3.3, §3.7, §4.2, §9). */
internal class Gather(private val meet: Meet) {
    private val budget: Budget get() = meet.budget

    /** [terms], containers of one kind, met in one pass; a value met with itself is itself, and one alone is itself; shapes composed are
     * one value wherever they are [shared], where they are not a claim's own (SPEC §3.2, §3.3). */
    fun of(terms: List<Gathered>, shared: Boolean = true): Value {
        val seen = identitySet<Value>()
        val distinct = terms.filter { seen.add(it.value) }
        distinct.singleOrNull()?.let { return it.value }
        return budget.nested({ budget.bottom() }) { if (distinct.first().value is ListValue) listed(distinct) else made(distinct, shared) }
    }

    /** [value] as a value handed over: each field it holds one operand, never an edit (SPEC §9). */
    fun handed(value: Value): Value = if (value.role == Role.CLAIM &&
        value is KeyedValue
    ) {
        made(listOf(Gathered(value, handed = true)), shared = false)
    } else {
        value
    }

    /** Lists met item by item in one pass, a written list being a tuple: each position one chain of each list's item there, a tail standing
     * for each position past its last item, and the tails one chain (SPEC §2.4, §3.3). */
    private fun listed(terms: List<Gathered>): Value {
        val lists = terms.map { it.value as ListValue }
        val length = lists.maxOf { it.itemThunks.size }
        // Lengths may differ only where the shorter list has a tail; the longer's fills nothing (SPEC §3.3).
        lists.firstOrNull { it.itemThunks.size < length && it.tailThunk == null }?.let { short ->
            val long = lists.first { it.itemThunks.size == length }
            val (left, right) = if (lists.indexOf(short) < lists.indexOf(long)) short to long else long to short
            return meet.differ(ErrorCode.CONFLICT, left, right, hint = meet.editHint(left, right)) {
                "${valueText(right)} and ${valueText(left)} differ in length"
            }
        }
        val place = Thunk.buildingPath()
        val defined = Thunk.definedPath()
        // Each list's items are written in one entry of their own, and a handed list's are values handed over (SPEC §9).
        val entries = lists.map { Binding(Thunk.of(it), places = FieldPlaces(span = it.span, valueSpan = it.span)) }
        fun chain(of: Iterable<Int>, at: (ListValue) -> Thunk?): List<Operand> = of.map { index ->
            val item = checkNotNull(at(lists[index]))
            Operand(item, entries[index], if (terms[index].handed) Operand.Kind.HANDED else Operand.Kind.WRITTEN, span = item.span)
        }
        // The tails meet as one, and a list whose tail is ⊥ is ⊥ as its tail is (SPEC §2.4, §12.2).
        val tails = lists.indices.filter { lists[it].tailThunk != null }
        val tailsMet = if (tails.size <
            2
        ) {
            null
        } else {
            fieldThunk(chain(tails) { it.tailThunk }, place?.let(::tailPath), defined?.let(::tailPath))
        }
        tailsMet?.let { (meet.readToCompare(it) as? Bottom)?.let { bottom -> return bottom } }
        val items = (0 until length).map { index ->
            fieldThunk(
                chain(lists.indices) {
                    it.itemThunks.getOrNull(index) ?: it.tailThunk
                },
                place?.let { itemPath(it, index) },
                defined?.let { itemPath(it, index) },
            )
        }
        // A list without a tail fixes the meet's length: `[] & [...#step]` is the empty list (SPEC §2.4).
        val tail = if (tails.size < lists.size) null else tailsMet ?: lists[tails.single()].tailThunk
        return ListValue(
            items,
            tail,
            Span.SYNTHETIC,
            lists.map {
                it.role
            }.reduce(Role::meet),
            lists.firstNotNullOfOrNull { it.notedAt.takeIf(Span::isWritten) },
        )
    }

    /** How a literal's own fields join what its generators give: in the order its entries are written (SPEC §3.3, §9). */
    fun literal(fields: Map<String, Binding>, role: Role): Joining = Gathering(listOf(Term(fields, role, spliced = true)), role)

    /** What a literal [said] of itself, held to what it [declared]: one annotation's two entries meet (SPEC §2.2, §4.4). */
    fun heldTo(said: Map<String, Binding>, declared: Map<String, Binding>): Map<String, Binding> =
        heldToDeclarations(said, declared, claimOnLeft = false)

    /** Two entries of [key] in one literal as one field, in [role]: contributions, met in no order (SPEC §2.2). */
    fun joined(key: String, earlier: Binding, later: Binding, role: Role): Binding =
        Gathering(listOf(earlier, later).map { Term(mapOf(key to it), role, spliced = true) }, role).field(key, emptyList())

    private fun made(terms: List<Gathered>, shared: Boolean): Value {
        val role = if (terms.any { it.value.role == Role.CLAIM }) Role.CLAIM else Role.VOCABULARY
        val values = terms.map { it.value as KeyedValue }
        val memoized = role == Role.VOCABULARY && shared && !meet.context.byItself
        absorbing(terms)?.let { return it }
        // Shapes composed are one value however often, and however grouped, a fold reaches them again, its keys in this order (SPEC §3.2, §3.7).
        if (memoized) meet.memory.folded(values, meet.context.probing)?.let { return inOrderOf(terms, it) }
        val gathering = Gathering(terms.map { termOf(it, role, alone = terms.size == 1) }, role)
        val made = meet.composing(Rule.of(role, role)) { gathering.made(values) }
        if (memoized) meet.memory.folded(values, meet.context.probing, made) else meet.memory.made(made, values)
        return made
    }

    /** The claim of [terms] made of every shape the others are made of: `(x & b) & b` is `x & b`, outside an edit (SPEC §3.3). */
    private fun absorbing(terms: List<Gathered>): Value? {
        if (meet.context.edit != null || terms.size < 2) return null
        val claim = terms.singleOrNull { it.value.role == Role.CLAIM }?.value ?: return null
        val made = meet.memory.madeOf(claim).takeIf { it.singleOrNull() !== claim } ?: return null
        return claim.takeIf {
            terms.all { term -> term.value === claim || meet.memory.madeOf(term.value).all { shape -> made.any { it === shape } } }
        }
    }

    /** [composed], shapes [terms] compose, with its fields in the order the terms name them: the same fields, however ordered (SPEC §3.7). */
    private fun inOrderOf(terms: List<Gathered>, composed: Value): Value {
        val struct = composed as? StructValue ?: return composed
        if (settlingOf(struct.fields) != null) return composed
        val named = terms.flatMap { writtenOf((it.value as KeyedValue).fields).entries }
        val keys = (named.filter { !it.value.annotationsOnly }.map { it.key } + named.map { it.key }).distinct()
        if (keys == struct.fields.keys.toList() || keys.size != struct.fields.size) return composed
        return struct.copy(fields = keys.associateWithTo(LinkedHashMap()) { struct.fields.getValue(it) })
    }

    /** [gathered] as a term of a gather whose role is [role]: a shape met into a claim settles first, its generators run once (SPEC §7.3); a
     * claim handed over gives what it generates as built, deciding it where it is written where it settles [alone] (SPEC §3.5, §9). */
    private fun termOf(gathered: Gathered, role: Role, alone: Boolean): Term {
        val value = gathered.value as KeyedValue
        val settled = value.role == Role.VOCABULARY && role == Role.CLAIM
        val handed = gathered.handed && value.role == Role.CLAIM
        val decidesIn = settlingOf(value.fields)?.takeIf { handed && alone }
        return Term(
            fields = if (settled) LinkedHashMap(value.fields) else writtenOf(value.fields),
            role = value.role,
            handed = handed,
            keyRules = value.keyRules + settlingOf(value.fields)?.producedRules.orEmpty(),
            value = value,
            ruled = gathered.ruled,
            contribution = gathered.contribution,
            pending = if (settled) {
                emptyList()
            } else {
                pendingOf(value.fields).map {
                    it.copy(handed = it.handed || handed, decidesIn = decidesIn)
                }
            },
        )
    }

    /** One operand of a gather: its fields, its role, how its fields join, the key rules it carries, its value, and its generators. */
    private class Term(
        val fields: Map<String, Binding>,
        val role: Role,
        /** Its fields' operands are the chain's own text, a shape's too: a literal's, joined with what its generators give. */
        val spliced: Boolean = false,
        val handed: Boolean = false,
        val keyRules: List<KeyRule> = emptyList(),
        val value: KeyedValue? = null,
        val ruled: Boolean = false,
        val pending: List<PendingGenerator> = emptyList(),
        val contribution: Contribution? = null,
    ) {
        val closed: Boolean get() = value?.isClosed == true

        /** Whether it is a shape that names [key], its [field], or a claim one of whose shapes does (SPEC §4.2). */
        fun names(key: String, field: Binding): Boolean =
            if (role == Role.VOCABULARY) !field.annotationsOnly else (value as? StructValue)?.shapeKeys?.contains(key) == true
    }

    /** One gather of [terms] into a container whose role is [role]. */
    private inner class Gathering(private val terms: List<Term>, private val role: Role) : Joining {
        /** Each key's fields, in the order first named. */
        private val naming = LinkedHashMap<String, MutableList<Naming>>()

        /** Keys named by more than braces of annotations, in the order first so named: these place a field (SPEC §3.7, §4.4). */
        private val placed = linkedSetOf<String>()

        /** Each key rule the terms carry, once, with the first term that carries it; a rule the replacement holds is its own,
         * though a shape beneath the edit holds it too (SPEC §9). */
        private val rules: List<Pair<KeyRule, Int>> = LinkedHashMap<KeyRule, Pair<KeyRule, Int>>().apply {
            terms.forEachIndexed { index, term ->
                for (rule in term.keyRules) {
                    val written = rule.origin ?: rule
                    val known = get(written)
                    if (known == null || (known.first.origin != null && rule.origin == null)) put(written, rule to index)
                }
            }
        }.values.toList()

        private val closed = terms.any { it.closed }

        init {
            for ((index, term) in terms.withIndex()) {
                for ((within, entry) in term.fields.entries.withIndex()) {
                    naming.getOrPut(entry.key) { arrayListOf() } += Naming(entry.value, Order(index, 2 * within), handed = term.handed)
                    if (!entry.value.annotationsOnly) placed += entry.key
                }
            }
        }

        override fun field(key: String, generated: List<Naming>, rules: List<KeyRule>): Binding {
            val all = (naming[key].orEmpty() + generated).sortedBy { it.order }
            return fieldOf(key, all, rules, admission(key, all))
        }

        fun made(values: List<KeyedValue>): Value {
            for ((index, term) in terms.withIndex()) {
                if (term.fields.isEmpty()) continue
                if (!budget.readingAt(values[index].span) { budget.step(term.fields.size.toLong()) }) return budget.bottom()
            }
            val admissions = naming.mapValues { (key, fields) -> admission(key, fields) }
            // A probe refuses what a claim states at once; never a malformed entry's field, nor an empty slot (SPEC §3.3, §3.4, §12.2).
            if (meet.context.probing) refusals(admissions).firstOrNull()?.let { return it }
            return if (values.first() is SequenceValue) sequence(values, admissions) else struct(values, admissions)
        }

        /** What a closed shape refuses of a claim's fields: each a ⊥, but a malformed entry's or an empty slot (SPEC §4.2, §12.2). */
        private fun refusals(admissions: Map<String, Admission>): List<Bottom> = admissions.mapNotNull { (key, admitted) ->
            val refusal = admitted as? Admission.Pending ?: return@mapNotNull null
            val field = naming.getValue(key).firstOrNull { naming ->
                terms[naming.order.term].role == Role.CLAIM && !naming.field.isWrittenOnlyByMalformedEntries && !isEmptySlot(naming.field)
            }?.field ?: return@mapNotNull null
            Bottom(refusal.refusing(key, field))
        }

        private fun struct(values: List<KeyedValue>, admissions: Map<String, Admission>): Value {
            val structs = values.map { it as StructValue }
            val stamps = structs.flatMap { it.stamps }.distinct()
            val keyRules = rules.map { it.first }
            val shapeKeys = if (role == Role.CLAIM) shapeKeys() else emptyList()
            // A listed facet's keys, placed by its stamps or a key rule `(~f)`, follow what the shapes name, in the facet's order (SPEC §3.3).
            val facetKeys = if (role == Role.CLAIM) {
                (
                    stamps.mapNotNull { it.order } +
                        keyRules.mapNotNull { ((it.predicate as? KeyPredicate.AxisKeys)?.axis as? Axis.Facet)?.keys }
                    ).flatten()
            } else {
                emptyList()
            }
            val written = placed + naming.keys
            val fields = LinkedHashMap<String, Binding>(naming.size)
            for (key in (shapeKeys + facetKeys).filter { it in written } + written) {
                if (key !in fields) fields[key] = fieldOf(key, naming.getValue(key), emptyList(), admissions.getValue(key))
            }
            val path = structs.firstNotNullOfOrNull { it.path }.takeIf { role == Role.CLAIM }
            val definitions = structs.fold(emptyMap<String, Definition>()) { met, struct -> definitionsMet(met, struct.definitions) }
            val conditionals = structs.flatMap { it.conditionals }.distinct()
            val declares = declarations(values)
            return StructValue(
                fields = meet.settler.fieldsOf(
                    UnsettledFields(
                        fields,
                        pending(),
                        this,
                        role,
                        conditionals = if (role == Role.CLAIM) conditionals else emptyList(),
                        path = path,
                        definitions = definitions,
                        stampKeys = stamps.mapTo(hashSetOf()) { it.key },
                    ),
                ),
                keyRules = keyRules,
                isClosed = closed,
                annotations = ownAnnotations(values, declares),
                fieldAnnotations = fieldAnnotations(values, fields),
                conditionals = conditionals,
                provenance = structs.fold(emptyList()) { union, struct -> unionProvenance(union, struct.provenance) },
                span = spanOf(values),
                role = role,
                definitions = definitions,
                isWrittenEmpty = structs.any { it.isWrittenEmpty },
                shapeKeys = shapeKeys,
                stamps = stamps,
                closedByShape = closedBy(values),
                path = path,
                madeAt = madeAt(values),
                saidByClaim = saidByClaim(values),
                declares = declares,
            )
        }

        private fun sequence(values: List<KeyedValue>, admissions: Map<String, Admission>): Value {
            val sequences = values.map { it as SequenceValue }
            val pending = pending()
            val met = naming.mapValuesTo(LinkedHashMap(naming.size)) { (key, fields) ->
                fieldOf(key, fields, emptyList(), admissions.getValue(key))
            }
            val claimed = naming.filterValues { fields -> fields.any { terms[it.order.term].role == Role.CLAIM } }.keys
            // What shapes alone write holds no entry where what they come to holds no value (SPEC §3.7).
            val parts = terms.flatMap { term -> partsOf(term) { key, field -> if (key in claimed) field else met.getValue(key) } }
            var orders = sequences.flatMap(::declaredOrders).distinct()
            if (!budget.step(orders.sumOf { it.size }.toLong())) return budget.bottom()
            var keys = naming.keys.toList()
            // A sequence still generating entries has its order judged when it settles (SPEC §7.2).
            if (pending.isEmpty()) {
                // A key a closed shape refuses comes before any question of order: it is no entry to order (SPEC §3.7).
                val refused = admissions.filterValues { it is Admission.Pending }.keys
                when (val ordering = orderOf(budget, parts, meet.context.byItself) { part -> partKeys(part, refused) }) {
                    null -> return budget.bottom()
                    is SequenceOrdering.Conflict -> {
                        // A key the closed shape refuses is its own fault beside the order's, said as a field's refusal is (SPEC §3.7, §12.2).
                        val path = Thunk.buildingPath().orEmpty()
                        refusals(admissions).forEach { meet.setAside(pathJoin(path, it.error.refusedKey.orEmpty()), Thunk.of(it)) }
                        return ordering.said(meet)
                    }
                    is SequenceOrdering.Ordered -> {
                        keys = ordering.layout
                        orders = ordering.declared
                    }
                }
            }
            val fields = LinkedHashMap<String, Binding>(naming.size)
            for (key in keys + naming.keys) fields.putIfAbsent(key, met.getValue(key))
            val declares = declarations(values)
            return SequenceValue(
                meet.settler.fieldsOf(UnsettledFields(fields, pending, this, role, parts = parts.takeIf { pending.isNotEmpty() })),
                rules.map { it.first },
                closed,
                annotations = ownAnnotations(values, declares),
                fieldAnnotations = fieldAnnotations(values, fields),
                saidByClaim = saidByClaim(values),
                declares = declares,
                span = spanOf(values),
                role = role,
                isWrittenEmpty = sequences.any { it.isWrittenEmpty },
                orders = orders,
                closedByShape = closedBy(values),
                path = sequences.firstNotNullOfOrNull { it.path }.takeIf { role == Role.CLAIM },
                madeAt = madeAt(values),
            )
        }

        /** [term]'s contributions to the order its gather comes to: those it carries while it generates, or itself as one, a shape's key a
         * slot where [judged] holds no value. */
        private fun partsOf(term: Term, judged: (String, Binding) -> Binding): List<SequencePart> {
            val sequence = term.value as SequenceValue
            if (term.pending.isNotEmpty()) settlingOf(sequence.fields)?.parts?.let { return it }
            val vocabulary = term.role == Role.VOCABULARY
            return listOf(
                SequencePart(
                    sequence,
                    term.fields.keys.toList(),
                    term.pending.map { it.generator },
                    sequence.span,
                    slots = term.fields.filter { (key, field) ->
                        isUnfilledSlot(if (vocabulary) judged(key, field) else field, vocabulary)
                    }.keys,
                    orders = sequence.orders.orEmpty(),
                    isDeclaring = vocabulary && sequence.orders == null,
                    isVocabulary = vocabulary,
                ),
            )
        }

        /** A part's keys and those of them that are entries: neither a slot nor a key refused (SPEC §3.7). */
        private fun partKeys(part: SequencePart, refused: Set<String>): PartKeys {
            val keys = part.keys.filter { key -> key !in refused && part.contribution.fields[key]?.refusal == null }
            return PartKeys(keys, keys.filter { it !in part.slots })
        }

        /** The generators each term has still to run, at its place in the chain: one placed at its start follows what the terms before wrote. */
        private fun pending(): List<PendingGenerator> {
            val pending = arrayListOf<PendingGenerator>()
            val before = LinkedHashMap<String, Binding>()
            for ((index, term) in terms.withIndex()) {
                for (generator in term.pending) {
                    pending += (if (index == 0) generator else following(generator, LinkedHashMap(before))).copy(order = index)
                }
                for ((key, field) in term.fields) if (!field.annotationsOnly) before.putIfAbsent(key, field)
            }
            return pending
        }

        /** The keys the shapes the claim meets name, in their order, those its key rules give first: its fields come first (SPEC §3.3, §3.7). */
        private fun shapeKeys(): List<String> = (terms.filter { it.ruled } + terms.filterNot { it.ruled }).flatMap { term ->
            if (term.role == Role.VOCABULARY) term.fields.keys else (term.value as? StructValue)?.shapeKeys.orEmpty()
        }.distinct()

        /** Whether [key] is admitted: by a shape naming it, a key rule, or a field a shape admitted; else refused where a term closes (SPEC §3.3, §4.2). */
        private fun admission(key: String, fields: List<Naming>): Admission {
            val joined = fields.fold<Naming, Admission>(Admission.Open) { admission, naming -> admission join naming.field.admission }
            if (role != Role.CLAIM) return joined
            if (joined == Admission.Admitted || fields.any { terms[it.order.term].role == Role.VOCABULARY } || claiming(key).isNotEmpty()) {
                return Admission.Admitted
            }
            if (joined !is Admission.Pending) return if (closed) refusal(key) else joined
            // A claim's field met with one refused elsewhere is refused too, at the field they write (SPEC §4.2, §12.2).
            val pending = fields.first { it.field.admission is Admission.Pending }.field
            val own = fields.firstOrNull { (field) ->
                field.admission == Admission.Open && !field.isUnfilled && pending.thunk.name != field.thunk.name && field.span.isWritten
            } ?: return joined
            return joined.copy(place = placeOf(key, own.field.thunk.name))
        }

        private operator fun Naming.component1(): Binding = field

        /** The refusal of [key] by the terms that close the container, naming only what their shapes declare (SPEC §4.2, §12.2). */
        private fun refusal(key: String): Admission.Pending {
            val named = linkedSetOf<String>()
            for (term in terms) {
                when {
                    term.role == Role.VOCABULARY -> named += term.fields.keys
                    term.closed -> {
                        val admitted = term.fields.filterValues { it.admission !is Admission.Pending }.keys
                        val declared = (term.value as? StructValue)?.shapeKeys?.takeIf { it.isNotEmpty() }?.toSet()
                        named += declared?.let { admitted intersect it } ?: admitted
                    }
                }
            }
            val shape = terms.first { it.closed }.value?.refusingShapeAt ?: Span.SYNTHETIC
            return Admission.Pending(shape, named, rules.map { it.first }, Thunk.buildingPath()?.let { pathJoin(it, key) })
        }

        /** The key rules that claim [key], each with the term that carries it: of each literal's, the first that admits it (SPEC §4.2). */
        private fun claiming(key: String): List<Pair<KeyRule, Int>> {
            if (rules.isEmpty()) return emptyList()
            val claiming = rulesClaiming(rules.map { it.first }, key, budget).toSet()
            return rules.filter { it.first in claiming }
        }

        /** The key rules with a shape that judge [key]'s [fields] in a claim, none where a shape names it, but those every claim naming it
         * carried already (SPEC §4.2). */
        private fun judging(key: String, fields: List<Naming>): List<Pair<KeyRule, Int>> {
            if (role != Role.CLAIM ||
                fields.all { it.field.annotationsOnly || it.field.isWrittenOnlyByMalformedEntries } ||
                fields.any { naming -> terms[naming.order.term].names(key, naming.field) }
            ) {
                return emptyList()
            }
            return claiming(key).filter { (rule, _) ->
                rule.shapeThunk != null &&
                    !fields.all { naming -> terms[naming.order.term].let { it.role == Role.CLAIM && rule in it.keyRules } }
            }
        }

        /** The operands [naming] brings [key]'s chain: a shape's field as one read where it lands, a handed claim's as built, else its own;
         * of the entry its term is, where that is one of several of its name in a literal (SPEC §2.2). */
        private fun operandsOf(key: String, naming: Naming): List<Operand> {
            val term = terms[naming.order.term]
            val operands = when {
                naming.handed -> listOf(handedOperand(naming.field))
                naming.generated || term.spliced || term.role == Role.CLAIM -> naming.field.operands
                else -> listOf(template(naming.field))
            }
            val within = term.contribution?.within(key) ?: return operands
            return operands.map { it.contributed(within) }
        }

        /** The field [fields] make of [key], admitted as [admission]: one field alone as it is, else a field of their operands (SPEC §3.3, §9). */
        private fun fieldOf(key: String, fields: List<Naming>, extra: List<KeyRule>, admission: Admission): Binding {
            val ruling = judging(key, fields) + extra.filter { it.shapeThunk != null }.map { it to Int.MAX_VALUE }
            val fromShapes = fields.map { terms[it.order.term].role == Role.VOCABULARY && !it.generated }
            val isUnfilled = fields.indices.all { (role == Role.CLAIM && fromShapes[it]) || fields[it].field.isUnfilled }
            val only = fields.singleOrNull()
            if (only != null && ruling.isEmpty()) {
                val field = only.field
                return when {
                    fromShapes[0] && role == Role.CLAIM && !terms[only.order.term].spliced ->
                        field.copy(admission = Admission.Admitted, isUnfilled = true, operands = listOf(template(field)))
                    only.handed -> field.copy(admission = admission, isUnfilled = isUnfilled, operands = listOf(handedOperand(field)))
                    admission == field.admission && isUnfilled == field.isUnfilled -> field
                    else -> field.copy(admission = admission, isUnfilled = isUnfilled)
                }
            }
            val brought = fields.map { operandsOf(key, it) }
            val named =
                fields[fromShapes.indexOf(false).coerceAtLeast(0)].field.thunk.name ?: fields.firstNotNullOfOrNull { it.field.thunk.name }
            val path = placeOf(key, named)
            val unordered = { operands: List<Operand> -> unorderedInLiterals(operands, writtenKey(key, named), path) }
            val written = unordered(brought.flatten())
            val definedAt = definedPlaceOf(key, named)
            val places = written.lastOrNull { it.isEdit }?.entry?.places ?: FieldPlaces(
                span = fields.firstNotNullOfOrNull { it.field.span.takeIf(Span::isWritten) } ?: fields.last().field.span,
                valueSpan = fields.asReversed().firstNotNullOfOrNull { it.field.places.valueSpan?.takeIf(Span::isWritten) },
            )
            val operands = if (ruling.isEmpty()) {
                written
            } else {
                // The rules judge what the claims write; only where no claim fills it, what the shapes give, where it holds a value (SPEC §4.2).
                val judgedOperands = if (isUnfilled) written else brought.filterIndexed { index, _ -> !fromShapes[index] }.flatten()
                val judged = Binding(fieldThunk(judgedOperands, path, definedAt), places = places, operands = { judgedOperands })
                val judging = if (isUnfilled) Judging.of(judged, ruling.map { it.first.span }) else null
                val ruled = ruling.sortedBy { it.second }.map { (rule, term) ->
                    term to
                        RuleOperand(checkNotNull(rule.shapeThunk), judged, rule, isUnfilled, rule.readInContainer, judging, judgedOperands)
                }
                // Each rule's operand at the place of the term that carries it.
                unordered(
                    buildList {
                        var next = 0
                        for ((index, naming) in fields.withIndex()) {
                            while (next < ruled.size && ruled[next].first < naming.order.term) add(ruled[next++].second)
                            addAll(brought[index])
                        }
                        while (next < ruled.size) add(ruled[next++].second)
                    },
                )
            }
            val claimsWriting = fields.filterIndexed { index, _ -> !fromShapes[index] }.ifEmpty { fields }
            val claims = role == Role.CLAIM && !isUnfilled
            return Binding(
                thunk = fieldThunk(operands, path, definedAt, own = role == Role.CLAIM, claims = claims),
                isRequired = fields.any { it.field.isRequired },
                docs = fields.firstOrNull { it.field.docs.isNotEmpty() }?.field?.docs.orEmpty(),
                annotationsOnly = fields.all { it.field.annotationsOnly },
                admission = admission,
                isUnfilled = isUnfilled,
                readInContainer = meet.fold.reader(operands, path, claims),
                declares = declarationsOf(fields.mapNotNull { it.field.declares }, path),
                isWrittenOnlyByMalformedEntries = claimsWriting.all { it.field.isWrittenOnlyByMalformedEntries },
                places = places,
                operands = { operands },
            )
        }

        /** What the values say of what they gather to, held to what they [declare][declares] (SPEC §4.4). */
        private fun ownAnnotations(values: List<KeyedValue>, declares: Map<String, Binding>): Map<String, Binding> = describing {
            if (role == Role.VOCABULARY) {
                val said = values.fold(emptyMap<String, Binding>()) { met, value -> pooledAnnotations(met, value.annotations) }
                heldToDeclarations(said, declares, claimOnLeft = false)
            } else {
                claimAnnotations(values)
            }
        }

        /** What each value says of the claim they meet to, held to what the others declare (SPEC §4.4). */
        private fun claimAnnotations(values: List<KeyedValue>): Map<String, Binding> {
            val declaring = values.withIndex().filter { it.value.declares.isNotEmpty() }
            var met = emptyMap<String, Binding>()
            for ((index, value) in values.withIndex()) {
                val says = value.claimsSay
                if (says.isEmpty()) continue
                val others = declaring.filter { it.index != index }
                    .fold(emptyMap<String, Binding>()) { declared, other -> pooledAnnotations(declared, other.value.declares) }
                met = pooledAnnotations(met, heldToDeclarations(says, others, claimOnLeft = index == 0))
            }
            return met
        }

        /** What each says of each of [fields], held to what the field declares: a shape's never lands on a claim (SPEC §4.4). */
        private fun fieldAnnotations(values: List<KeyedValue>, fields: Map<String, Binding>): Map<String, Binding> {
            val said = (if (role == Role.CLAIM) values.filter { it.role == Role.CLAIM } else values)
                .fold(emptyMap<String, Binding>()) { met, value -> pooledAnnotations(met, value.fieldAnnotations) }
            return said.mapValues { (key, described) ->
                val declares = fields[key]?.declares ?: return@mapValues described
                described.copy(thunk = Thunk.lazy(name = described.thunk.name) { describedUnder(described.thunk.force(), declares) })
            }
        }

        /** What claims say of shapes they hold, by key, together; none of a claim (SPEC §4.4). */
        private fun saidByClaim(values: List<KeyedValue>): Set<String> =
            if (role == Role.CLAIM) emptySet() else values.flatMapTo(linkedSetOf()) { it.saidByClaim }

        /** What the values declare of the annotations of what they gather to, together (SPEC §4.4). */
        private fun declarations(values: List<KeyedValue>): Map<String, Binding> =
            values.fold(emptyMap()) { met, value -> pooledAnnotations(met, value.declares) }

        /** Where claims gathered alone are written: where the first to write one is; what a shape met is written nowhere (SPEC §12.2). */
        private fun spanOf(values: List<KeyedValue>): Span = if (values.all {
                it.role == Role.CLAIM
            }
        ) {
            values.firstOrNull { it.span.isWritten }?.span ?: values.first().span
        } else {
            Span.SYNTHETIC
        }

        /** The first closed shape a claim the gather makes has met: a claim's, else the first closed shape among the values. */
        private fun closedBy(values: List<KeyedValue>): Span? = if (role != Role.CLAIM) {
            null
        } else {
            values.firstNotNullOfOrNull { it.closedBy } ?: values.firstOrNull { it.role == Role.VOCABULARY && it.isClosed }?.span
        }

        /** Where what a gather makes is noted: where its first operand written somewhere is (SPEC §12.2). */
        private fun madeAt(values: List<KeyedValue>): Span? = values.firstNotNullOfOrNull { it.notedAt.takeIf(Span::isWritten) }
    }

    /** [block], meeting what containers say of themselves: a definition's declarations co-author theirs as claims do (SPEC §4.4, §9). */
    private inline fun <T> describing(block: () -> T): T =
        meet.within(meet.context.let { if (it.composingDeclarations) it.copy(betweenShapes = false) else it }, block)

    /** [operands] with each literal's entries of their field in no order: the editing entry's first, where its literal's first is, so what it
     * replaces lies beneath it and the rest meet the replacement; another entry's edit there is ⊥, `duplicate-name`, said of the field at
     * [path] as [written] (SPEC §2.2, §9). */
    private fun unorderedInLiterals(operands: List<Operand>, written: String, path: String?): List<Operand> {
        if (operands.none { it.isEdit && it.contribution != null }) return operands
        val literals = LinkedHashMap<LiteralOfName, MutableList<Operand>>()
        for (operand in operands) operand.contribution?.let { literals.getOrPut(it.literal) { arrayListOf() } += operand }
        val reordered = HashMap<LiteralOfName, List<Operand>>()
        for ((literal, own) in literals) {
            fun entryOf(operand: Operand): Any = checkNotNull(operand.contribution).entry
            val editors = own.filter { it.isEdit }.map(::entryOf).distinct()
            val first = editors.firstOrNull() ?: continue
            val kept = own.first { it.isEdit && entryOf(it) === first }
            val ordered = (editors.flatMap { editor -> own.filter { entryOf(it) === editor } } + own.filter { entryOf(it) !in editors })
                .map { if (it.isEdit && entryOf(it) !== first) it.refusedEdit(editedTwice(it, kept, written, path)) else it }
            if (ordered.indices.any { ordered[it] !== own[it] }) reordered[literal] = ordered
        }
        if (reordered.isEmpty()) return operands
        val placed = hashSetOf<LiteralOfName>()
        return operands.flatMap { operand ->
            val literal = operand.contribution?.literal
            val ordered = literal?.let(reordered::get) ?: return@flatMap listOf(operand)
            if (placed.add(literal)) ordered else emptyList()
        }
    }

    /** [edit], a second edit of its field [written] in one literal beside [kept]: ⊥, said at it and naming the other (SPEC §2.2, §9). */
    private fun editedTwice(edit: Operand, kept: Operand, written: String, path: String?): Bottom = Bottom(
        TreadleError(ErrorCode.DUPLICATE_NAME, edit.entry.span, listOf(TreadleError.Related("the other edit", kept.entry.span)), hint = {
            "keep one edit"
        }) { "${quoted(written)} is edited twice in one literal" }.about(path),
    )

    /** [key] as written where it was [named]: an annotation's with its `@`. */
    private fun writtenKey(key: String, named: String?): String {
        val annotation = annotationPath("", key)
        return if (named != null && (named == annotation || named.endsWith(".$annotation"))) "@${keyText(key)}" else keyText(key)
    }

    /** A shape's [field] as one operand of a field it lands in, its value read where it lands (SPEC §3.5). */
    private fun template(field: Binding): Operand = field.operands.singleOrNull()?.takeIf { it.kind == Operand.Kind.TEMPLATE }
        ?: Operand(field.thunk, field, Operand.Kind.TEMPLATE, field.readInContainer, writtenRole = Role.VOCABULARY)

    /** A claim's [field] handed over: its value as built, one operand, never an edit (SPEC §9). */
    private fun handedOperand(field: Binding): Operand =
        Operand(field.thunk, field, Operand.Kind.HANDED, field.readInContainer, writtenRole = writtenRoleOf(field.operands))

    /** A slot only shapes wrote holding no value: a key no claim states, which a closed shape has no cause to refuse (SPEC §3.3, §4.3). */
    private fun isEmptySlot(field: Binding): Boolean = field.isUnfilled && meet.readToCompare(field.thunk)?.answers != true

    /** A field read when first asked, of its own chain, apart from the declarations being composed around it; a claim's, its [own], and
     * one a claim writes, the claim of what its chain comes to: what [claims] names a shape there claims it (SPEC §3.2). */
    private fun fieldThunk(
        operands: List<Operand>,
        path: String?,
        definedAt: String?,
        own: Boolean = false,
        claims: Boolean = false,
    ): Thunk {
        if (!claims) operands.singleOrNull()?.takeIf { it.kind == Operand.Kind.HANDED && it !is RuleOperand }?.let { return it.thunk }
        return meet.within(meet.context.copy(composingDeclarations = false, laterEntry = LaterEntry.NONE, byItself = false)) {
            meet.fold.thunk(operands, path, definedAt = definedAt, own = own, claims = claims)
        }
    }

    /** Where [key], named [named] where it was written, is in the container being built: the path its fold says its faults at (SPEC §12.2). */
    private fun placeOf(key: String, named: String?): String? {
        val step = stepOf(key, named) ?: return named
        return Thunk.buildingPath()?.let(step) ?: named
    }

    /** Where a definition writes [key], named [named], where the container being built reads that definition's text. */
    private fun definedPlaceOf(key: String, named: String?): String? = stepOf(key, named)?.let { Thunk.definedPath()?.let(it) }

    /** How [key], named [named] where it was written, steps from its container's path: as a field, or as an annotation. */
    private fun stepOf(key: String, named: String?): ((String) -> String)? {
        val annotation = annotationPath("", key)
        val field = pathJoin("", key)
        return when {
            named == null || named == field || named.endsWith(".$field") -> { place -> pathJoin(place, key) }
            named == annotation || named.endsWith(".$annotation") -> { place -> annotationPath(place, key) }
            else -> null
        }
    }

    /** [described], what is said of a field as a struct, each annotation held to what the field's `_` of [declarations] declares
     * (SPEC §4.4). */
    fun describedUnder(described: Value, declarations: Thunk?): Value {
        val declares = declarations?.force()?.declares.orEmpty()
        if (described !is StructValue || declares.isEmpty()) return described
        return described.copy(
            fields = heldToDeclarations(described.fields, declares, claimOnLeft = false),
            declares = pooledAnnotations(described.declares, declares),
        )
    }

    /** What several fields declare of what is said of them, each a `_`, met as one (SPEC §4.4). */
    private fun declarationsOf(declarations: List<Thunk>, place: String?): Thunk? = when {
        declarations.size <= 1 -> declarations.firstOrNull()
        else -> meet.lazyMeet(name = place) { declarations.map { it.force() }.reduce { met, next -> meet.meet(met, next) } }
    }

    /** What [fields] write of one annotation [key], their operands in order (SPEC §4.4). */
    private fun spliced(key: String, fields: List<Binding>): Binding =
        Gathering(fields.map { Term(mapOf(key to it), Role.CLAIM, spliced = true) }, Role.VOCABULARY).field(key, emptyList())

    /** Annotations pooled: each name both write met as fields are; pooling is never a probe. */
    fun pooledAnnotations(left: Map<String, Binding>, right: Map<String, Binding>): Map<String, Binding> {
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        val pooled = LinkedHashMap(left)
        annotating {
            for ((key, field) in right) {
                val prior = pooled[key]
                pooled[key] = if (prior == null) field else spliced(key, listOf(prior, field))
            }
        }
        return pooled
    }

    /** What two sides say of the claim they meet to, each held to what the other declares (SPEC §4.4). */
    fun claimAnnotationsMet(left: Value, right: Value): Map<String, Binding> = pooledAnnotations(
        heldToDeclarations(left.claimsSay, right.declares, claimOnLeft = true),
        heldToDeclarations(right.claimsSay, left.declares, claimOnLeft = false),
    )

    /** What two sides say of what they meet to, met as values are and held to what both [declare][declares], but a shape's never land on
     * a claim, whose own the shape's declarations judge (SPEC §4.4). */
    fun annotationsMet(left: Value, right: Value, rule: Rule, declares: Map<String, Binding>): Map<String, Binding> {
        val claimOnLeft = left.role == Role.CLAIM
        if (rule != Rule.CONFORM) {
            val said = pooledAnnotations(left.annotationBindings.orEmpty(), right.annotationBindings.orEmpty())
            return heldToDeclarations(said, declares, claimOnLeft)
        }
        val (claim, shape) = if (claimOnLeft) left to right else right to left
        return heldToDeclarations(claim.annotationBindings.orEmpty(), shape.declares, claimOnLeft)
    }

    /** What a claim says of itself, each annotation [declared] declares held to its declaration (SPEC §4.4). */
    private fun heldToDeclarations(
        claim: Map<String, Binding>,
        declared: Map<String, Binding>,
        claimOnLeft: Boolean,
    ): Map<String, Binding> {
        if (declared.isEmpty() || claim.isEmpty()) return claim
        fun judged(name: String, field: Binding, declaration: Binding) =
            spliced(name, if (claimOnLeft) listOf(field, declaration) else listOf(declaration, field))
        return annotating { claim.mapValues { (name, field) -> declared[name]?.let { judged(name, field, it) } ?: field } }
    }

    /** [block], meeting what two sides say of themselves, unprobed. */
    private inline fun <T> annotating(block: () -> T): T = meet.within(meet.context.copy(probing = false, annotating = true), block)

    /** Two containers' definitions as one container's: each of one name composed, written in the container being built (SPEC §4.1). */
    private fun definitionsMet(left: Map<String, Definition>, right: Map<String, Definition>): Map<String, Definition> = when {
        right.isEmpty() -> left
        left.isEmpty() -> right
        else -> LinkedHashMap(left).apply {
            for ((name, definition) in right) {
                val own = this[name]
                if (own == null || own === definition) {
                    this[name] = definition
                    continue
                }
                this[name] = meet.composed(listOf(own, definition), Thunk.buildingPath()?.let { definitionPath(it, name) } ?: own.path)
            }
        }
    }
}

internal fun unionProvenance(left: List<Definition>, right: List<Definition>): List<Definition> = when {
    right.isEmpty() -> left
    left.isEmpty() -> right
    else -> left + right.filter { definition -> left.none { it.name == definition.name } }
}
