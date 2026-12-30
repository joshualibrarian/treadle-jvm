package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Loop
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.StandardLibrary
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.counted
import dev.everydaythings.treadle.host.ContractPart
import dev.everydaythings.treadle.host.HostFunctions
import dev.everydaythings.treadle.host.crosses
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.firstWritten
import dev.everydaythings.treadle.lattice.inProbe
import dev.everydaythings.treadle.lattice.outside
import dev.everydaythings.treadle.lattice.placedAt
import dev.everydaythings.treadle.lattice.requiredOf
import dev.everydaythings.treadle.number.DIVISION_BY_ZERO
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.number.whole
import dev.everydaythings.treadle.oraclePath
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.quotedKey
import dev.everydaythings.treadle.resemblance
import dev.everydaythings.treadle.syntax.AxisType
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BuiltIn
import dev.everydaythings.treadle.syntax.Call
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.EachItem
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.FloatLiteral
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.Group
import dev.everydaythings.treadle.syntax.Index
import dev.everydaythings.treadle.syntax.IntegerLiteral
import dev.everydaythings.treadle.syntax.Invalid
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.Member
import dev.everydaythings.treadle.syntax.OracleRead
import dev.everydaythings.treadle.syntax.QuantityLiteral
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.Ternary
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.syntax.children
import dev.everydaythings.treadle.syntax.fieldValuesAt
import dev.everydaythings.treadle.syntax.foldName
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.nestsNothing
import dev.everydaythings.treadle.syntax.parseUnit
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ClaimFields
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.SettlingFields
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.ValueWalk
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.answersAsBuilt
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.dataOf
import dev.everydaythings.treadle.value.dimensionText
import dev.everydaythings.treadle.value.holdsBottom
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.knownOf
import dev.everydaythings.treadle.value.leftMissing
import dev.everydaythings.treadle.value.map
import dev.everydaythings.treadle.value.orderRefusal
import dev.everydaythings.treadle.value.path
import dev.everydaythings.treadle.value.readOf
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.resolveDefault
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.writtenAt

/** A function as an error names it. */
private val FunctionValue.named: String get() = name?.let(::quoted) ?: "this function"

/** Where an error about a function points to its declaration, where one is written. */
private val FunctionValue.declared: List<TreadleError.Related>
    get() = listOfNotNull(name?.takeIf { span.isWritten }?.let { declaredHere(it, span) })

/** Where a function is applied: at [span], by [call] where the document writes it, its first argument [source] where a fold reads one. */
internal class Applied(val span: Span, val call: Expr? = null, val source: Expr? = null)

/** Expressions to values, where checking is evaluation: a document meets its schema, and a conflict is ⊥. */
internal class Evaluator(val world: World, val load: Moment) {
    /** The moment under way: the load, or one formula at a run, to which even a lazy value made at load is then charged. */
    var moment: Moment = load
        private set

    val declarations: Declarations get() = world.declarations
    val budget: Budget get() = moment.budget
    val errors: Errors get() = moment.errors
    val meet: Meet get() = moment.meet

    val literals = Literals(this)
    val operators = Operators(this)
    val meets = Meets(this)
    val formulas = Formulas(this)
    val arithmetic = Arithmetic(this)
    val quantities = Quantities(this)
    val binder = Binder(this)
    val comprehensions = Comprehensions(this)
    val folds = Folds(this)
    val hostFunctions = HostFunctions(
        moment = { moment },
        readFormula = { formula, span, written -> formulas.read(formula, span, FormulaRead.Via(written)) },
        answerShape = { function, arguments, written, span -> answerShape(function, arguments, written, span, function.role) },
    )

    /** Each claim no field holds that a read judged, once however often it is read. */
    private val judgedClaims: MutableSet<Value> = identitySet()

    /** [block] in [moment]: what it evaluates, it spends and says there. */
    fun <T> within(moment: Moment, block: () -> T): T {
        val outer = this.moment
        this.moment = moment
        try {
            return block()
        } finally {
            this.moment = outer
        }
    }

    /** [expression]'s value, outside any meet being made; a literal at [place] reads names in the whole container there (SPEC §3.5). */
    fun evaluate(written: Expr, scope: Scope, role: Role, place: Place? = null, selected: List<String> = emptyList()): Value {
        val expression = written.ungrouped
        return meet.outside { charged(expression) { evaluateNode(expression, scope, role, place, selected).writtenAt(expression.span) } }
    }

    /** [evaluate], or a formula where it reads an oracle answered only at a run: inferred, never written (SPEC §10.4). */
    fun evaluateField(written: Expr, scope: Scope, role: Role, place: Place? = null, selected: List<String> = emptyList()): Value {
        val expression = written.ungrouped
        return try {
            evaluate(expression, scope, role, place, selected)
        } catch (wait: WaitsForRun) {
            // A field read whole, by name or by selection, is the formula it holds: one value however often and however it is read (SPEC §10.4).
            val readsWhole = expression is Reference || expression is Member || expression is Index
            val readOf = wait.formula?.takeIf { readsWhole && wait.readAt == expression.span }?.written
            val path = place?.path ?: Thunk.buildingPath()
            FormulaValue(expression, scope, expression.span, role, path = path, readOf = readOf, refusing = wait.refusing)
        }
    }

    /** A term of a claim's field's chain of `&`: a range a run bounds is a formula of its own, which refuses a container at load as it does
     * across fragments (SPEC §3.3, §10.4). */
    fun evaluateTerm(term: Expr, scope: Scope, role: Role, place: Place?): Value =
        if (term is Range && role == Role.CLAIM) evaluateField(term, scope, role, place) else evaluate(term, scope, role, place)

    /** A field's chain of `&` as its [operands] meet, or a formula where a term reads an oracle answered only at a run (SPEC §3.3, §10.4). */
    fun evaluateChain(chain: Expr, operands: List<Operand>, scope: Scope, role: Role, place: Place?): Value = try {
        meet.outside { charged(chain) { meets.chained(operands, role).writtenAt(chain.span) } }
    } catch (_: WaitsForRun) {
        FormulaValue(chain, scope, chain.span, role, path = place?.path ?: Thunk.buildingPath())
    }

    /** A container literal whose [site] decides how its entries bind, its fields [named] under a path (SPEC §3.5, §7.2). */
    fun evaluateLiteral(
        literal: ContainerLiteral,
        scope: Scope,
        role: Role,
        site: LiteralSite,
        named: String? = null,
        place: Place? = null,
    ): Value = meet.outside { charged(literal) { literals.container(literal, scope, role, place, site, named) } }

    private inline fun charged(expression: Expr, node: () -> Value): Value {
        if (!budget.step()) return budget.bottom()
        // A literal is no level of depth (SPEC §11).
        if (expression.nestsNothing) return node()
        return budget.nested({ budget.bottom() }) { node() }
    }

    /** One node; [place] is for a container literal, a list or a chain of `&`, [selected] for a container literal, a list or a read of one. */
    private fun evaluateNode(expression: Expr, scope: Scope, role: Role, place: Place?, selected: List<String>): Value = when (expression) {
        is IntegerLiteral -> literals.integer(expression, role)
        is FloatLiteral -> literals.float(expression, role)
        is QuantityLiteral -> literals.quantity(expression, role)
        is StringLiteral -> literals.string(expression, scope, role)
        is TaggedLiteral -> literals.tagged(expression, scope, role)
        is Reference -> reference(expression, scope, role)
        is OracleRead -> oracle(expression, scope)
        is AxisType -> axisType(expression, role)
        is Invalid -> Bottom(expression.error)
        is ContainerLiteral -> literals.container(expression, scope, role, place, selected = selected)
        is ListLiteral -> literals.list(expression, scope, role, place, selected)
        is Unary -> operators.unary(expression, scope, role)
        is DefaultMark -> evaluate(expression.operand, scope, role)
        is MeetChain -> meets.meetOf(expression, scope, role, place, selected)
        is DisjunctionChain -> meets.disjunction(expression, scope, role, place)
        is Binary -> operators.binary(expression, scope, role)
        is Range -> operators.range(expression, scope, role)
        is Ternary -> operators.ternary(expression, scope, role)
        is Member -> member(expression, scope, role, selected)
        is Index -> index(expression, scope, role, selected)
        is Call -> call(expression, scope, role)
        is FunctionLiteral -> function(expression, scope, role).also { moment.memory?.madeAtRun(it) }
        // Reached only through a call, which applies it at the call's own span.
        is BuiltIn -> error("the built-in ${expression.name} is applied by its call")
        // Reached only through its list, which it gives its items.
        is EachItem -> error("an `each` is read by its list")
        is Group -> evaluateNode(expression.inner, scope, role, place, selected)
    }

    /** [literal]'s function, named by the path that declares it. */
    private fun function(literal: FunctionLiteral, scope: Scope, role: Role): FunctionValue =
        FunctionValue(literal.parameterNames, world.functionPaths[literal] ?: literal.name, literal.body, scope, literal.span, role)

    /** [value] with a disjunction's default taken (SPEC §3.4): one reading an oracle is read as a formula is, at [span] (SPEC §10.4). */
    fun defaulted(value: Value, span: Span): Value {
        (value as? DisjunctionValue)?.let(::readAsBottom)?.let { return it }
        val taken = resolveDefault(value)
        return if (taken is FormulaValue && taken !== value) formulas.read(taken, span, FormulaRead.Default) else taken
    }

    /** [disjunction] where reading it is ⊥: an arm's fault said where the arm holds it, or two defaults; else null (SPEC §3.4, §12.2). */
    fun readAsBottom(disjunction: DisjunctionValue): Bottom? {
        disjunction.heldFault?.let { fault ->
            meet.setAsideAsRead(Thunk.buildingPath().orEmpty(), disjunction)
            return Bottom.unsaid(fault)
        }
        return disjunction.ambiguity?.let(::Bottom)
    }

    /** An operand with its default taken (SPEC §3.4), handed to [orElse] if ⊥ or, in a shape, left open (SPEC §3.5). */
    inline fun operand(operand: Expr, scope: Scope, role: Role, span: Span, orElse: (Value) -> Nothing): Value {
        val value = defaulted(evaluate(operand, scope, role), span)
        if (value is Bottom) orElse(value)
        if (role == Role.VOCABULARY && isLeftOpen(value)) orElse(awaiting(span, role, operand to value))
        return value
    }

    /** What [thunk] holds as a read at [span] finds it: a ⊥ with no place, the host's, is placed at the first read of it (SPEC §10.3). */
    private fun placedRead(thunk: Thunk, span: Span): Value {
        val read = thunk.force()
        // In a host's meet, what the host built is said at no place, however it is read (SPEC §12.6).
        if (read !is Bottom || read.span.isWritten || read.error.code.isBudget || meet.forHost) return read
        return moment.firstReads.getOrPut(thunk) { read.placedAt(span) }
    }

    /** A formula read makes the field reading it one, not its struct; a placeless ⊥ is placed at the read. */
    fun asRead(value: Value, span: Span, written: String): Value = when (value) {
        is FormulaValue -> formulas.read(value, span, FormulaRead.Via(written))
        else -> if (meet.forHost) value else value.placedAt(span)
    }

    private fun reference(reference: Reference, scope: Scope, role: Role): Value {
        if (reference.isDefinition) return definitionReference(reference, scope)
        val found = scope.value(reference.name)
        if (found != null) {
            moment.memory?.reads(found)
            val fields = scope.claimFields(reference.name)
            val field = fields?.claimField(reference.name)
            refusedRead(reference.name, field, reference.span, fields)?.let { return it }
            val value = asRead(placedLiteral(placedRead(found, reference.span), reference.span, role), reference.span, reference.name)
            readInOwnText(found, value, reference.span)?.let { return it }
            // A field a claim leaves missing is ⊥ wherever it is read, a definition's field read in the claim included (SPEC §3.5).
            val chosen = chosenAsRead(value)
            return field?.let { missingRead(reference.name, it, chosen, reference.span) } ?: chosen
        }
        val name = quoted(reference.name)
        val unreadable = scope.unreadable(reference.name)
        return when {
            // A definition's read refused for the contract reading it notes the contract (SPEC §10.3, §12.2).
            unreadable != null -> {
                val contract = unreadable.readBy?.let { TreadleError.Related("the contract", it) }
                unknown(reference.span, "$name is not in scope ${unreadable.why}", listOfNotNull(contract))
            }
            scope.onlyGenerated(reference.name) ->
                unknown(
                    reference.span,
                    "$name is not in scope here — what decides a container's fields sees only those written under a literal name",
                )
            else -> unknown(reference.span, "$name is not in scope", hint = resemblance(reference.name))
        }
    }

    /** `$name`: the host's constant, else the run's answer; at load, a formula where only a contract declares it (SPEC §10.2). */
    private fun oracle(read: OracleRead, scope: Scope): Value {
        val written = oraclePath(read.name)
        scope.oraclesUnreadable()?.let { return unknown(read.span, "${quoted(written)} is not in scope ${it.why}") }
        val answer = world.constants[read.name] ?: moment.answers?.get(read.name)
        if (answer != null) {
            moment.memory?.reads(answer)
            return asRead(placedRead(answer, read.span), read.span, written)
        }
        if (!declarations.isOracle(read.name)) {
            val why = "no contract declares it, and the host hands nothing over for it"
            return unknown(read.span, "${quoted(written)} is not answered — $why")
        }
        if (moment.answers == null) throw WaitsForRun()
        moment.memory?.readsTheRun()
        return Bottom.of(ErrorCode.UNKNOWN_NAME, read.span, "${quoted(written)} is an oracle, and this run did not answer it")
    }

    /** `true`, `false` or `null`: a literal, placed where it is written and in the [role] it is written in (SPEC §2.3). */
    private fun placedLiteral(value: Value, span: Span, role: Role): Value = when {
        value.span.isWritten -> value
        value is BooleanValue -> value.copy(span = span, role = role)
        value is NullValue -> value.copy(span = span, role = role)
        else -> value
    }

    private fun definitionReference(reference: Reference, scope: Scope): Value {
        // Primitives first: they are not shadowable (SPEC §2.3).
        Scope.primitiveType(reference.name)?.let { return it.force() }
        // A host's tag's type is bound outside the bundle's root, where a definition of that name hides it (SPEC §8.1).
        val found = scope.definition(reference.name)
            ?: return if (reference.name in world.tags) {
                TagTypeValue(reference.name)
            } else {
                unknown(reference.span, "${quoted("#${reference.name}")} is not in scope")
            }
        // Read while generators decide its container, a definition is that container, as is one its declarations compose (SPEC §3.5).
        val composing = if (found.thunk.isForcing) found.declarations.filter { it.isForced } else listOf(found.thunk)
        composing.firstNotNullOfOrNull { SettlingFields.decidingIn(it.force()) }?.let { return it }
        val referenced = found.referenced().also { world.definitionsRead.putIfAbsent(it, found) }
        // The definition a faceted fragment's described claim is written against is that fragment's text (SPEC §6.3).
        val stamp = world.stamps[reference] ?: return placedRead(referenced, found, reference.span)
        return if (referenced is StructValue) referenced.copy(stamps = referenced.stamps + stamp, span = reference.span) else referenced
    }

    /** A definition's value with no place of its own, placed where a reference reads it as any value written there is, and the definition as
     * its provenance (SPEC §4.5): met from more than one entry, it is no value any one of them wrote. */
    private fun placedRead(value: Value, definition: Definition, span: Span): Value =
        value.writtenAt(span).also { placed -> if (placed !== value) world.definitionsRead[placed] = definition }

    /** A read of [value] while its text for a facet's key is built: a stamp adds no step, so a cycle (SPEC §3.5, §6.3, §9). */
    private fun readInOwnText(read: Thunk, value: Value, span: Span): Bottom? {
        val struct = value as? StructValue ?: return null
        val fields = knownOf(struct.fields)
        val text = struct.stamps.firstNotNullOfOrNull { stamp -> fields[stamp.key]?.takeIf { it.thunk.isForcing } } ?: return null
        return Bottom(TreadleError(Loop(listOf(Loop.Step(read.name, firstWritten(text.span, span) ?: span)))))
    }

    /** A read at [span] of a claim's field [key] no shape admits, among [siblings]: ⊥ by that refusal, said at the field, not the read (SPEC §12.2). */
    private fun refusedRead(key: String, field: Binding?, span: Span, siblings: ClaimFields? = null): Bottom? {
        val refusal = field?.refusal ?: return null
        // A field no shape admits reads its siblings as its literal writes them, so its own faults are said.
        if (siblings?.readInRefusedField(span) == true) return null
        // A field's value that reads the field itself closes a cycle of its own, in whichever contribution reads it.
        if (field.valueSpans.any { span.startsWithin(it) }) return null
        return Bottom.unsaid(refusal.refusing(key, field))
    }

    /** [value], or where it is a disjunction with no default whose arms are claims, built whole and answering every demand, that agree on
     * their data, the first of them (SPEC §3.4). */
    private fun chosenAsRead(value: Value): Value {
        if (value !is DisjunctionValue || value.ambiguity != null || value.defaults.isNotEmpty() || holdsBottom(value.arms)) return value
        if (value.arms.any { !it.thunk.isForced }) return value
        val arms = value.arms.map { it.thunk.force() }
        if (!arms.all { it.role == Role.CLAIM && it is KeyedValue && answersAsBuilt(it) }) return value
        return if (meet.taking.agree(arms.map { arm -> dataOf(arm) { _, field -> field.thunk.force() } })) arms[0] else value
    }

    /** A read at [span] of the field [key] its claim leaves missing: ⊥, with no error of its own (SPEC §3.5). */
    private fun missingRead(key: String, field: Binding, value: Value, span: Span): Value? {
        if (!field.isRequired || !value.leftMissing) return null
        return Bottom(missingAt(pathJoin(Thunk.buildingPath().orEmpty(), key), field, value, span).readingMissing(field))
    }

    /** [source] at [span], compiled under this moment's budgets, or the defaults where the standard library wrote it (SPEC §8.2, §11). */
    fun compiledPattern(source: String, span: Span): Compiled =
        budget.readingAt(span) { world.patterns.compiled(source, budget.budgets) ?: moment.patterns.compile(source, budget.budgets) }

    private fun unknown(span: Span, message: String, related: List<TreadleError.Related> = emptyList(), hint: String? = null): Value =
        Bottom.of(ErrorCode.UNKNOWN_NAME, span, message, related, hint)

    private fun axisType(type: AxisType, role: Role): Value = when (val axis = declarations[type.name]) {
        null -> Bottom.of(ErrorCode.UNKNOWN_AXIS, type.span, noAxis(type.name))
        // A facet stamps values, and is no type (SPEC §6.2): only a measure appears in a value position.
        is Axis.Facet -> Bottom.of(
            ErrorCode.TYPE_MISMATCH,
            type.span,
            "${quoted("~${type.name}")} is a facet, and no type — map its keys instead, as ${quoted("{ (~${type.name}): T }")}",
        )
        is Axis.Measure -> MeasureValue(type.name, axis.dimension, type.span, role)
    }

    /** `~name.key`, a key of the axis: a facet's, or a unit of a measure's dimension; `~name._`, any key of the axis (SPEC §6.1). */
    private fun axisKey(type: AxisType, key: String, span: Span, role: Role): Value {
        val name = type.name
        val axis = declarations[name] ?: return Bottom.of(ErrorCode.UNKNOWN_AXIS, span, noAxis(name))
        if (key == "_") return AxisKeysValue(name, (axis as? Axis.Measure)?.dimension, span, role)
        return when (axis) {
            is Axis.Facet -> if (axis.admits(key, budget)) {
                AxisKeyValue(name, key, null, span, role)
            } else {
                Bottom.of(ErrorCode.UNKNOWN_AXIS, span, "${quoted("~$name")} has no key ${quotedKey(key)}")
            }
            is Axis.Measure -> {
                val terms = parseUnit(key) ?: return quantities.unknownUnit(key, span)
                val unit = quantities.literal(Outcome.Ok(NumberValue.exactly(Ratio.ONE)), terms, key, span, role)
                if (unit is Bottom) return unit
                val dimension = (unit as? QuantityValue)?.dimension.orEmpty()
                if (unit !is QuantityValue || dimension != axis.dimension) {
                    return Bottom.of(
                        ErrorCode.UNIT_MISMATCH,
                        span,
                        "${quotedKey(key)} measures ${dimensionText(dimension)}, and ${quoted("~$name")} ${dimensionText(axis.dimension)}",
                    )
                }
                AxisKeyValue(name, unit.unit, dimension, span, role)
            }
        }
    }

    /** `base.name`; a read [selected] from it goes on past [Member.name]. */
    private fun member(member: Member, scope: Scope, role: Role, selected: List<String> = emptyList()): Value {
        (member.base.ungrouped as? AxisType)?.let { return axisKey(it, member.name, member.span, role) }
        val base =
            readUnderContract(member, scope) {
                defaulted(evaluate(member.base, scope, role, selected = listOf(member.name) + selected), member.span)
            }.let { unlessOnRing(member.base, it) }
        if (base is Bottom) return base
        // A sequence its order makes ⊥ is read as that ⊥, said where it was (SPEC §3.7, §12.2).
        (base as? SequenceValue)?.orderRefusal?.let { return Bottom.unsaid(it) }
        if (role == Role.VOCABULARY && isLeftOpen(base)) return readOfOpen(member, member.base, base, role)
        val field = (base as? KeyedValue)?.fields?.get(member.name)
        if (base !is KeyedValue || field == null) return noSuchField(base, member.name, member.span)
        return readField(base, member.name, field, role, member.span, ".${keyText(member.name)}", built = member.base.buildsWhatItReads)
    }

    /** A read of the field [key], which [base] has not; in an oracle's value, one its contract does not name (SPEC §10.3). */
    private fun noSuchField(base: Value, key: String, span: Span): Bottom =
        world.contractParts[base]?.let { part -> unnamedBy(part, key, documentWrites = false, read = null, span) }
            ?: Bottom.of(ErrorCode.UNKNOWN_NAME, span, "${baseText(base)} has no field ${quotedKey(key)}")

    /** What a read reads into, as its error names it: a container by its keys, a disjunction by why it has no one value. */
    private fun baseText(base: Value): String =
        if (base is DisjunctionValue) "a disjunction with no default" else valueText(base, byKeys = true)

    /** `base[key]`; a read [selected] from it goes on past a key written as text or an index written as digits, `[0]`. */
    private fun index(index: Index, scope: Scope, role: Role, selected: List<String> = emptyList()): Value {
        val step = when (val key = index.index.ungrouped) {
            is StringLiteral -> key.literal?.let(::foldName)
            is IntegerLiteral -> key.toBigInteger().takeIf { it.bitLength() < 31 }?.let { itemPath("", it.toInt()) }
            else -> null
        }
        val path = step?.let { listOf(it) + selected }.orEmpty()
        val base =
            unlessOnRing(
                index.base,
                readUnderContract(index, scope) {
                    defaulted(evaluate(index.base, scope, role, selected = path), index.span)
                },
            )
        if (base is Bottom) return base
        if (role == Role.VOCABULARY && isLeftOpen(base)) return readOfOpen(index, index.base, base, role)
        // A key takes its default (SPEC §3.4), and is a name however it is written (SPEC §2.1).
        val key = operand(index.index, scope, role, index.span) { return it }.let { key ->
            if (key is StringValue) key.copy(value = foldName(key.value)) else key
        }
        if (base is KeyedValue && key is StringValue) {
            base.fields[key.value]?.let { field ->
                return readField(base, key.value, field, role, index.span, "[${valueText(key)}]", built = index.base.buildsWhatItReads)
            }
        }
        return asRead(indexed(index, base, key), index.span, "[${valueText(key)}]")
    }

    /** [value], read from [expression]: the ⊥ of a claim that holds itself, which its reader does not say again (SPEC §3.2). */
    fun unlessOnRing(expression: Expr, value: Value): Value =
        if (expression.builtInPlace) value else world.containment.ringOf(value) ?: value

    /** The field [key] of [base], read as [shown] is written: `.name`, `["name"]`; in an oracle's value, only what its contract names. */
    private fun readField(base: KeyedValue, key: String, field: Binding, role: Role, span: Span, shown: String, built: Boolean): Value {
        // A claim no field holds is judged where it is read, so what it reads of it is said there (SPEC §3.5).
        judgedAtRead(base, span, built = built)
        if (base.role == Role.CLAIM) refusedRead(key, field, span)?.let { return it }
        val read = readOf(base, field, meet.taking::of).let { if (it is Bottom) placedRead(field.thunk, span) else it }
        world.contractParts[base]?.let { part -> unnamedBy(part, key, field.span.isWritten, read, span)?.let { return it } }
        val value = asRead(read, span, shown)
        readInOwnText(field.thunk, value, span)?.let { return it }
        val chosen = chosenAsRead(value)
        return (if (role == Role.CLAIM && base.role == Role.CLAIM) missingRead(key, field, chosen, span) else null) ?: chosen
    }

    /** Whether [claim], held by no field, is judged at its read at [span], where its refusals and demands are said (SPEC §3.5, §12.2). */
    fun judgedAtRead(claim: Value, span: Span, readBy: String = Thunk.buildingPath().orEmpty(), built: Boolean = false): Boolean {
        if (claim !is KeyedValue) return false
        val path = claim.path
        // Built by the read's own expression, or in the very field that reads it, it is no field's value but the read's.
        if (claim.role != Role.CLAIM || !built && path != null && path != readBy) return false
        if (!judgedClaims.add(claim)) return true
        for ((key, field) in claim.fields) {
            // Once for each read: the same field read twice is two faults, each said under its reader (SPEC §3.5, §12.2).
            field.refusal?.let { errors.report(it.refusing(key, field).atRead(pathJoin(readBy, key))) }
        }
        for ((key, field) in claim.fields) {
            if (field.refusal != null || !field.isRequired) continue
            val value = field.thunk.force()
            if (value.leftMissing) errors.report(missingAt(pathJoin(readBy, key), field, value, span))
        }
        return true
    }

    /** [container]'s fields as a read sees them, in order, without those ⊥ to a read or declared and unfilled (SPEC §3.2, §4.2, §7.2). */
    fun fieldsAsRead(container: KeyedValue): Sequence<Pair<String, Thunk>> {
        val part = world.contractParts[container]
        return container.fields.asSequence().filter { (key, field) ->
            val refused = container.role == Role.CLAIM && field.refusal != null
            val unnamed = part != null && unnamedBy(part, key, field.span.isWritten, read = null, field.span) != null
            !refused && !unnamed && !((field.isUnfilled || container.role == Role.VOCABULARY) && !field.thunk.force().answers) &&
                world.containment.ringOf(readOf(container, field, meet.taking::of)) == null
        }.map { (key, field) -> key to field.thunk }
    }

    /** A read of [key] in [part]'s value: ⊥ unless the contract or the document names it; else its part, kept for [read] (SPEC §10.3). */
    private fun unnamedBy(part: ContractPart, key: String, documentWrites: Boolean, read: Value?, span: Span): Bottom? {
        val containers = containersOf(part.shape).ifEmpty { return null }
        val required = containers.mapNotNull { requiredOf(it, key, budget) }.ifEmpty { null }?.flatten()
        if (required == null) return if (documentWrites) null else notNamed(part.oracle, key, span)
        if (read is KeyedValue && required.isNotEmpty()) {
            world.contractParts.putIfAbsent(read, ContractPart(part.oracle, required.reduce { left, right -> meet.meet(left, right) }))
        }
        return null
    }

    /** The containers [shape] holds a value to, whose names a read may read: itself, its arms or its parts (SPEC §3.4); else none. */
    private fun containersOf(shape: Value): List<KeyedValue> = when (val taken = resolveDefault(shape)) {
        is KeyedValue -> listOf(taken)
        is DisjunctionValue -> taken.arms.flatMap { containersOf(it.thunk.force()) }
        is ConjunctionValue -> taken.parts.flatMap(::containersOf)
        else -> emptyList()
    }

    private fun notNamed(oracle: String, key: String, span: Span): Bottom = Bottom.of(
        ErrorCode.UNKNOWN_NAME,
        span,
        "${quoted("$" + oracle)} names no field ${quotedKey(key)} — a document reads only what a contract names",
    )

    /** A read into what a shape leaves open: no value yet, awaiting what its receiver awaits (SPEC §3.5). */
    private fun readOfOpen(read: Expr, receiver: Expr, base: Value, role: Role): Value =
        if (base is Awaiting) Awaiting(base.names, span = read.span, role = role) else awaiting(read.span, role, receiver to base)

    /** What [access] reads into; if it waits for a run, ⊥ already if it reads a field an oracle's contract does not name (SPEC §10.3). */
    private inline fun readUnderContract(access: Expr, scope: Scope, base: () -> Value): Value = try {
        base()
    } catch (wait: WaitsForRun) {
        (waitingRead(access, scope) as? WaitingRead.Refused)?.refusal ?: throw wait
    }

    /** The shape [read], waiting for a run, is held to by the contract of the oracle it reads; null where none holds it (SPEC §10.3). */
    fun contractShapeOf(read: Expr, scope: Scope): Value? = (waitingRead(read, scope) as? WaitingRead.Held)?.part?.shape

    /** What a read waiting for a run is held to at load: the contract of the oracle it reads, through what is read of it (SPEC §10.3). */
    private sealed interface WaitingRead {
        class Held(val part: ContractPart, val written: List<Expr>) : WaitingRead

        class Refused(val refusal: Bottom) : WaitingRead
    }

    /** [read] as a read waiting for a run sees it: an oracle's value, what is read of one, or a function's answer; else null. */
    private fun waitingRead(read: Expr, scope: Scope, arguments: Arguments? = null): WaitingRead? = when (read) {
        is Reference -> when {
            read.isDefinition -> null
            arguments != null && read.name in arguments.written -> waitingRead(arguments.written.getValue(read.name), arguments.scope)
            else -> nameRead(read.name, scope)
        }
        is OracleRead -> declarations.contracts[read.name]?.let { WaitingRead.Held(ContractPart(read.name, it), emptyList()) }
        is Member -> waitingRead(read.base, scope, arguments)?.field(read.name, read.span)
            ?: writtenRead(fieldValuesAt(read.base, read.name), scope, arguments)
        is Index -> when (val key = keyAtLoad(read.index, scope)) {
            is StringValue -> foldName(key.value).let { name ->
                waitingRead(read.base, scope, arguments)?.let { it.refusingIndex(key, read.span) ?: it.field(name, read.span) }
                    ?: writtenRead(fieldValuesAt(read.base, name), scope, arguments)
            }
            is NumberValue -> {
                val held = waitingRead(read.base, scope, arguments)
                held?.refusingIndex(key, read.span) ?: key.whole?.takeIf { it.bitLength() < 31 }?.toInt()?.let { at ->
                    held?.item(at) ?: writtenRead(itemsAt(read.base, at), scope, arguments)
                }
            }
            else -> null
        }
        is Call -> (waitingRead(read.base, scope, arguments) as? WaitingRead.Held)?.let { held -> answerShape(held, read, scope) }
        is MeetChain -> writtenRead(meetOperands(read), scope, arguments)
        is Group -> waitingRead(read.inner, scope, arguments)
        else -> null
    }

    /** What the meet of [terms] holds, as a read waiting for a run sees it: what the oracles they read hold, and what the rest write. */
    private fun writtenRead(terms: List<Expr>, scope: Scope, arguments: Arguments?): WaitingRead? {
        val reads = terms.map { waitingRead(it, scope, arguments) }
        reads.firstOrNull { it is WaitingRead.Refused }?.let { return it }
        val held = reads.filterIsInstance<WaitingRead.Held>().ifEmpty { return null }
        val written = held.flatMap { it.written } + terms.filterIndexed { index, _ -> reads[index] == null }
        val part = held.singleOrNull()?.part ?: ContractPart(held.first().part.oracle, ConjunctionValue(held.map { it.part.shape }))
        return WaitingRead.Held(part, written)
    }

    /** What [list]'s literals write at [index], through a chain of `&`. */
    private fun itemsAt(list: Expr, index: Int): List<Expr> =
        meetOperands(list).mapNotNull { (it as? ListLiteral)?.let { literal -> literal.items.getOrNull(index) ?: literal.tail } }

    /** A call's arguments, each a parameter's, as written in the caller's [scope]. */
    private class Arguments(val written: Map<String, Expr>, val scope: Scope) {
        fun without(names: List<String>): Arguments = if (names.none { it in written }) this else Arguments(written - names.toSet(), scope)
    }

    /** In a call waiting for a run, its body's read of an argument reading an oracle, judged at load as the argument is (SPEC §10.3). */
    private fun argumentReadUnnamed(function: FunctionValue, call: Call, scope: Scope): Bottom? {
        if (function.host != null || function.parameters.size != call.arguments.size) return null
        val unread = ArrayDeque<Pair<Expr, Arguments>>()
        unread.add(function.body to Arguments(function.parameters.zip(call.arguments).toMap(), scope))
        while (unread.isNotEmpty()) {
            val (read, arguments) = unread.removeLast()
            if (read is Member || read is Index) {
                (waitingRead(read, function.scope, arguments) as? WaitingRead.Refused)?.let { return it.refusal }
            }
            // A function written in the body binds parameters of its own, which hide the arguments they name.
            val inner = if (read is FunctionLiteral) arguments.without(read.parameters.map { it.name }) else arguments
            read.children().forEach { unread.add(it to inner) }
        }
        return null
    }

    /** What [name] holds, as a read waiting for a run sees it: an oracle's value, held by its contract, or what a formula reads. */
    private fun nameRead(name: String, scope: Scope): WaitingRead? {
        val value = scope.value(name)?.takeIf { it.isForced }?.force() ?: return null
        world.contractParts[value]?.let { return WaitingRead.Held(it, emptyList()) }
        return (value as? FormulaValue)?.let { waitingRead(it.body, it.scope) }
    }

    /** ⊥ where [shape] gives no function to call: a datum, a constraint or a container, whatever a host answers (SPEC §10.3). */
    private fun notCallable(shape: Value, span: Span): Bottom? =
        resolveDefault(shape).takeIf(::givesNoFunction)?.let { typeError(span, "${valueText(it)} is not a function") }

    private fun givesNoFunction(shape: Value): Boolean = when (shape) {
        is TypeValue -> shape.type != PrimitiveType.FUNCTION
        is ConjunctionValue -> shape.parts.any(::givesNoFunction)
        is ScalarValue, is ConstraintValue, is KeyedValue, is ListValue -> true
        is DisjunctionValue -> shape.arms.all { givesNoFunction(it.thunk.force()) }
        else -> false
    }

    /** A datum or a constraint a contract holds a value to, which no read of a field or an item can find in (SPEC §10.3). */
    private fun holdsNoParts(shape: Value): Boolean = when (shape) {
        is ConjunctionValue -> shape.parts.any(::holdsNoParts)
        is ScalarValue, is ConstraintValue, is FunctionValue -> true
        is DisjunctionValue -> shape.arms.all { holdsNoParts(it.thunk.force()) }
        else -> false
    }

    /** ⊥ where what this holds takes no index [key]: no list for a number, a list for a text, or no whole number (SPEC §10.3). */
    private fun WaitingRead.refusingIndex(key: Value, span: Span): WaitingRead.Refused? {
        val held = when (this) {
            is WaitingRead.Refused -> return this
            is WaitingRead.Held -> this
        }
        val shape = resolveDefault(held.part.shape)
        val refusal = when {
            key is NumberValue && key.whole == null -> "a list index is a whole number, not ${valueText(key)}"
            key is NumberValue && (holdsNoParts(shape) || shape is KeyedValue) || key !is NumberValue && shape is ListValue ->
                "${valueText(shape)} cannot be indexed by ${valueText(key)}"
            else -> return null
        }
        return WaitingRead.Refused(typeError(span, refusal))
    }

    /** The item at [index] of what this holds, as its contract's list describes it; null where the contract holds no list. */
    private fun WaitingRead.item(index: Int): WaitingRead? = when (this) {
        is WaitingRead.Refused -> this
        is WaitingRead.Held -> (resolveDefault(part.shape) as? ListValue)?.let { list ->
            (list.itemThunks.getOrNull(index) ?: list.tailThunk)?.let { item ->
                WaitingRead.Held(ContractPart(part.oracle, item.force()), written.flatMap { itemsAt(it, index) })
            }
        }
    }

    /** The field [key] of what this holds, ⊥ where neither its contract nor the document names it, or it holds no fields. */
    private fun WaitingRead.field(key: String, span: Span): WaitingRead = when (this) {
        is WaitingRead.Refused -> this
        is WaitingRead.Held -> {
            val taken = resolveDefault(part.shape)
            val written = written.flatMap { fieldValuesAt(it, key) }
            val containers = containersOf(part.shape)
            val required = containers.mapNotNull { requiredOf(it, key, budget) }.ifEmpty { null }?.flatten()
            val shape = required?.reduceOrNull { left, right -> meet.meet(left, right) } ?: Top(span = span)
            when {
                written.isEmpty() && (holdsNoParts(taken) || taken is ListValue) -> WaitingRead.Refused(noSuchField(taken, key, span))
                required != null || containers.isEmpty() || written.isNotEmpty() -> WaitingRead.Held(
                    ContractPart(part.oracle, shape),
                    written,
                )
                else -> WaitingRead.Refused(notNamed(part.oracle, key, span))
            }
        }
    }

    /** A key known at load; null where it waits too. */
    private fun keyAtLoad(key: Expr, scope: Scope): Value? = try {
        resolveDefault(evaluate(key, scope, Role.CLAIM))
    } catch (_: WaitsForRun) {
        null
    }

    /** What a call of the contract's function [held] gives: its body read with the arguments, as each answer is held (SPEC §10.3). */
    private fun answerShape(held: WaitingRead.Held, call: Call, scope: Scope): WaitingRead? {
        notCallable(held.part.shape, call.span)?.let { return WaitingRead.Refused(it) }
        val function = resolveDefault(held.part.shape) as? FunctionValue ?: return null
        if (!function.takes(call.arguments.size)) return null
        val shape = answerHeldTo(function, call.arguments.map { evaluateField(it, scope, Role.CLAIM) }, call) ?: return null
        return WaitingRead.Held(ContractPart(held.part.oracle, shape), emptyList())
    }

    /** The shape the contract's [function] holds an answer to [call] with [arguments] to: its body, read with them (SPEC §10.3). */
    private fun answerHeldTo(function: FunctionValue, arguments: List<Value>, call: Call): Value? = try {
        answerShape(function, arguments, call.arguments, call.span, Role.VOCABULARY)
    } catch (_: WaitsForRun) {
        null
    }

    /** The shape a contract's [function] gives an answer to [arguments]: each declaration's body read with them, met (SPEC §10.3). */
    private fun answerShape(function: FunctionValue, arguments: List<Value>, written: List<Expr?>, span: Span, role: Role): Value =
        function.everyDeclaration.map { applied(it, arguments, written, span, role) }.reduce { shape, next -> meet.meet(shape, next) }

    /** A call that waits for a run, judged at load as any call by its contract, count and arguments; null where it waits (SPEC §10.4). */
    private fun refusedAtLoad(call: Call, scope: Scope, role: Role): Value? {
        val read = waitingRead(call.base, scope)
        if (read is WaitingRead.Refused) return read.refusal
        val shape = (read as? WaitingRead.Held)?.part?.shape
        shape?.let { notCallable(it, call.span) }?.let { return it }
        val function = shape?.let { resolveDefault(it) as? FunctionValue }
        function?.let { refusedCall(it, call.arguments.size, call.span, "this call") }?.let { return it }
        val arguments = call.arguments.map { written -> evaluateField(written, scope, role).also { if (it is Bottom) return it } }
        if (function == null) return null
        // What cannot cross to the host is refused at load; an argument a shape leaves open is no data yet (SPEC §3.5, §10.3).
        arguments.firstOrNull { it !is FormulaValue && !crosses(it) && !(role == Role.VOCABULARY && holdsLeftOpen(it)) }?.let { argument ->
            return Bottom(
                TreadleError(
                    ErrorCode.TYPE_MISMATCH,
                    "the host takes data, and ${valueText(argument)} is not data",
                    call.span,
                ).of(readPath(call.base)),
            )
        }
        // The body is read at load too: its faults are the contract's own, said where written, named by its reader (SPEC §12.2).
        answerHeldTo(function, arguments, call)?.let { reportFaultsIn(it, Thunk.buildingPath().orEmpty()) }
        return null
    }

    /** The path [read] reads by, `$fx.rate`, where it is written as names. */
    private fun readPath(read: Expr): String? = when (read) {
        is Reference -> read.name
        is OracleRead -> oraclePath(read.name)
        is Member -> readPath(read.base)?.let { pathJoin(it, read.name) }
        is Group -> readPath(read.inner)
        else -> null
    }

    /** Reports each ⊥ [shape] holds where it is written, read at [path]: the contract's own faults, each said once (SPEC §12.2). */
    private fun reportFaultsIn(shape: Value, path: String) {
        val walk = ValueWalk(budget)
        fun visit(value: Value) {
            when (value) {
                is Bottom -> if (value.span.isWritten && !value.error.code.isBudget) errors.report(value.error)
                is KeyedValue -> value.fields.values.forEach { walk.into(it.thunk.force(), visit = ::visit) }
                is ListValue -> (value.itemThunks + listOfNotNull(value.tailThunk)).forEach { walk.into(it.force(), visit = ::visit) }
                else -> Unit
            }
        }
        walk.into(shape, isRoot = true, visit = ::visit)
    }

    private fun indexed(index: Index, base: Value, key: Value): Value = when {
        base is ListValue && key is NumberValue -> when (val whole = key.whole) {
            null -> typeError(index.span, "a list index is a whole number, not ${valueText(key)}")
            // toInt() keeps the low 32 bits; only an index that fits is looked up.
            else -> whole.takeIf { it.bitLength() < 31 }?.let { base.itemThunks.getOrNull(it.toInt())?.force() }
                ?: Bottom.of(ErrorCode.OUT_OF_RANGE, index.span, "index ${valueText(key)} is outside ${valueText(base)}")
        }
        // One it has is read by [index] before this.
        base is KeyedValue && key is StringValue -> noSuchField(base, key.value, index.span)
        else -> typeError(index.span, "${valueText(base)} cannot be indexed by ${valueText(key)}")
    }

    private fun call(call: Call, scope: Scope, role: Role): Value {
        // A default is taken when the disjunction is called (SPEC §3.4): `h(1)` with `h: *f | g`.
        val callee = try {
            defaulted(evaluate(call.base, scope, role), call.span)
        } catch (wait: WaitsForRun) {
            return refusedAtLoad(call, scope, role) ?: throw wait
        }
        if (callee is Bottom) return callee
        if (callee !is FunctionValue) return typeError(call.span, "${valueText(callee)} is not a function")
        refusedCall(callee, call.arguments.size, call.span, "this call")?.let { return it }
        // Applied at the call, so a built-in's refusal is said at the document's line, not the library's (SPEC §5.4).
        if (callee.host == null && callee.body is BuiltIn) return builtInCall(callee.body.name, call, scope, role)
        reentered(callee, call.span)?.let { return it }
        // Arguments are eager, so a call's cost is visible at the call.
        val arguments = ArrayList<Value>(call.arguments.size)
        for (written in call.arguments) {
            val argument = try {
                evaluate(written, scope, role)
            } catch (wait: WaitsForRun) {
                return argumentReadUnnamed(callee, call, scope) ?: throw wait
            }
            if (argument is Bottom) return argument
            arguments += argument
        }
        return applied(callee, arguments, call.arguments, call.span, role)
    }

    /** [function], or the function a formula gave, called by the host with [arguments] as a call the document writes is (SPEC §10.4). */
    fun calledByHost(function: Value, arguments: List<Value>): Value {
        val callee = defaulted(function, Span.SYNTHETIC)
        if (callee is Bottom) return callee
        if (callee !is FunctionValue) return typeError(Span.SYNTHETIC, "the host calls ${valueText(callee)}, which is not a function")
        return appliedBy("the host", callee, arguments, Applied(Span.SYNTHETIC), Role.CLAIM)
    }

    /** [function] applied by [caller] to [arguments] where [at] says, as a call of it is (SPEC §7.1, §7.5). */
    fun appliedBy(caller: String, function: FunctionValue, arguments: List<Value>, at: Applied, role: Role): Value {
        refusedCall(function, arguments.size, at.span, caller)?.let { return it }
        reentered(function, at.span)?.let { return it }
        return applied(function, arguments, List(arguments.size) { at.call }, at.span, role, at.call)
    }

    /** [function] given [arguments], each as [written] writes it if it does: the host's answer, or its body run (SPEC §7.1, §10.2). */
    fun applied(function: FunctionValue, arguments: List<Value>, written: List<Expr?>, span: Span, role: Role, call: Expr? = null): Value {
        val builtIn = (function.body as? BuiltIn)?.takeIf { function.host == null }
        if (builtIn != null) return builtInApplied(builtIn.name, arguments, Applied(span, call), role)
        function.host?.let { hosted ->
            // In a shape, an argument read from what it leaves open is no data yet: the call has no value, and is no error (SPEC §3.5).
            if (role == Role.VOCABULARY && arguments.any(::holdsLeftOpen)) {
                return awaiting(span, role, *arguments.indices.map { written[it] to arguments[it] }.toTypedArray())
            }
            return hostFunctions.answer(function, hosted, arguments, written, span)
        }
        // In the order written, so a run never depends on hashing.
        val bindings = LinkedHashMap<String, Thunk>(function.parameters.size)
        for ((index, parameter) in function.parameters.withIndex()) {
            // `_` binds nothing: an argument the function does not read (SPEC §2.3).
            if (parameter != "_") bindings[parameter] = Thunk.of(arguments[index])
        }
        val memory = moment.memory
        memory?.begin(function, function.body, arguments, role)?.let { return it }
        val callStack = moment.callStack
        callStack.add(function)
        var computed: Value? = null
        val result = try {
            Thunk.inBody(function.body.span) { evaluate(function.body, function.scope.child(bindings), role) }.also { computed = it }
        } finally {
            callStack.removeAt(callStack.size - 1)
            memory?.end(computed)
        }
        // What the library's text refuses of a document's argument is said at the document's call, of the function (SPEC §12.2, §12.5).
        if (result is Bottom && StandardLibrary.wrote(result.error.span) && !StandardLibrary.wrote(span) && span.isWritten) {
            val related = result.error.related.filterNot { StandardLibrary.wrote(it.span) }
            return Bottom(result.error.ledBy(function.named).copy(span = span, related = related, body = Thunk.bodyRead()))
        }
        // What the body awaits of a parameter, the call awaits of the argument (SPEC §3.5).
        val awaiting = result as? Awaiting ?: return result
        return awaiting.copy(
            names = awaiting.names.flatMapTo(linkedSetOf()) { name ->
                if (name !in bindings) return@flatMapTo setOf(name)
                val index = function.parameters.indexOf(name)
                awaitedBy(written[index], arguments[index])
            },
        )
    }

    /** What a contract's [function] answers whatever it is given, where that is ⊥: its body with its parameters left open (SPEC §10.3). */
    fun declaredFault(function: FunctionValue): Bottom? {
        val open = function.parameters.map { Top(span = Span.SYNTHETIC) }
        val shape = meet.inProbe { applied(function, open, open.map { null }, Span.SYNTHETIC, Role.VOCABULARY) }
        return (shape as? Bottom)?.takeUnless { it.error.code.isBudget }
    }

    /** Why [function] cannot be called with the [count] arguments [caller] passes: it is on a call-graph cycle, or takes another number. */
    private fun refusedCall(function: FunctionValue, count: Int, span: Span, caller: String): Value? {
        // A function on a call-graph cycle is itself ⊥, so its call says nothing of its own (SPEC §7.1, §12.2).
        world.recursion[function.body]?.let { return Bottom(it) }
        if (function.takes(count)) return null
        val takes = counted(function.parameters.size, "argument")
        return Bottom.of(ErrorCode.ARITY, span, "${function.named} takes $takes, and $caller passes $count", function.declared)
    }

    /** A call of [function] while it applies: recursion through a function value, which the load's [CallGraph] cannot see (SPEC §7.1). */
    private fun reentered(function: FunctionValue, span: Span): Value? = if (moment.callStack.none { it.body === function.body }) {
        null
    } else {
        Bottom.of(ErrorCode.RECURSION, span, "this call re-enters ${function.named}", function.declared)
    }

    /** A built-in's call: `math.sum` or `math.fold` (SPEC §7.5), or a primitive, its argument taking its default. */
    private fun builtInCall(name: String, call: Call, scope: Scope, role: Role): Value = when (val builtIn = MathBuiltIn.named(name)) {
        is MathBuiltIn.Iterating -> folds.apply(builtIn, call, scope, role)
        is MathBuiltIn.OfOne -> primitive(builtIn, operand(call.arguments.single(), scope, role, call.span) { return it }, call.span, role)
    }

    /** A built-in applied to [arguments] at [call], each taking its default as [builtInCall]'s does. */
    private fun builtInApplied(name: String, arguments: List<Value>, at: Applied, role: Role): Value {
        val given = arguments.map { argument -> defaulted(argument, at.span).also { if (it is Bottom) return it } }
        return when (val builtIn = MathBuiltIn.named(name)) {
            is MathBuiltIn.Iterating -> folds.applied(builtIn, given, Applied(at.span, at.call, source = at.call), role)
            is MathBuiltIn.OfOne -> primitive(builtIn, given.single(), at.span, role)
        }
    }

    /** A primitive of [argument] at [span]: made exact (SPEC §5.3), or answered by fdlibm (SPEC §5.4). */
    private fun primitive(builtIn: MathBuiltIn.OfOne, argument: Value, span: Span, role: Role): Value {
        val result = when (builtIn) {
            is MathBuiltIn.Exact -> builtIn.apply(argument, budget, span, role)
            is MathBuiltIn.Primitive -> builtIn.apply(argument).map { it.copy(span = span, role = role) }
        }
        return when (result) {
            is Outcome.Ok -> result.value
            is Outcome.Refused -> result.bottomAt(span)
        }
    }

    /** A computed number as a value at [span]: an exact one sized against the budget as it is made, a refusal said there. */
    fun sized(number: Outcome<NumberValue>, span: Span, role: Role): Value = when (number) {
        is Outcome.Refused -> refused(number, span)
        is Outcome.Ok -> {
            val exact = number.value.exact
            if (exact == null || budget.number(exact.bitLength)) number.value.copy(span = span, role = role) else budget.bottom()
        }
    }

    /** A computation's refusal, said at [span]. */
    fun refused(refusal: Outcome.Refused, span: Span): Value =
        if (refusal == DIVISION_BY_ZERO) divideByZero(span) else refusal.bottomAt(span)
}

/** A value of a kind an expression does not take, said at [span]. */
internal fun typeError(span: Span, message: String): Bottom = Bottom.of(ErrorCode.TYPE_MISMATCH, span, message)

/** An operator's [why] at [span] for an operand [written] in [scope] that is no value yet, naming the declaration a name it reads finds (SPEC §3.5). */
internal fun unsettledRead(span: Span, why: String, written: Expr?, scope: Scope?): Bottom {
    val capture = (written?.ungrouped as? Reference)?.takeUnless {
        it.isDefinition
    }?.let { capturedBy(it.name, scope?.claimField(it.name)) }
    return Bottom.of(ErrorCode.TYPE_MISMATCH, span, why, listOfNotNull(capture?.declaration), capture?.found)
}

/** `/` or `%` by zero (SPEC §5.3): said where it is written, once, however often it is evaluated. */
internal fun divideByZero(span: Span): Value = Bottom.of(ErrorCode.OUT_OF_RANGE, span, "division by zero")

/** Whether this builds the value it reads, as a literal, a meet, a call or a read of one does, which no field holds (SPEC §3.5). */
internal val Expr.buildsWhatItReads: Boolean
    get() = when (this) {
        is Reference, is OracleRead -> false
        is Member -> base.buildsWhatItReads
        is Index -> base.buildsWhatItReads
        is Group -> inner.buildsWhatItReads
        else -> true
    }

/** Built from literals alone where it is read: held by nothing, so no ring runs through it, and a read reads no more (SPEC §3.2, §7.4). */
private val Expr.builtInPlace: Boolean
    get() = when (val written = ungrouped) {
        is ContainerLiteral, is ListLiteral -> true
        is MeetChain -> written.operands.all { it.builtInPlace }
        else -> false
    }
