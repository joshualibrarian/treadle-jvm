package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Judging
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.ContainerReader
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.KeyRule
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.LiteralOfName
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.RuleOperand
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.mapOperands
import dev.everydaythings.treadle.value.nests
import dev.everydaythings.treadle.value.onlyDescribes
import dev.everydaythings.treadle.value.readIn
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.withRole
import dev.everydaythings.treadle.value.writtenOf
import dev.everydaythings.treadle.value.writtenRoleOf
import java.util.IdentityHashMap

/** The one fold over a field's operands: cut at the last edit, what is before it kept as constraint, the rest met as one chain (SPEC §3.3, §9). */
internal class Fold(private val meet: Meet) {
    private val budget: Budget get() = meet.budget

    /** A field of [operands], read when first asked, named [name] so a cycle through it says its path; a claim's composes its [own] shapes,
     * and one a claim writes holds the [claimed] value of what they come to. */
    fun thunk(
        operands: List<Operand>,
        name: String?,
        span: Span = Span.SYNTHETIC,
        definedAt: String? = null,
        own: Boolean = false,
        claims: Boolean = false,
    ): Thunk = wholeEntry(operands)?.thunk ?: meet.lazyMeet(span, name, definedAt) {
        owned(of(operands, name.orEmpty(), own = own), operands).let { if (claims) claimed(it) else it }
    }

    /** [value], which meeting [operands] made: a fault of their own, where they read one shape's field whole and every term is the text of the
     * definition writing it, said at that field's own path; a cycle at the field that holds it (SPEC §12.2). */
    private fun owned(value: Value, operands: List<Operand>): Value {
        val error = (value as? Bottom)?.error?.takeIf { it.loop == null && it.path == Thunk.buildingPath() } ?: return value
        if (writtenRoleOf(operands) != Role.VOCABULARY) return value
        val written = operands.filterNot { it is RuleOperand }.map { it.thunk.writtenAt ?: return value }.distinct().singleOrNull()
        return if (written != null && written != error.path && meet.written.byDefinition(written, error.terms)) {
            value.saying(error.definitionsOwn(written))
        } else {
            value
        }
    }

    /** The entry [operands] are every operand of, in order: they come to its own value, read once (SPEC §3.5). */
    private fun wholeEntry(operands: List<Operand>): Binding? {
        val entry = operands.firstOrNull()?.entry ?: return null
        return entry.takeIf {
            it.operands.size == operands.size && operands.indices.all { index -> it.operands[index] === operands[index] }
        }
    }

    /** How a field of [operands] is read in a container it lands in: each operand read there, met again, the [claimed] value of what they
     * come to where a claim [claims] the field; null where none is. */
    fun reader(operands: List<Operand>, name: String?, claims: Boolean = false): ContainerReader? {
        if (operands.all { it.reader == null }) return null
        if (!claims) operands.singleOrNull()?.let { return it.reader }
        val started = meet.context
        // Shapes' fields composed are the text of the definition that composes them, wherever it is read (SPEC §12.2).
        val defined = name.takeIf { operands.all { it.kind == Operand.Kind.TEMPLATE } }
        return object : ContainerReader {
            override val readsAsWritten: Boolean get() = operands.all { it.reader?.readsAsWritten ?: true }

            override fun invoke(container: Map<String, Thunk>): Value {
                // Charged before it is built: past a spent budget, no reading of a shape's field is composed (SPEC §11).
                if (!budget.step()) return budget.bottom()
                // What an edit replaces is not read where the field lands: everything reads the replacement (SPEC §9).
                val beneath = identitySet<Operand>().apply { addAll(operands.subList(0, cutOf(operands))) }
                return Thunk.definedAs(defined) {
                    val read = operands.mapOperands { if (it in beneath) it else it.readIn(container) }
                    meet.within(started) { owned(of(read, name.orEmpty()), operands) }.let { if (claims) claimed(it) else it }
                }
            }
        }
    }

    /** The value [operands] come to at [path]; where the chain is one expression's, a term that waits for a run makes it wait whole; a
     * claim's chain composes its [own] shapes, a value of its own place (SPEC §3.3, §12.2). */
    fun of(operands: List<Operand>, path: String, waitsWhole: Boolean = false, own: Boolean = false): Value {
        val cut = cutOf(operands)
        if (cut == 0) return chained(operands, path, waitsWhole, own)
        return replaced(
            operands.subList(0, cut),
            operands.subList(cut, operands.size),
            checkNotNull(operands[cut].entry),
            path,
            waitsWhole,
            own,
        )
    }

    /** Where [operands] are cut: at the first operand of the last edit among them, else at the start (SPEC §9). */
    private fun cutOf(operands: List<Operand>): Int {
        val lastEdit = operands.lastOrNull { it.isEdit }?.entry ?: return 0
        return operands.indexOfFirst { it.entry === lastEdit }
    }

    /** What the last edit, which [live] begins with, leaves of [before]: [live] a chain like any, the replacement among its claims, meeting what
     * [before] still constrains (SPEC §9). */
    private fun replaced(
        before: List<Operand>,
        live: List<Operand>,
        edit: Binding,
        path: String,
        waitsWhole: Boolean,
        own: Boolean,
    ): Value {
        // What key rules before it constrain judges the replacement, as the rules do (SPEC §4.2, §9).
        val rules = before.filterIsInstance<RuleOperand>().map { meet.constraint.constrained(it, judging = live) }
        val replacement = chained(live + rules, path, waitsWhole, own)
        val beneath = before.filter { it !is RuleOperand }
        // A malformed entry's ⊥ is replaced whole.
        if (beneath.all { it.entry.isWrittenOnlyByMalformedEntries }) return replacement
        val shapes = beneath.filter { it.role == Role.VOCABULARY }
        // What a claim before the edit wrote, a ⊥ too, is still judged where it was written (SPEC §9, §12.2).
        if (shapes.size < beneath.size) meet.setAside(path, Thunk.lazy { of(beneath, path, own = own) })
        if (shapes.isEmpty()) return replacement
        val whole = if (shapes.size == beneath.size) chained(beneath, path, waitsWhole = false, own = own) else null
        val kept = chained(shapes.map(meet.constraint::constrained), path, waitsWhole = false, own = own)
        // Only shapes wrote it, and gave no datum: the replacement meets them as they are, but what describes them (SPEC §4.4, §9).
        if (whole != null && (whole.role == Role.VOCABULARY && !whole.answers || whole is FunctionValue)) {
            return metInEdit(undescribed(kept), replacement, edit)
        }
        // Shapes that share no value make the field ⊥, said where they meet; the replacement is judged by itself (SPEC §9, §12.2).
        if (kept is Bottom) {
            meet.setAside(edit.thunk.name ?: path, Thunk.of(replacement))
            return whole as? Bottom ?: kept
        }
        // Claims ⊥ among themselves are each read by themselves against the shapes beneath, where those admit their kind (SPEC §9, §12.2).
        if (replacement is Bottom && !replacement.error.code.isBudget && live.size > 1) {
            for (claim in live.filter { it.role == Role.CLAIM }) {
                meet.setAside(
                    path,
                    Thunk.lazy {
                        claim.thunk.force().let { if (refusesByKind(kept, it)) it else meet.inEdit(edit) { meet.meet(kept, it) } }
                    },
                )
            }
        }
        return metInEdit(kept, replacement, edit)
    }

    /** [replacement] meeting what is [kept] beneath it (SPEC §9). */
    private fun metInEdit(kept: Value, replacement: Value, edit: Binding): Value {
        val met = meet.inEdit(edit) { meet.meet(kept, replacement) }
        // `= _` writes the claim's container its shapes give, every demand of theirs unanswered (SPEC §9).
        if (replacement is Top && met is KeyedValue && met.role == Role.VOCABULARY) return claimOf(met)
        // A replacement the shapes beneath leave as it is was still written against them (SPEC §9, §12.6).
        if (met === replacement && met !is Bottom) meet.memory.made(met, listOf(kept))
        return met
    }

    /** [operands] met as one chain, each field key rules judge judged first, by each rule once (SPEC §3.3, §4.2). */
    private fun chained(operands: List<Operand>, path: String, waitsWhole: Boolean, own: Boolean): Value =
        combined(judged(operands, path, waitsWhole, own), path, waitsWhole, own)

    /** [operands] with the operands each set of key rules judges as one, their value judged by the rules, the widest set first; where a
     * claim holds the field, each rule a shape at its literal's place, composed with the others before the claim meets them (SPEC §3.3,
     * §4.2). */
    private fun judged(operands: List<Operand>, path: String, waitsWhole: Boolean, own: Boolean): List<Operand> {
        if (operands.any { it is RuleOperand && !it.dataOnly }) {
            return judged(
                operands.map {
                    if (it is RuleOperand &&
                        !it.dataOnly
                    ) {
                        it.asShape()
                    } else {
                        it
                    }
                },
                path,
                waitsWhole,
                own,
            )
        }
        val widest = operands.filterIsInstance<RuleOperand>().maxByOrNull { it.judged.size } ?: return operands
        val rules = operands.filterIsInstance<RuleOperand>().filter { it.judged === widest.judged }
        val judged = identitySet<Operand>().apply { addAll(widest.judged) }
        // The rules judge the value the claims hold once they meet the shapes: a container as it gathers, else what the chain makes (SPEC §4.2).
        if (widest.judged.none { it.thunk.force() is KeyedValue }) operands.filterTo(judged) { it !is RuleOperand }
        val held = operands.filter { operand ->
            if (operand is RuleOperand) operand !in rules && operand.judged.all(judged::contains) else operand in judged
        }
        val rest = operands.filter { it !in rules && it !in held }
        if (held.isEmpty()) return judged(rest, path, waitsWhole, own)
        val seen = identitySet<KeyRule>()
        val once = rules.filter { seen.add(it.rule) }
        val first = held.first()
        val name = path.ifEmpty { first.thunk.name }
        val typed = Thunk.lazy(name = name, span = first.thunk.span, definedAt = Thunk.definedPath()) {
            ruled(chained(held, path, waitsWhole, own), once)
        }
        val at = operands.indexOfFirst { it in held }
        val before = operands.subList(0, at).filter { it in rest }
        val after = operands.subList(at, operands.size).filter { it in rest }
        val typedOperand = Operand(typed, first.entry, Operand.Kind.WRITTEN, span = first.span, writtenRole = first.role, ruled = true)
        return judged(before + typedOperand + after, path, waitsWhole, own)
    }

    private fun combined(operands: List<Operand>, path: String, waitsWhole: Boolean, own: Boolean): Value {
        operands.singleOrNull()?.let { return it.thunk.force() }
        return Reading(operands, path, waitsWhole, own).met()
    }

    /** [value] judged by [rules], in groups each rule's meet made together (SPEC §4.2). */
    private fun ruled(value: Value, rules: List<RuleOperand>): Value {
        var current = value
        var from = 0
        while (from < rules.size) {
            val first = rules[from]
            var to = from + 1
            while (to < rules.size && rules[to].judging === first.judging && rules[to].dataOnly == first.dataOnly) to++
            current = typed(current, rules.subList(from, to))
            from = to
        }
        return current
    }

    /** [value] met with [rules]' shapes: where they judge data only, only where it holds a value, as one judging (SPEC §4.2, §12.2). */
    private fun typed(value: Value, rules: List<RuleOperand>): Value {
        val first = rules.first()
        val field = first.entry
        // A claim's value its own fault makes ⊥ is said, whatever a rule's shape holds (SPEC §12.2).
        if (value is Bottom && !first.dataOnly) meet.setAside(field.thunk.name.orEmpty(), Thunk.of(value))
        // The shape a rule gives is met first, so its keys order the field's wherever the shape is (SPEC §3.7).
        fun ruled(current: Value, rule: RuleOperand) = meet.meet(rule.thunk.force(), current)
        fun judged(current: Value) = rules.fold(current, ::ruled)
        if (!first.dataOnly) return judged(value)
        if (!value.answers) return value
        val judging = first.judging ?: return judged(claimOf(value))
        val around = meet.context.judgedAround
        // Judged again below where the rules judged it, the field holds the shapes it is made of, and no data (SPEC §3.2, §12.1).
        if (around.any { it.judgesAgain(judging) }) return rules.fold(value) { met, rule -> meet.meet(met, rule.thunk.force()) }
        return meet.within(meet.context.copy(judgedAround = around + judging, judging = judging)) { judged(claimOf(value)) }
    }

    /** [value], written where a claim is: as it is where it only describes, waiting as a type does, and otherwise as that claim (SPEC §3.2). */
    fun claimed(value: Value, around: List<Value> = emptyList()): Value =
        if (value.role == Role.VOCABULARY && onlyDescribes(value)) value else claimOf(value, around)

    /** [value] as a claim holds it: a shape's container, or a disjunction of them none of which only describes, met with a claim that writes
     * nothing, taking what it gives and answering what it demands; another disjunction's arms and a list's items each [claimed], but a list
     * that comes [around] to itself, which gives nothing through itself; a scalar as data, a constraint as it is (SPEC §3.2, §4.3, §9, §12.1). */
    fun claimOf(value: Value, around: List<Value> = emptyList()): Value {
        if (value.role != Role.VOCABULARY && value !is DisjunctionValue) return value
        val arms = (value as? DisjunctionValue)?.arms?.map { it.thunk.force() } ?: listOf(value)
        // Where it sits, which names a definition's field read in it (SPEC §3.5).
        val path = Thunk.buildingPath()
        val waiting = value is DisjunctionValue && arms.any { it.role == Role.VOCABULARY && onlyDescribes(it) }
        val shapes = !waiting && arms.all { it.role == Role.VOCABULARY }
        return when {
            shapes && arms.all { it is StructValue } -> meet.meet(StructValue(emptyMap(), span = value.span, path = path), value)
            shapes && arms.all { it is SequenceValue } -> meet.meet(SequenceValue(emptyMap(), span = value.span, path = path), value)
            value is DisjunctionValue -> claimedArms(value, around)
            around.any { it === value } -> value
            value is ListValue && (value.itemThunks.isNotEmpty() || value.tailThunk == null) -> value.copy(
                itemThunks = value.itemThunks.mapIndexed { index, item ->
                    Thunk.lazy(name = path?.let { itemPath(it, index) }, span = item.span) { claimed(item.force(), around + value) }
                },
                role = Role.CLAIM,
            )
            value is ScalarValue -> value.withRole(Role.CLAIM)
            else -> value
        }
    }

    /** [disjunction] a claim's, each arm as a claim holds it, equal arms one; itself where every arm is (SPEC §3.4). */
    private fun claimedArms(disjunction: DisjunctionValue, around: List<Value>): Value {
        val claimed = disjunction.arms.map { arm ->
            val value = arm.thunk.force()
            claimed(value, around).takeUnless { it === value }?.let { DisjunctionValue.Arm(Thunk.of(it), arm.isDefault, arm.marks) } ?: arm
        }
        if (claimed.indices.all { claimed[it] === disjunction.arms[it] }) return disjunction.withRole(Role.CLAIM)
        val arms = withDefaultsDecided(mergedArms(claimed, budget, meet.readToCompare))
        val ambiguity = disjunction.ambiguity.takeIf { arms.count { it.isDefault } > 1 }
        return arms.singleOrNull()?.thunk?.force() ?: disjunction.copy(arms = arms, role = Role.CLAIM, ambiguity = ambiguity)
    }

    /** A chain's operands read in order, each once, a ⊥ one deciding it, met as the chain writes them (SPEC §3.3). */
    private inner class Reading(
        private val terms: List<Operand>,
        private val path: String,
        private val waitsWhole: Boolean,
        private val own: Boolean,
        /** The terms that are a disjunction's arms, each met as it is written. */
        private val arms: Set<Int> = emptySet(),
    ) {
        private val values = arrayOfNulls<Value>(terms.size)
        private val waiting = arrayOfNulls<WaitsForRun>(terms.size)
        private val spans = terms.map { it.span }
        private val oneEntry = terms.all { it.entry === terms[0].entry }

        /** The context each step of the chain is met in, as it was where the field was built. */
        private val started = meet.context

        /** The term at [index], read once; null where it waits for a run. */
        fun term(index: Int): Value? {
            if (values[index] == null && waiting[index] == null) {
                try {
                    val value = terms[index].thunk.force()
                    // A disjunction one of whose arms is a formula waits as the formula does, and a run narrows it as any (SPEC §3.4, §10.4).
                    if (value is DisjunctionValue && value.arms.any { it.thunk.force() is FormulaValue }) throw WaitsForRun()
                    values[index] = value
                } catch (wait: WaitsForRun) {
                    waiting[index] = wait
                }
            }
            return values[index]
        }

        /** How many terms are more than `_`: a value handed over met with nothing but `_` is itself. */
        private val substantial: Int by lazy { values.count { it !is Top && it !is Awaiting } }

        /** The term at [index] as it meets the others: a value handed over holds no edit; met with nothing but `_`, it is itself (SPEC §9). */
        private fun operandAt(index: Int): Value {
            val value = checkNotNull(values[index])
            return if (terms[index].kind == Operand.Kind.HANDED && substantial > 1) meet.gather.handed(value) else value
        }

        fun met(): Value {
            if (oneEntry) return eachJudged(composed())
            // A malformed entry's ⊥ is the field's; what is beside it is judged once the load is whole (SPEC §12.2).
            val malformed = terms.firstOrNull { it.entry.isWrittenOnlyByMalformedEntries }
            if (malformed != null) {
                val beside = terms.filter { !it.entry.isWrittenOnlyByMalformedEntries }
                // Between fragments read as the field is built, so a contribution that reads the field closes a cycle of its own (SPEC §12.2).
                if (beside.isNotEmpty()) {
                    val read = { besideMalformed(beside) }
                    meet.setAside(path, if (started.site == null) Thunk.of(read()) else Thunk.lazy(compute = read))
                }
                return malformed.thunk.force()
            }
            return eachJudged(operandsMet())
        }

        /** What [beside] a malformed entry's ⊥ come to: their meet, its fields' faults said; where it is ⊥ itself, the field's fault, each entry
         * by itself instead, its own faults said and no other's (SPEC §12.2). */
        private fun besideMalformed(beside: List<Operand>): Value {
            val met = of(beside, path, own = own)
            if (met !is Bottom || met.error.code.isBudget) return met
            val entries = beside.groupBy { it.entry }.values
            if (entries.size == 1) return met
            for (entry in entries) meet.setAside(path, Thunk.lazy { of(entry, path, own = own) })
            return Top(span = Span.SYNTHETIC)
        }

        /** Each entry's terms, the operands of the field, in order (SPEC §12.2). */
        private val operands: List<IntRange> by lazy {
            terms.indices.filter { it == 0 || terms[it].entry !== terms[it - 1].entry }.let { starts ->
                starts.mapIndexed { at, start -> start until (starts.getOrNull(at + 1) ?: terms.size) }
            }
        }

        /** What each operand comes to by itself: its one term, else its terms met as one expression, keys left unordered the field's. */
        private val alone = arrayOfNulls<Value>(terms.size)

        private fun alone(operand: IntRange): Value? {
            if (operand.first == operand.last) return term(operand.first)
            return alone[operand.first] ?: meet.within(started.copy(byItself = true)) {
                Reading(terms.subList(operand.first, operand.last + 1), path, waitsWhole = false, own).composed()
            }.also { alone[operand.first] = it }
        }

        /** What the chain comes to: where it is ⊥, the first operand ⊥ by itself ends it, the meet of those before it the field's fault, else
         * its own; each operand's own faults are said beside (SPEC §12.2). */
        private fun operandsMet(): Value {
            val whole = composed()
            if (whole !is Bottom || whole.error.code.isBudget) return whole
            val first = operands.indexOfFirst { alone(it) is Bottom }.takeIf { it >= 0 } ?: return whole
            val before = if (first < 2) null else Reading(terms.subList(0, operands[first].first), path, waitsWhole, own).composed()
            return before as? Bottom ?: checkNotNull(alone(operands[first]))
        }

        /** [met], what the chain comes to; where it is ⊥, each term the chain writes is judged by itself once the load is whole, and so is each
         * entry its own terms make ⊥ (SPEC §7.4, §12.2). */
        private fun eachJudged(met: Value): Value {
            if (met !is Bottom || met.error.code.isBudget || terms.size < 2) return met
            // Each term is read now, a cycle through the field closing there (SPEC §3.5).
            terms.indices.forEach(::term)
            // A shape's field read in a claim is no term the claim's chain writes (SPEC §3.5).
            val written = terms.filter { it.kind != Operand.Kind.TEMPLATE }.ifEmpty { terms }
            val all = lazy { written.map(::readWhole) }
            // What refuses a container by its kind is any term, a shape's field read in the claim among them (SPEC §7.4).
            val every = lazy { terms.mapNotNull(::readWhole).filter { it !is Bottom } }
            // A claim is judged against every shape of the field, one read into the claim included (SPEC §12.2).
            val shapes = lazy { every.value.filter { it.isShapeTerm } }
            val composed = lazy {
                shapes.value.reduceOrNull { composed, shape ->
                    meet.within(started) { meet.meet(composed, shape) }
                }?.takeUnless { it is Bottom }
            }
            // One term alone is the field's own, but a host's datum, which is its own; so is the term whose ⊥ the chain came to (SPEC §12.6).
            val each = written.indices.filter { written.size > 1 || !written[it].entry.span.isWritten }.map { index ->
                Thunk.lazy {
                    val others = all.value.filterIndexed { other, _ -> other != index }.filterNotNull()
                    all.value[index]?.takeUnless { it === met }?.let { judged(it, others, every.value, composed) }
                        ?: Top(span = Span.SYNTHETIC)
                }
            }
            // An entry of several terms ⊥ by its own meet says its own fault (SPEC §12.2).
            val entries = operands.filter { !oneEntry && it.first < it.last && terms[it.first].kind != Operand.Kind.TEMPLATE }
            val ownFaults = entries.map { operand -> Thunk.lazy { alone(operand) as? Bottom ?: Top(span = Span.SYNTHETIC) } }
            meet.setAside(path, *(each + ownFaults).toTypedArray())
            return met
        }

        /** [operand] as the load has it once whole; null where it waits for a run. */
        private fun readWhole(operand: Operand): Value? = try {
            operand.thunk.force()
        } catch (_: WaitsForRun) {
            null
        }

        /** [value], a term or the claims, judged by itself beside the chain's [others]: a claim against the chain's shapes [composed], a name only
         * a shape beside it gives ⊥ there with nothing said, but a container one of [terms] refuses by its kind, read no further (SPEC §7.4). */
        private fun judged(value: Value, others: List<Value>, terms: List<Value>, composed: Lazy<Value?>): Value {
            if (value is Bottom || value.isShapeTerm) return value
            val refusedByRange = (value is KeyedValue || value is ListValue) && waiting.any { it?.refusing != null }
            if (refusedByRange || terms.any { it !== value && refusesByKind(it, value) }) return Top(span = Span.SYNTHETIC)
            val beside = others.filter { it !is Bottom }
            if (value !is KeyedValue) return value
            val claim = readApart(value, beside.filter { it.isShapeTerm })
            val shape = composed.value ?: return claim
            return meet.within(started) { meet.meet(claim, shape) }.takeUnless { it is Bottom } ?: claim
        }

        /** The one value every term holds, where each holds the same: a value meets itself as itself (SPEC §3.3). */
        private fun sameValue(): Value? = values.first()?.takeIf { first -> values.all { it === first } }

        /** The chain's containers gathered in one pass where every term is one of a kind or `_`; else the shapes composed and the claims
         * co-authored, each in order, the claims then meeting the shapes' composition (SPEC §3.3). */
        private fun composed(): Value {
            var waits: WaitsForRun? = null
            for (index in terms.indices) {
                val value = term(index)
                // Read in order: what the terms before a ⊥ come to decides first (SPEC §3.3).
                if (value is Bottom) {
                    return (
                        if (index > 1 &&
                            waits == null
                        ) {
                            Reading(terms.subList(0, index), path, waitsWhole, own).composed()
                        } else {
                            null
                        }
                        ) as? Bottom
                        ?: value
                }
                if (value == null) waits = waits ?: waiting[index]
            }
            waits?.let { return refusedAtLoad() ?: waited(it) }
            gathered()?.let { return sameValue() ?: madeHere(it) }
            chosen()?.let { return if (it is Bottom) it else sameValue() ?: madeHere(it) }
            val shapes = Side()
            val claims = Side()
            // Claims that are containers of one kind gather in one pass, each the entry it is written in (SPEC §2.2, §3.3).
            val claimsAt = containerClaims()
            val gatheredClaims = claimsAt?.let(::gathered)
            if (gatheredClaims is Bottom) return gatheredClaims
            if (gatheredClaims != null) claims.gathered(gatheredClaims, claimsAt.first(), claimsAt.last())
            // A constraint written in a claim composes as a shape, and a chain of them stays a claim (SPEC §3.3).
            var role = Role.VOCABULARY
            for (index in terms.indices) {
                val value = checkNotNull(values[index])
                if (value.isShapeTerm && value !is DisjunctionValue) role = role meet value.role
                if (gatheredClaims != null && !value.isShapeTerm) continue
                val operand = operandAt(index)
                // One expression composes a constraint written in a claim as a shape; across entries each keeps the role it is written in, a
                // shape's field is met as the shape holds it, and a disjunction's arms each as they are written (SPEC §3.3).
                val asShape = terms[index].kind != Operand.Kind.TEMPLATE && (oneEntry || value !is ConstraintValue) &&
                    value !is DisjunctionValue && index !in arms
                val shape = if (asShape) operand.withRole(Role.VOCABULARY) else operand
                val refused = if (value.isShapeTerm) shapes.add(shape, index) else claims.add(operand, index)
                if (refused != null) return refused
            }
            val shaped = shapes.value
            val claimed = claims.value
            val met = when {
                shaped == null -> checkNotNull(claimed) { "a chain has a term" }
                // A chain of constraints written in a claim stays a claim, and a claim an arm leaves stays one (SPEC §3.3, §3.4).
                claimed == null -> if (shaped is Bottom || shaped.role == Role.CLAIM ||
                    role == Role.VOCABULARY
                ) {
                    shaped
                } else {
                    shaped.withRole(role)
                }
                shapes.from < claims.from -> step(shaped, shapes.from, shapes.to, claimed, claims.from, claims.to)
                else -> step(claimed, claims.from, claims.to, shaped, shapes.from, shapes.to)
            }
            return sameValue() ?: madeHere(met)
        }

        /** The chain where two claims meet and one is a disjunction offering containers: the claims before it co-authored first, then each
         * choice of an arm in each disjunction's place the chain it spells, its shapes and its arms' composed, its claims co-authored, then
         * conformed, a later edit among them; null where there is none (SPEC §3.3, §3.4, §9). */
        private fun chosen(): Value? {
            val read = values.map { checkNotNull(it) }
            val claimed = terms.indices.filter { !read[it].isShapeTerm }
            val reached = claimed.indexOfFirst { (read[it] as? DisjunctionValue)?.offersClaim == true }
            if (reached < 0 || claimed.size < 2) return null
            val before = claimed.subList(0, reached)
            val metBefore = if (before.size < 2) null else Reading(before.map(terms::get), path, waitsWhole, own).composed()
            if (metBefore is Bottom) return metBefore
            val kept = terms.indices.filter { metBefore == null || it !in before || it == before.first() }
            val chain = kept.map { index -> if (index == before.firstOrNull() && metBefore != null) metBefore else read[index] }
            val claims = chain.indices.filterTo(hashSetOf()) { chain[it] is DisjunctionValue && !chain[it].isShapeTerm }
            return meet.within(started.copy(site = started.site ?: terms[claimed.first()].span)) {
                meet.disjunctions.distributed(chain, claims) { chosen ->
                    // Each choice is a chain of its own, met term by term (SPEC §11).
                    if (!budget.step(chain.size.toLong())) return@distributed budget.bottom()
                    val arms = kept.indices.filterTo(hashSetOf()) { chosen[it] !== read[kept[it]] }
                    val chosenTerms = kept.mapIndexed { at, index -> if (at in arms) terms[index].holding(chosen[at]) else terms[index] }
                    Reading(chosenTerms, path, waitsWhole, own, arms).composed()
                }
            }
        }

        /** This term holding [value], an arm or what the claims before it came to: met as the claim it is, its fields its own operands (SPEC
         * §3.4). */
        private fun Operand.holding(value: Value) =
            Operand(Thunk.of(value), entry, Operand.Kind.WRITTEN, span = span, isEdit = isEdit, ruled = ruled, contribution = contribution)

        /** The chain's containers, where every term is one of one kind or `_`: gathered in one pass, then `_` met in as written (SPEC §3.3). */
        private fun gathered(): Value? = gathered(values.indices.toList())

        /** The terms [at], where each is a container of one kind or `_`: gathered in one pass, each the entry it is written in, then `_` met in
         * as written (SPEC §2.2, §3.3). */
        private fun gathered(at: List<Int>): Value? {
            if (at.any { !gathers(checkNotNull(values[it])) }) return null
            val read = values.map { checkNotNull(it) }
            val containers = at.filter { read[it] !is Top && read[it] !is Awaiting }.ifEmpty { return null }
            val gatheredAt = containers.toHashSet()
            val sequences = containers.any { read[it] is SequenceValue }
            val lists = containers.all { read[it] is ListValue }
            val gathered = containers.map { index ->
                val value = read[index]
                // `[]` is empty (SPEC §2.4): an empty sequence where it meets one.
                val container = when {
                    value is StructValue && !sequences -> value
                    value is SequenceValue -> value
                    value is ListValue && lists -> value.takeIf { meet.bottomTail(it) == null } ?: return null
                    value is ListValue && sequences && value.itemThunks.isEmpty() && value.tailThunk == null ->
                        SequenceValue(emptyMap(), role = value.role, span = value.span, isWrittenEmpty = true)
                    else -> return null
                }
                Gathered(
                    container,
                    handed = terms[index].kind == Operand.Kind.HANDED,
                    ruled = terms[index].ruled,
                    contribution = terms[index].contribution,
                )
            }
            // Met where the chain is written, as each of its steps is (SPEC §12.2).
            val containersMet = meet.within(started.copy(site = started.site ?: terms[containers.first()].span)) {
                meet.gather.of(gathered, shared = !own)
            }
            var met: Value? = null
            for (index in at) {
                if (index in gatheredAt && index != containers.first()) continue
                val next = if (index == containers.first()) containersMet else read[index]
                met = met?.let { soFar -> meet.within(started) { meet.meet(soFar, next) } } ?: next
                if (met is Bottom) return met
            }
            return met
        }

        /** The chain's claims, where there are several and each is a container or `_`; null at the first that is neither. */
        private fun containerClaims(): List<Int>? {
            val at = ArrayList<Int>()
            for (index in terms.indices) {
                val value = checkNotNull(values[index])
                if (value.isShapeTerm) continue
                if (!gathers(value)) return null
                at += index
            }
            return at.takeIf { it.size > 1 }
        }

        private fun gathers(value: Value): Boolean = value is KeyedValue || value is ListValue || value is Top || value is Awaiting

        /** What a range a term holds, whose bound waits for a run, refuses at load of the terms the load knows (SPEC §10.4). */
        private fun refusedAtLoad(): Bottom? = waiting.firstNotNullOfOrNull { wait ->
            wait?.refusing?.let { refusing -> values.firstNotNullOfOrNull { value -> value?.let(refusing) } }
        }

        /** What the chain comes to where a term waits for a run: it waits whole where it is one expression, else each entry that waits is its formula, met with the rest (SPEC §10.4). */
        private fun waited(wait: WaitsForRun): Value {
            if (waitsWhole) throw wait
            val waits = terms.indices.filter { waiting[it] != null }.map { terms[it].entry }.distinct()
            val rest = terms.filter { it.entry !in waits }
            val formulas = waits.map { it.thunk.force() }
            val others = if (rest.isEmpty()) emptyList() else listOf(of(rest, path, own = own))
            return (formulas + others).reduce { met, next -> meet.meet(met, next) }
        }

        /** [met], where one expression made it: a container written nowhere, noted where the expression is (SPEC §12.2). */
        private fun madeHere(met: Value): Value {
            val entry = terms.first().entry
            if (met.span.isWritten || values.any { it === met } || terms.any { it.entry !== entry }) return met
            val at = entry.places.valueSpan ?: return met
            val noted = when (met) {
                is StructValue -> met.copy(madeAt = at)
                is SequenceValue -> met.copy(madeAt = at)
                is ListValue -> met.copy(madeAt = at)
                else -> return met
            }
            meet.memory.made(noted, listOf(met))
            return noted
        }

        /** For each term, the last of the terms from it that its entry writes. */
        private val entryRunEnd: IntArray by lazy {
            IntArray(terms.size).also { ends ->
                for (index in terms.indices.reversed()) {
                    ends[index] = if (index + 1 < terms.size && terms[index + 1].entry === terms[index].entry) ends[index + 1] else index
                }
            }
        }

        /** Counts of the terms before each index that are no literal of the chain's own text, and that are an edit's. */
        private val handedBefore: IntArray by lazy { countsBefore { it.kind != Operand.Kind.WRITTEN } }
        private val editsBefore: IntArray by lazy { countsBefore { it.isEdit } }

        private fun countsBefore(test: (Operand) -> Boolean): IntArray = IntArray(terms.size + 1).also { counts ->
            terms.forEachIndexed { index, term ->
                counts[index + 1] =
                    counts[index] + if (test(term)) 1 else 0
            }
        }

        private fun IntArray.any(from: Int, to: Int): Boolean = this[maxOf(from, to) + 1] > this[minOf(from, to)]

        /** [earlier] and [later], the terms between their froms and tos, met where they are written (SPEC §3.3). */
        fun step(earlier: Value, earlierFrom: Int, earlierTo: Int, later: Value, laterFrom: Int, laterTo: Int): Value {
            val from = minOf(earlierFrom, laterFrom)
            val to = maxOf(earlierTo, laterTo)
            if (oneEntry || entryRunEnd[from] >= to) {
                return meet.within(started) { meet.written(spans[from].through(spans[to])) { meet.meet(earlier, later) } }
            }
            return meet.within(contributionContext(earlierFrom, earlierTo, laterFrom, laterTo, later)) { meet.meet(earlier, later) }
        }

        /** How the terms [laterFrom] to [laterTo] meet what [earlierFrom] to [earlierTo] came to: where the later is written (SPEC §3.2, §9). */
        fun contributionContext(earlierFrom: Int, earlierTo: Int, laterFrom: Int, laterTo: Int, later: Value): MeetContext {
            val context = started.copy(site = started.site ?: terms[maxOf(laterTo, earlierTo)].span)
            // An edit of the later of two literals of the field's own chain would replace the earlier, but for a stamp's or an edit's replacement;
            // an `=` entry a value handed over brings is no edit (SPEC §6.3, §9).
            val stamped = (later as? StructValue)?.stamps?.isNotEmpty() == true
            val atEdit = editsBefore.any(earlierFrom, earlierTo) && later.role != Role.CLAIM
            fun written(from: Int, to: Int) = !handedBefore.any(from, to)
            val laterEntry = when {
                started.betweenShapes || stamped -> LaterEntry.NONE
                written(earlierFrom, earlierTo) && written(laterFrom, laterTo) && !atEdit &&
                    !siblings(earlierFrom, earlierTo, laterFrom, laterTo) -> LaterEntry.SEPARATE
                (minOf(laterFrom, laterTo)..maxOf(laterFrom, laterTo)).any {
                    terms[it].kind == Operand.Kind.HANDED &&
                        terms[it].entry.lastEdit != null
                } ->
                    LaterEntry.HANDED_EDIT
                else -> LaterEntry.NONE
            }
            return context.copy(laterEntry = laterEntry)
        }

        /** Whether a term of [laterFrom] to [laterTo] is written by another entry of its name in one literal than one of [earlierFrom] to
         * [earlierTo], which replaces nothing of it (SPEC §2.2, §9): the terms of the shorter span, each counted among the other's. */
        private fun siblings(earlierFrom: Int, earlierTo: Int, laterFrom: Int, laterTo: Int): Boolean {
            val written = writtenIn ?: return false
            val earlier = minOf(earlierFrom, earlierTo)..maxOf(earlierFrom, earlierTo)
            val later = minOf(laterFrom, laterTo)..maxOf(laterFrom, laterTo)
            val (each, among) = if (later.count() <= earlier.count()) later to earlier else earlier to later
            return each.any { index ->
                val contribution = terms[index].contribution ?: return@any false
                val literal = written.getValue(contribution.literal)
                literal.terms.countIn(among) > literal.byEntry.getValue(contribution.entry).countIn(among)
            }
        }

        /** The terms each literal's entries write, in order, all and by entry; null where no term is one of several entries of its name. */
        private val writtenIn: Map<LiteralOfName, WrittenIn>? by lazy {
            if (terms.none { it.contribution != null }) return@lazy null
            val written = IdentityHashMap<LiteralOfName, WrittenIn>()
            terms.forEachIndexed { index, term ->
                val contribution = term.contribution ?: return@forEachIndexed
                val literal = written.getOrPut(contribution.literal) { WrittenIn() }
                literal.terms += index
                literal.byEntry.getOrPut(contribution.entry) { arrayListOf() } += index
            }
            written
        }

        /** One side of the chain, its shapes or its claims: their meet so far, and the terms from the first to the last that wrote it. */
        inner class Side {
            var value: Value? = null
            var from = -1
            var to = -1

            /** This side as [met], gathered from the terms [from] to [to]. */
            fun gathered(met: Value, from: Int, to: Int) {
                value = met
                this.from = from
                this.to = to
            }

            /** The chain's [term] at [index], met in after the rest of this side, a rule's shape first, whose keys lead (SPEC §3.7); a ⊥ the meet
             * makes. */
            fun add(term: Value, index: Int): Bottom? {
                val metSoFar = value
                val next = when {
                    metSoFar == null -> term
                    terms[index].ruled -> step(term, index, index, metSoFar, from, to)
                    else -> step(metSoFar, from, to, term, index, index)
                }
                if (next is Bottom) return next
                value = next
                if (from < 0) from = index
                to = index
                return null
            }
        }
    }

    /** [claimed] as it reads by itself: a name only [shapes] give it, an arm's among them, is ⊥ said nowhere (SPEC §3.5, §12.2). */
    private fun readApart(claimed: Value, shapes: List<Value>): Value {
        val struct = claimed as? StructValue ?: return claimed
        val given = shapes.flatMapTo(hashSetOf(), ::namesGivenBy) - struct.fields.keys
        if (given.isEmpty()) return claimed
        val frame = given.associateWith { ANOTHER_CONTRIBUTIONS } + liveView(inClaim = true, take = meet.taking::of) { struct.fields }
        return struct.copy(fields = struct.fields.mapValues { (key, field) -> field.readIn(frame, key) })
    }

    /** The names [shape] gives the claims it meets: its fields, or every arm's. */
    private fun namesGivenBy(shape: Value): Set<String> = when (shape) {
        is DisjunctionValue -> shape.arms.flatMapTo(hashSetOf()) { namesGivenBy(it.thunk.force()) }
        is KeyedValue -> shape.fields.keys
        else -> emptySet()
    }

    /** Whether [shape], a shape or a constraint, refuses the container [claim] by its kind: no container, one of another kind, or every arm so
     * (SPEC §3.3, §7.4). */
    private fun refusesByKind(shape: Value, claim: Value): Boolean {
        val kind = containerKindOf(claim) ?: return false
        val other = containerKindOf(shape)
        return when {
            shape is DisjunctionValue -> shape.arms.all { refusesByKind(it.thunk.force(), claim) }
            !shape.isShapeTerm || shape is ConjunctionValue || shape is Top || shape is Awaiting || shape is FormulaValue -> false
            other == null -> true
            else -> !(other == kind || ContainerKind.EMPTY_LIST in setOf(other, kind) && ContainerKind.STRUCT !in setOf(other, kind))
        }
    }

    private enum class ContainerKind { STRUCT, SEQUENCE, LIST, EMPTY_LIST }

    /** Whether an arm of this is a claim's container (SPEC §3.4). */
    private val DisjunctionValue.offersClaim: Boolean
        get() = arms.any { arm -> arm.thunk.force().let { it.role == Role.CLAIM && (it is KeyedValue || it is ListValue) } }

    private fun containerKindOf(value: Value): ContainerKind? = when (value) {
        is StructValue -> ContainerKind.STRUCT
        is SequenceValue -> ContainerKind.SEQUENCE
        is ListValue -> if (value.itemThunks.isEmpty() && value.tailThunk == null) ContainerKind.EMPTY_LIST else ContainerKind.LIST
        else -> null
    }
}

/** What a contribution read by itself finds of a name another contribution binds: ⊥, said nowhere (SPEC §3.5, §12.2). */
internal val ANOTHER_CONTRIBUTIONS: Thunk = Thunk.of(
    Bottom.unsaid(TreadleError(ErrorCode.UNKNOWN_NAME, "another contribution binds this name", Span.SYNTHETIC)),
)

/** Whether this is what a read finds of a name another contribution binds: no fault, but what the read finds where it lands (SPEC §3.5). */
internal val TreadleError.isUnbound: Boolean get() = isCopyOf((ANOTHER_CONTRIBUTIONS.force() as Bottom).error)

/** The terms of a chain one literal's entries of a name write, in order, all and by entry (SPEC §2.2). */
private class WrittenIn {
    val terms = ArrayList<Int>()
    val byEntry = IdentityHashMap<Any, ArrayList<Int>>()
}

/** How many of these ascending indices lie in [range]. */
private fun List<Int>.countIn(range: IntRange): Int = atOrAfter(range.last + 1) - atOrAfter(range.first)

private fun List<Int>.atOrAfter(index: Int): Int = binarySearch(index).let { if (it >= 0) it else -it - 1 }
