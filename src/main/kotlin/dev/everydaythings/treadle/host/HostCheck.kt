package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.counted
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.lattice.requiredOf
import dev.everydaythings.treadle.oraclePath
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Index
import dev.everydaythings.treadle.syntax.IntegerLiteral
import dev.everydaythings.treadle.syntax.Member
import dev.everydaythings.treadle.syntax.OracleRead
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FieldPlaces
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.Hosted
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.given
import dev.everydaythings.treadle.value.givesItself
import dev.everydaythings.treadle.value.heldByClaim
import dev.everydaythings.treadle.value.valueText
import java.util.IdentityHashMap

/** What an oracle's contract holds a value to: a read into it names only what [shape] names, or what the document meets it with (SPEC §10.3). */
internal class ContractPart(val oracle: String, val shape: Value)

/** One fragment's contract for a name, and where that fragment writes it, its `$name:` (SPEC §10.3). */
internal class WrittenContract(val span: Span, val shape: Value)

/** Checked where read, shallowly: a host's lazy field is never read just to be checked (SPEC §10.3). */
internal class HostCheck(
    /** The moment under way where a value is read: the load, or the run that first reads it, which spends and says it (SPEC §11). */
    private val moment: () -> HostMoment,
    /** Each fragment's contract for a name, in load order: a host's answer one refuses is said at the first that does (SPEC §12.2). */
    private val writtenOf: (String) -> List<WrittenContract>,
    /** A contract's part that reads an oracle, read as a formula is: at a run, its value; at load, the reader waits (SPEC §10.4). */
    private val readFormula: (FormulaValue) -> Value,
    /** Each container a contract holds, with the part holding it, which judges what a read of it names (SPEC §10.3). */
    private val held: MutableMap<Value, ContractPart>,
    /** What a contract's function answers whatever it is given, where that is ⊥: declared so, it demands nothing (SPEC §10.3, §12.2). */
    private val declaredFault: (FunctionValue) -> Bottom?,
    /** Whether the load said an error already, which a run reading the contract again does not say (SPEC §10.4, §12.2). */
    private val saidAtLoad: (TreadleError) -> Boolean = { false },
) {
    private val budget: Budget get() = moment().meet.budget

    /** Every fault is said once; a value with several is ⊥ with the first (SPEC §12.2). */
    private fun report(error: TreadleError) = moment().errors.report(error)

    /** The host's [value] for the oracle [name], held to its [contract] where it has one; what a [constant] leaves out of what the
     * contract requires waits for a run (SPEC §10.2). */
    fun answer(name: String, contract: Value?, value: Value, constant: Boolean = false): Value {
        if (contract == null) return value
        val written = writtenOf(name)
        return checked(
            value,
            contract,
            Checking(name, oraclePath(name), written.firstOrNull()?.span ?: contract.span, written, constant = constant),
        )
    }

    /** [value] held to [contract], the oracle's or a part of it, at the place [at] checks; a constant's, where the part reads a run, at
     * each run (SPEC §10.3). */
    private fun checked(value: Value, contract: Value, at: Checking): Value {
        if (value is Bottom) return failed(value, at)
        if (at.constant && holdsFormula(contract)) return waitingAt(at) { checked(value, contract, at.atRun()) }
        return when (contract) {
            // A ⊥ contract is the contract's own fault, said where it is written, once, not the host's (SPEC §12.2).
            is Bottom -> if (saidAtLoad(contract.error)) Bottom.unsaid(contract.error) else contract
            // A part of the contract a run makes ⊥ is the contract's own fault, at the contract's path (SPEC §10.3, §12.2).
            is FormulaValue -> when (val part = Thunk.buildingAt(contract.path.orEmpty()) { readFormula(contract) }) {
                is Bottom -> part.also { if (!it.error.code.isBudget) moment().errors.report(it.error) }
                else -> checked(value, part, at)
            }
            is FunctionValue -> checkedFunction(value, contract, at)
            is StructValue -> checkedStruct(value, contract, at)
            is ListValue -> checkedList(value, contract, at)
            // Constraints kept together, a contract's own shapes among them, each hold the answer.
            is ConjunctionValue -> checkedByEach(value, contract.parts, at)
            else -> checkedByMeet(value, contract, at)
        }
    }

    /** No answer, or one with no treadle meaning: the host's failure, said at the contract with its path (SPEC §10.2, §12.6). */
    private fun failed(value: Bottom, at: Checking): Bottom = if (value.reason == null) value else Bottom(value.error.copy(span = at.span))

    /** Where a host's answer is checked: [oracle]'s part at [path], reached by [keys], its contract's first entry at [span], [written]'s
     * parts by [steps]; a [constant]'s, whose parts a run answers where it leaves them out (SPEC §10.2). */
    private inner class Checking(
        val oracle: String,
        val path: String,
        val span: Span,
        private val written: List<WrittenContract> = emptyList(),
        private val steps: List<(Value) -> List<Value>> = emptyList(),
        val constant: Boolean = false,
        val keys: List<Any> = emptyList(),
    ) {
        /** [why] the answer [value] fails here, said at the first fragment whose own part refuses it. */
        fun fail(code: ErrorCode, why: String, value: Value): Bottom = Bottom(
            TreadleError(
                code,
                "the host's answer does not satisfy ${quoted("$$oracle")} — $why",
                placeOf { part -> moment().meet.meet(part, value) is Bottom },
            ).of(path),
        )

        /** Of several fragments' contracts for the name, the entry of the first whose own part here [refuses] (SPEC §12.2). */
        fun placeOf(refuses: (Value) -> Boolean): Span {
            if (written.size < 2) return span
            val refusing = written.firstOrNull { contract ->
                steps.fold(shapesOf(contract.shape)) { parts, step -> parts.flatMap(step).flatMap(::shapesOf) }.any(refuses)
            }
            return refusing?.span ?: span
        }

        /** The field [key] of this part. */
        fun field(key: String): Checking = below(pathJoin(path, key), key) { part ->
            (part as? StructValue)?.let { requiredOf(it, key, budget) }.orEmpty()
        }

        /** The item at [index] of this part. */
        fun item(index: Int): Checking = below(itemPath(path, index), index) { part ->
            listOfNotNull((part as? ListValue)?.let { it.itemThunks.getOrNull(index) ?: it.tailThunk }?.force())
        }

        /** Here, held to a function's answer shape, which no fragment's part reaches, and where nothing waits for a run (SPEC §10.2). */
        fun answering(): Checking = Checking(oracle, path, placeOf { it is FunctionValue })

        /** The whole oracle this is a part of. */
        fun root(): Checking = Checking(oracle, oraclePath(oracle), span, written)

        /** Here, at a run, where nothing waits. */
        fun atRun(): Checking = Checking(oracle, path, span, written, steps, keys = keys)

        private fun below(path: String, key: Any, step: (Value) -> List<Value>): Checking =
            Checking(oracle, path, span, written, steps + step, constant, keys + key)
    }

    /** What [shape] holds an answer to, each constraint apart, a formula read for the run. */
    private fun shapesOf(shape: Value): List<Value> = when (shape) {
        is FormulaValue -> shapesOf(readFormula(shape))
        is ConjunctionValue -> shape.parts.flatMap(::shapesOf)
        else -> listOf(shape)
    }

    /** [value] held to each of [parts] in turn: the first refusal is its answer, which a read judges by every part; a constant's, where
     * a part reads a run, at each run (SPEC §10.3). */
    private fun checkedByEach(value: Value, parts: List<Value>, at: Checking): Value {
        if (at.constant && parts.any(::holdsFormula)) return waitingAt(at) { checkedByEach(value, parts, at.atRun()) }
        var soFar = value
        for (part in parts) {
            soFar = checked(soFar, part, at)
            if (soFar is Bottom) return soFar
        }
        if (parts.size > 1 && soFar is KeyedValue) held[soFar] = ContractPart(at.oracle, ConjunctionValue(parts))
        return soFar
    }

    /** A contract's function declares one the host answers: its parameters the arity, its body each answer's shape (SPEC §10.3). */
    private fun checkedFunction(value: Value, contract: FunctionValue, at: Checking): Value {
        val hosted = (value as? FunctionValue)?.host
            ?: return at.fail(ErrorCode.TYPE_MISMATCH, "${valueText(value)} is not a function", value)
        val answering = at.answering()
        val held = Hosted.Contract(contract, at.path) { answer, shape -> checked(answer, shape, answering) }
        return value.copy(parameters = contract.parameters, name = contract.name ?: at.path, host = hosted.heldTo(held))
    }

    /** What the contract gives a field the answer lacks, or a run where it waits for one; each missing and refused field said once and ⊥
     * wherever read; the rest kept, each checked where read; those the contract names first, in its order (SPEC §3.5, §3.7, §10.2,
     * §10.3, §12.2). */
    private fun checkedStruct(value: Value, contract: StructValue, at: Checking): Value {
        if (value !is StructValue) return at.fail(ErrorCode.TYPE_MISMATCH, "${valueText(value)} is not a struct", value)
        // A constant takes what the load knows of what its contract gives; a field given a value that reads a run, and one it leaves out
        // that the contract requires, wait for a run (SPEC §10.2, §10.3).
        val given = buildMap {
            for ((key, part) in contract.fields) {
                if (key in value.fields) continue
                val waits = at.constant && givesFromRun(part.thunk.force())
                val taken = if (waits) null else givenBy(part)
                if (taken != null) {
                    put(key, taken)
                } else if (waits || at.constant && part.isRequired) {
                    put(key, waitingForRun(contract, key, at))
                }
            }
        }
        val missing = contract.fields.filter { (key, field) -> field.isRequired && key !in value.fields && key !in given }
            .mapValues { (key, _) -> missingRequired(contract, key, at) }
        val parts = value.fields.keys.associateWith { partFor(contract, it) }
        val refused = parts.filterValues { it == null }.keys.associateWith { key ->
            Bottom(
                TreadleError(
                    ErrorCode.FIELD_NOT_ALLOWED,
                    "the host's answer gives a field ${quoted("$${at.oracle}")} does not admit",
                    at.placeOf { it is StructValue && partFor(it, key) == null },
                ).of(pathJoin(at.path, key)),
            )
        }
        (missing.values + refused.values).forEach { report(it.error) }
        // A refused field is the host's still, which no contract names (SPEC §10.3).
        val unread = missing.mapValues { (_, fault) -> Binding(Thunk.of(fault), places = FieldPlaces(span = at.span)) } +
            refused.mapValues { (key, fault) -> value.fields.getValue(key).copy(thunk = Thunk.of(fault)) }
        val fields = value.fields.mapValues { (key, field) ->
            unread[key] ?: parts[key]?.let { part ->
                if (part.isEmpty()) {
                    field
                } else {
                    field.copy(thunk = Thunk.lazy { checkedByEach(field.thunk.force(), part, at.field(key)) })
                }
            } ?: field
        } + given.mapValues { (_, taken) -> Binding(Thunk.of(taken), places = FieldPlaces(span = at.span)) } +
            missing.keys.associateWith { unread.getValue(it) }
        val ordered = LinkedHashMap<String, Binding>(fields.size)
        for (key in contract.fields.keys) fields[key]?.let { ordered[key] = it }
        for ((key, field) in fields) ordered.putIfAbsent(key, field)
        return value.copy(fields = ordered).also { held[it] = ContractPart(at.oracle, contract) }
    }

    /** The field [key] the answer at [at] lacks, which [contract] requires and gives no value: ⊥, said at the contract (SPEC §10.3). */
    private fun missingRequired(contract: StructValue, key: String, at: Checking): Bottom {
        val required = contract.fields.getValue(key).thunk.force().let { atThisMoment(it) ?: it }
        // A function declared ⊥ demands nothing, and a read of it says nothing more (SPEC §12.2).
        (required as? FunctionValue)?.let(declaredFault)?.let { return Bottom.unsaid(it.error) }
        return Bottom(
            TreadleError(
                ErrorCode.MISSING_REQUIRED,
                "the host's answer gives it no value — ${quoted("$${at.oracle}")} requires ${requirement(required)}",
                at.placeOf { (it as? StructValue)?.fields?.get(key)?.isRequired == true },
            ).of(pathJoin(at.path, key)),
        )
    }

    /** The field [key] a constant leaves out of the struct [contract] holds at [at], which waits for a run to answer it (SPEC §10.2). */
    private fun waitingForRun(contract: StructValue, key: String, at: Checking): FormulaValue =
        waitingAt(at.field(key)) { answerAtRun(contract, key, at) }

    /** A constant's part at [here], which waits for a run: what reads it is a formula, and each run reads [atRun] (SPEC §10.2, §10.3). */
    private fun waitingAt(here: Checking, atRun: () -> Value): FormulaValue {
        val read = here.keys.fold<Any, Expr>(OracleRead(here.oracle, here.span)) { base, step -> stepped(base, step, here.span) }
        return FormulaValue(read, Scope.EMPTY, here.span, path = here.path, inBody = null, answeredAtRun = atRun)
    }

    /** [base] read one [step] further, a field's key or an item's index, written at [span]. */
    private fun stepped(base: Expr, step: Any, span: Span): Expr =
        if (step is Int) Index(base, IntegerLiteral("$step", span), span) else Member(base, step as String, span, span)

    /** What a run answers for the field [key] a constant leaves out of the struct [contract] holds at [at]: the run's answer at its path,
     * held to its part of the contract, or what the contract gives it at the run (SPEC §10.2, §10.3). */
    private fun answerAtRun(contract: StructValue, key: String, at: Checking): Value {
        var here = at.root()
        var answer = moment().answers?.get(at.oracle)?.force()
        for (step in at.keys + key) {
            val within = answer ?: break
            if (within is Bottom) return failed(within, here)
            if (step is Int) {
                if (within !is ListValue) return here.fail(ErrorCode.TYPE_MISMATCH, "${valueText(within)} is not a list", within)
                answer = within.itemThunks.getOrNull(step)?.force()
                here = here.item(step)
            } else {
                if (within !is KeyedValue) return here.fail(ErrorCode.TYPE_MISMATCH, "${valueText(within)} is not a struct", within)
                answer = within.fields[step]?.thunk?.force()
                here = here.field(step as String)
            }
        }
        if (answer != null) return checkedByEach(answer, partFor(contract, key).orEmpty(), here)
        givenBy(contract.fields.getValue(key))?.let { taken -> return if (taken is FormulaValue) readFormula(taken) else taken }
        return missingRequired(contract, key, at).also { report(it.error) }
    }

    /** What the contract's [part] gives a field the answer lacks, as a claim takes what its shape gives; null where it gives no value
     * (SPEC §3.4, §10.3). */
    private fun givenBy(part: Binding): Value? {
        // What the contract gives is what is known where the answer is held: at load, a part that waits for a run gives nothing (SPEC §10.3).
        val taken = moment().meet.taking.of(atThisMoment(part.thunk.force()) ?: return null)
        return if (taken.given && !givesItself(taken)) taken.heldByClaim() else null
    }

    /** [part] as this moment knows it: at a run, a formula's value; at load, none for a formula. */
    private fun atThisMoment(part: Value): Value? = if (part !is FormulaValue) {
        part
    } else {
        try {
            readFormula(part)
        } catch (_: WaitsForRun) {
            null
        }
    }

    /** Each item gets the contract's item at its position, or the tail, checked when read (SPEC §10.3). */
    private fun checkedList(value: Value, contract: ListValue, at: Checking): Value {
        if (value !is ListValue) return at.fail(ErrorCode.TYPE_MISMATCH, "${valueText(value)} is not a list", value)
        val items = value.itemThunks.size
        val described = contract.itemThunks.size
        if (items < described || (items > described && contract.tailThunk == null)) {
            val describes = (if (contract.tailThunk != null) "at least " else "") + grouped(described)
            return at.fail(ErrorCode.CONFLICT, "it has ${counted(items, "item")}, and the contract describes $describes", value)
        }
        return value.copy(
            itemThunks = value.itemThunks.mapIndexed { index, item ->
                val part = contract.itemThunks.getOrNull(index) ?: contract.tailThunk ?: return@mapIndexed item
                Thunk.lazy { checked(item.force(), part.force(), at.item(index)) }
            },
        )
    }

    /** A scalar or a constraint the answer must meet: what the contract's error says is wrong, without its path (SPEC §10.3). */
    private fun checkedByMeet(value: Value, contract: Value, at: Checking): Value {
        val met = moment().meet.meet(contract, value)
        return when {
            met !is Bottom -> refusedInside(value, at)
            // A budget's exhaustion belongs to the whole load or run, and names no place (SPEC §11).
            met.error.code.isBudget -> met
            else -> at.fail(met.error.code, met.error.what, value)
        }
    }

    /** [value] with each ⊥ the host made that the contract does not name, said at the contract by its path (SPEC §10.3, §12.6). */
    private fun refusedInside(value: Value, at: Checking, walked: MutableMap<Value, Value> = IdentityHashMap()): Value {
        // Another load's value said what it holds (SPEC §12.6).
        if (value.span.isWritten) return value
        walked[value]?.let { return it }
        walked[value] = value
        val held = when (value) {
            is Bottom -> value.takeIf { it.reason == null }
                ?: Bottom(value.error.copy(span = at.span)).also { report(it.error) }
            is StructValue -> value.fields.mapValues { (_, field) -> field.copy(thunk = refusedInside(field.thunk, at, walked)) }
                .takeIf { fields -> fields.any { (key, field) -> field.thunk !== value.fields.getValue(key).thunk } }
                ?.let { value.copy(fields = it) } ?: value
            is ListValue -> value.itemThunks.map { refusedInside(it, at, walked) }
                .takeIf { items -> items != value.itemThunks }?.let { value.copy(itemThunks = it) } ?: value
            else -> value
        }
        return held.also { walked[value] = it }
    }

    /** [thunk] as [refusedInside] holds its value, where it is read already; a host's datum read later is said where it is read. */
    private fun refusedInside(thunk: Thunk, at: Checking, walked: MutableMap<Value, Value>): Thunk {
        if (!thunk.isForced) return thunk
        val held = thunk.force()
        return refusedInside(held, at, walked).let { if (it === held) thunk else Thunk.of(it) }
    }

    /** What a contract requires, said; a requirement ⊥ by its own fault, said where it is written, as `a value` (SPEC §12.2). */
    private fun requirement(required: Value): String = if (required is Bottom) "a value" else valueText(required, byKeys = true)

    /** What [contract] requires of its field [key]; null where it refuses the key, which only a closed shape does (SPEC §10.3). */
    private fun partFor(contract: StructValue, key: String): List<Value>? =
        requiredOf(contract, key, budget) ?: if (contract.isClosed) null else emptyList()
}

/** Whether what a contract gives reads a run: a formula that is no range, or a default or a part that is one (SPEC §10.2, §10.3). */
private fun givesFromRun(value: Value): Boolean = when (value) {
    is FormulaValue -> givesFromRun(value.body)
    is DisjunctionValue -> value.arms.any { it.isDefault && givesFromRun(it.value) }
    is ConjunctionValue -> value.parts.any(::givesFromRun)
    else -> false
}

/** Whether a formula written as [body] gives a value: anything but a range, or a disjunction with a default that does. */
private fun givesFromRun(body: Expr): Boolean = when (val written = body.ungrouped) {
    is Range -> false
    is DefaultMark -> givesFromRun(written.operand)
    is DisjunctionChain -> written.arms.any { it is DefaultMark && givesFromRun(it) }
    else -> true
}

/** Whether [value] reads a run: a formula, or a disjunction or a conjunction holding one (SPEC §10.4). */
private fun holdsFormula(value: Value): Boolean = when (value) {
    is FormulaValue -> true
    is DisjunctionValue -> value.arms.any { holdsFormula(it.value) }
    is ConjunctionValue -> value.parts.any(::holdsFormula)
    else -> false
}
