package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.ONLY_WRITTEN_EDITS
import dev.everydaythings.treadle.REPLACE_WITH_EDIT
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.Term
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.counted
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BinaryOp
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.INSTANT_TAG
import dev.everydaythings.treadle.syntax.NumberLiteral
import dev.everydaythings.treadle.syntax.QuantityLiteral
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.ConstraintValue
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FieldPlaces
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.ScalarValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.declares
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.orderRefusal
import dev.everydaythings.treadle.value.refusal
import dev.everydaythings.treadle.value.replaceable
import dev.everydaythings.treadle.value.saidByClaim
import dev.everydaythings.treadle.value.valueText
import dev.everydaythings.treadle.value.withRole
import java.util.IdentityHashMap

/** What the meets of one load learn of its values, whichever meet learns it; a run's or a host's meet reads its load's beside its own. */
internal class MeetMemory(charged: () -> Budget, private val parent: MeetMemory? = null) {
    /** What each set of shapes composed into, in a probe or not: one value however grouped or ordered (SPEC §3.2). */
    private val compositions = hashMapOf<Composition, Value>()

    /** Shapes being met, by any meet of this memory, each with the thunk forced as it began: met again meanwhile, the pair is deferred (SPEC §3.2). */
    val pairsBeingMet = hashMapOf<ShapePair, Thunk?>()

    /** What each container before an edit still constrains, worked out once so a shape that holds itself comes to one value (SPEC §9). */
    private val constrained = IdentityHashMap<Value, Value>()

    /** A memory that reads this one's and keeps what it learns apart from it. */
    fun apart(charged: () -> Budget): MeetMemory = MeetMemory(charged, this)

    fun constrainedOf(container: Value): Value? = constrained[container] ?: parent?.constrainedOf(container)

    fun constrained(container: Value, beneath: Value) {
        constrained[container] = beneath
    }

    /** The shapes each composition was made of, each once, in order: what a composition of it is made of in its place. */
    private val madeOf = IdentityHashMap<Value, List<Value>>()

    /** What the shapes [values] composed into, in a probe where [probing], where they have: one value however often, and however grouped
     * or ordered, they are reached (SPEC §3.2). */
    fun folded(values: List<Value>, probing: Boolean): Value? = composed(Composition(shapesOf(values), probing))

    fun folded(values: List<Value>, probing: Boolean, made: Value) {
        // A ⊥ is a fault said where it is folded, at each place (SPEC §12.2).
        if (made is Bottom) return
        compositions[Composition(shapesOf(values), probing)] = made
        made(made, values)
    }

    private fun composed(composition: Composition): Value? = compositions[composition] ?: parent?.composed(composition)

    /** The shapes [values] are made of, each once, in order: each composition's own, else the value itself. */
    private fun shapesOf(values: List<Value>): List<Value> {
        val seen = identitySet<Value>()
        return values.flatMap(::madeOf).filter(seen::add)
    }

    /** The shapes [value] was made of, each once: its own where a meet made it of none. */
    fun madeOf(value: Value): List<Value> = madeOf[value] ?: parent?.madeOf(value) ?: listOf(value)

    /** Notes that [made] was made of [values], a value written against each shape they are made of (SPEC §9, §12.6). */
    fun made(made: Value, values: List<Value>) {
        val shapes = shapesOf(values)
        if (shapes.none { it === made }) madeOf[made] = shapes
    }

    /** A composition by the shapes it is made of, compared by identity, and whether a probe made it. */
    private class Composition(private val shapes: List<Value>, val probing: Boolean) {
        override fun equals(other: Any?): Boolean = other is Composition && other.probing == probing && other.shapes.size == shapes.size &&
            shapes.all { shape -> other.shapes.any { it === shape } }

        override fun hashCode(): Int = shapes.sumOf { System.identityHashCode(it) } * 31 + probing.hashCode()
    }
}

/** An unordered identity pair of shapes: two self-describing shapes are met once, not unfolded (SPEC §3.2). */
internal class ShapePair(val left: Value, val right: Value) {
    override fun equals(other: Any?): Boolean =
        other is ShapePair && ((other.left === left && other.right === right) || (other.left === right && other.right === left))

    override fun hashCode(): Int = System.identityHashCode(left) xor System.identityHashCode(right)
}

/** A value set aside, judged at [path] once the load is whole; a fault it holds is said there only where [ownsPath] (SPEC §12.2). */
internal class SetAside(val thunk: Thunk, val path: String, val ownsPath: Boolean)

/** Which question the meet asks, read off the two operands' roles alone (SPEC §3.3's table). */
internal enum class Rule {
    /** vocabulary ⊓ vocabulary: the combined shape, admitting the union of what either names. */
    COMPOSE,

    /** claim ⊓ vocabulary: does the claim satisfy the shape? Strict, since a stray field there is a typo. */
    CONFORM,

    /** claim ⊓ claim: what two fragments say together; neither is a shape, so closedness is not asked. */
    CO_AUTHOR,
    ;

    companion object {
        fun of(left: Role, right: Role): Rule = when {
            left == Role.VOCABULARY && right == Role.VOCABULARY -> COMPOSE
            left == Role.CLAIM && right == Role.CLAIM -> CO_AUTHOR
            else -> CONFORM
        }
    }
}

/** Which operand of a meet: the earlier, written on the left, or the later. */
internal enum class Side {
    LEFT,
    RIGHT,
    ;

    val other: Side get() = if (this == LEFT) RIGHT else LEFT
}

/** What the document writes, as a meet asks it. */
internal interface Written {
    /** Whether [place] lies in an edit the document writes, whose data no `=` replaces: it replaces already (SPEC §9). */
    fun inEdit(place: Span): Boolean

    /** Whether each of [terms] is written in the text of the definition that writes the field at [path] (SPEC §12.2). */
    fun byDefinition(path: String, terms: Set<Term>): Boolean

    companion object {
        val NOTHING: Written = object : Written {
            override fun inEdit(place: Span): Boolean = false

            override fun byDefinition(path: String, terms: Set<Term>): Boolean = false
        }
    }
}

/** `&`, the lattice meet: one algorithm for the three rules of SPEC §3.3. */
internal class Meet(
    /** The budget of the moment that forces it: a meet made at load and read at a run or a host's meet is charged there (SPEC §11). */
    val charged: () -> Budget,
    /** How two arms' fields are read to compare them: never closing a cycle (SPEC §3.4). */
    val readToCompare: (Thunk) -> Value? = { thunk -> Thunk.comparing { thunk.force() } },
    /** The facets the bundle declares, which name the keys of text given for some (SPEC §6.3). */
    val facets: () -> List<Axis.Facet> = { emptyList() },
    /** What meets of contributions set aside, still judged, each at its field's path, read only once the load is whole (SPEC §9, §12.2). */
    val setAside: MutableList<SetAside> = arrayListOf(),
    /** What the meets of one load learn of its values, shared by each of its meets. */
    val memory: MeetMemory = MeetMemory(charged),
    /** What the document writes, as a meet asks it. */
    val written: Written = Written.NOTHING,
    /** A host's meet, which writes no field: it offers no edit, and what it finds in a value with no place is said at none (SPEC §12.6). */
    val forHost: Boolean = false,
) {
    constructor(budget: Budget) : this({ budget })

    val budget: Budget get() = charged()

    var context: MeetContext = MeetContext()

    private val scalars = ScalarMeet(this)
    val fold = Fold(this)
    val constraint = Constraint(this)
    val settler = Settler(this)
    val gather = Gather(this)
    val disjunctions = DisjunctionMeet(this)

    /** What claims take of what their shapes give (SPEC §3.4). */
    val taking = Taking(this)

    /** A meet with its own probe and edit state that judges what it sets aside with this one's, and learns what this one learns. */
    fun apart(facets: () -> List<Axis.Facet>): Meet =
        Meet(charged, facets = facets, setAside = setAside, memory = memory, written = written, forHost = forHost)

    fun meet(left: Value, right: Value): Value = meet(left, right, Rule.of(left.role, right.role))

    /** The meet under a chosen [rule]; narrowing passes CONFORM so a disjunction of shapes discriminates. */
    fun meet(left: Value, right: Value, rule: Rule): Value {
        if (!budget.step()) return budget.bottom()
        // Idempotence keeps a self-describing shape finite when it meets itself (SPEC §3.2).
        if (left === right) return left
        fun met() = budget.nested({ budget.bottom() }) { meetByKind(left, right, rule) }
        if (!left.mayDescribeItself || !right.mayDescribeItself || left is KeyedValue && right is KeyedValue) return met()
        val pair = ShapePair(left, right)
        // Re-entered while being met: deferred as a conjunction of the two, for whatever meets it later, and read again once the meet is made.
        if (pair in memory.pairsBeingMet) {
            memory.pairsBeingMet[pair]?.let(Thunk::provisional)
            return ConjunctionValue(listOf(left, right), left.span, Role.VOCABULARY)
        }
        // The shapes a meet composes are one value however often, and however grouped, it reaches them again (SPEC §3.2).
        memory.folded(listOf(left, right), context.probing)?.let { return it }
        memory.pairsBeingMet[pair] = Thunk.forcing()
        val made = try {
            met()
        } finally {
            memory.pairsBeingMet.remove(pair)
        }
        memory.folded(listOf(left, right), context.probing, made)
        return made
    }

    /** One name's declarations, from several fragments or containers, as one at [path]: each an operand of its chain (SPEC §4.1). */
    fun composed(declarations: List<Definition>, path: String = declarations[0].path): Definition {
        if (declarations.size == 1) return declarations[0]
        fun chain(declared: List<Pair<Thunk, Span>>): Thunk =
            declared.singleOrNull()?.first ?: within(context.copy(composingDeclarations = true)) {
                fold.thunk(declared.map { (thunk, span) -> declarationOperand(thunk, span) }, path)
            }
        val own = declarations.mapNotNull { declaration -> declaration.ownAnnotations?.let { it to declaration.valueSpan } }
        return Definition(
            declarations[0].name,
            path,
            chain(declarations.map { it.thunk to it.valueSpan }),
            if (own.isEmpty()) null else chain(own),
            declarations[0].span,
            declarations[0].valueSpan,
            declarations.firstOrNull { it.docs.isNotEmpty() }?.docs.orEmpty(),
            declarations.map { it.thunk },
        ) { declarations.flatMap { it.writtenAgainst() } }
    }

    /** A declaration as an operand of its name's chain, written at [span]. */
    private fun declarationOperand(thunk: Thunk, span: Span): Operand =
        Binding(thunk, places = FieldPlaces(span = span, valueSpan = span)).operands.single()

    /** [values] at [path] judged alone, as nothing reaches them; never a probe's nor a judging's (SPEC §3.4, §4.2, §12.2). */
    fun setAside(path: String, vararg values: Thunk) {
        if (!context.probing && context.judging == null) values.mapTo(setAside) { SetAside(it, path, ownsPath = true) }
    }

    /** [value], which the field at [path] reads and another may hold, judged once the load is whole where nothing said its faults. */
    fun setAsideAsRead(path: String, value: Value) {
        if (!context.probing) setAside += SetAside(Thunk.of(value), path, ownsPath = false)
    }

    /** `conflict`'s hint where `=` would replace [earlier]: between a claim's entries, outside edits and host meets; where the later entry
     * was handed over from an `=`, that it is no edit (SPEC §4.4, §9). */
    fun editHint(earlier: Value, later: Value): () -> String? {
        // Data an edit's replacement holds meets a shape's datum as no entry an edit could replace (SPEC §9).
        val inReplacement = written.inEdit(later.span) || written.inEdit(earlier.span) && later.role == Role.VOCABULARY
        val hint = when (context.laterEntry) {
            LaterEntry.SEPARATE -> REPLACE_WITH_EDIT.takeIf { context.edit == null && (context.annotating || !inReplacement) }
            LaterEntry.HANDED_EDIT -> ONLY_WRITTEN_EDITS
            LaterEntry.NONE -> null
        }
        return { hint?.takeIf { !forHost && replaceable(earlier, later) } }
    }

    private fun meetByKind(left: Value, right: Value, rule: Rule): Value {
        // ⊥ absorbs and keeps the first reason: the earliest conflict explains the rest.
        if (left is Bottom) return left
        if (right is Bottom) return right

        // `_` is the identity, though role still composes through it: `_ & claim` is a claim.
        if (left is Awaiting) return meetAwaiting(left, right, awaitingOnLeft = true)
        if (left is Top) return meetTop(left, right, topOnLeft = true)
        if (right is Awaiting) return meetAwaiting(right, left, awaitingOnLeft = false)
        if (right is Top) return meetTop(right, left, topOnLeft = false)

        // Before narrowing: a formula keeps a constraint for its run instead of narrowing it (SPEC §10.4).
        if (left is FormulaValue && (right is ConstraintValue || right is DisjunctionValue)) {
            return left.keeping(right)
        }
        if (right is FormulaValue && (left is ConstraintValue || left is DisjunctionValue)) {
            return right.keeping(left)
        }

        if (left is DisjunctionValue) return disjunctions.meetDisjunction(left, right, otherOnRight = true)
        if (right is DisjunctionValue) return disjunctions.meetDisjunction(right, left, otherOnRight = false)

        if (left is FormulaValue || right is FormulaValue) return meetFormula(left, right)
        // A constraint judges a function as it judges any value of another kind (SPEC §7.1).
        if ((left is FunctionValue || right is FunctionValue) && !left.isConstraint && !right.isConstraint) return meetFunction(left, right)

        if (left is ConjunctionValue) return left.parts.fold(right) { met, part -> meet(part, met, rule) }
        if (right is ConjunctionValue) return right.parts.fold(left) { met, part -> meet(met, part, rule) }

        // An axis's keys admit its keys alone (SPEC §6.1).
        if (left is AxisKeysValue) return scalars.meetKeys(left, right, onLeft = true)
        if (right is AxisKeysValue) return scalars.meetKeys(right, left, onLeft = false)

        // A pattern has its own meet (SPEC §8.2), ahead of the generic type and constraint routing; `#pattern` needs none.
        if (left is PatternValue) return scalars.meetPattern(left, right, onLeft = true)
        if (right is PatternValue) return scalars.meetPattern(right, left, onLeft = false)

        return when {
            left is StructValue && right is StructValue -> gather.of(listOf(Gathered(left), Gathered(right)))
            left is SequenceValue && right is SequenceValue -> gather.of(listOf(Gathered(left), Gathered(right)))
            // `[]` is empty (SPEC §2.4): a list, or an empty sequence where it meets one.
            left is SequenceValue && right is ListValue && right.isEmpty -> gather.of(
                listOf(Gathered(left), Gathered(emptySequence(right))),
            )
            left is ListValue && left.isEmpty && right is SequenceValue -> gather.of(listOf(Gathered(emptySequence(left)), Gathered(right)))
            left is ListValue && right is ListValue -> bottomTail(left) ?: bottomTail(right)
                ?: gather.of(listOf(Gathered(left), Gathered(right)))
            left is ConstraintValue && right is ConstraintValue -> scalars.meetConstraints(left, right)
            left is TypeValue -> scalars.check(left, right)
            left is TagTypeValue -> scalars.check(left, right)
            left is RangeValue -> scalars.check(left, right)
            left is MeasureValue -> scalars.check(left, right)
            right is TypeValue -> scalars.check(right, left)
            right is TagTypeValue -> scalars.check(right, left)
            right is RangeValue -> scalars.check(right, left)
            right is MeasureValue -> scalars.check(right, left)
            left is ScalarValue && right is ScalarValue -> scalars.meetScalars(left, right)
            // A sequence ⊥ by its order, or a list by its tail, says nothing more where another kind meets it (SPEC §3.3, §12.2).
            else -> refusedByOrder(left) ?: refusedByOrder(right) ?: bottomTail(left) ?: bottomTail(right) ?: scalars.mismatch(left, right)
        }
    }

    private fun refusedByOrder(value: Value): Bottom? = (value as? SequenceValue)?.orderRefusal?.let(::Bottom)

    /** The ⊥ a list's tail is, which the list is too (SPEC §12.2). */
    fun bottomTail(value: Value?): Bottom? = (value as? ListValue)?.tailThunk?.let(readToCompare) as? Bottom

    /** `_` meets anything as that thing, adding its annotations (SPEC §4.4) and definition name (SPEC §4.5). */
    private fun meetTop(top: Top, other: Value, topOnLeft: Boolean): Value {
        val role = top.role meet other.role
        if (top.annotations.isEmpty() && top.declares.isEmpty() && top.provenance.isEmpty()) {
            // The very value, where the role is its own: what contains itself through `_` still does.
            return if (role == other.role) other else other.withRole(role)
        }
        val met = when (other) {
            is Top -> other.copy(role = role)
            is Awaiting -> other.copy(role = role)
            else -> other
        }
        // A claim's braces describe the container they are met into, a shape's too: what each says of it is co-authored (SPEC §4.4).
        val rule = Rule.CO_AUTHOR.takeIf { top.role == Role.CLAIM && other is KeyedValue }
        val described = if (topOnLeft) described(met, top, other, rule) else described(met, other, top, rule)
        // What a claim says of a shape it holds stays the claim's (SPEC §4.4).
        return if (top.role == Role.CLAIM) described.saidByClaim(top.annotations.keys) else described
    }

    /** A field awaiting names (SPEC §3.5) met with [other]: a value meets the constraint it keeps, and answers once it can. */
    private fun meetAwaiting(awaiting: Awaiting, other: Value, awaitingOnLeft: Boolean): Value {
        fun keptWith(others: Value): Value =
            awaiting.constraint?.let { own -> if (awaitingOnLeft) meet(own, others) else meet(others, own) } ?: others
        val role = awaiting.role meet other.role
        val (met, beside) = when (other) {
            is Top -> (awaiting.constraint as? Bottom ?: awaiting.copy(role = role)) to other
            is Awaiting -> (other.constraint?.let(::keptWith) ?: awaiting.constraint).let { kept ->
                (kept as? Bottom ?: other.copy(names = awaiting.names + other.names, constraint = kept, role = role)) to other
            }
            else -> keptWith(other).let { kept -> (if (kept.answers || kept is Bottom) kept else awaiting.withKept(kept, role)) to kept }
        }
        if (met is Bottom) return met
        return if (awaitingOnLeft) described(met, awaiting, beside) else described(met, beside, awaiting)
    }

    /** This field awaiting its names still, keeping [kept], in [role], and saying nothing of itself yet: [described] pools that. */
    private fun Awaiting.withKept(kept: Value, role: Role): Awaiting = Awaiting(names, kept, span = span, role = role)

    /** [met], from [left] and [right], saying what each says of itself as [rule] meets them, a shape's never on a claim, and declaring
     * what both declare (SPEC §4.4). */
    private fun described(met: Value, left: Value, right: Value, rule: Rule? = null): Value {
        val provenance = unionProvenance(left.provenance, right.provenance)
        val declares = gather.pooledAnnotations(left.declares, right.declares)
        // A claim keeps what its shapes declare, and its annotations are judged by it, as a container's are (SPEC §4.4).
        if (met is KeyedValue && met.role == Role.CLAIM) {
            val annotations = gather.claimAnnotationsMet(left, right)
            return when (met) {
                is StructValue -> met.copy(annotations = annotations, provenance = provenance, declares = declares)
                is SequenceValue -> met.copy(annotations = annotations, declares = declares)
            }
        }
        val annotations = gather.annotationsMet(left, right, rule ?: Rule.of(left.role, right.role), declares)
        return when (met) {
            is Top -> met.copy(annotations = annotations, provenance = provenance, declares = declares)
            is Awaiting -> met.copy(annotations = annotations, provenance = provenance, declares = declares)
            is StructValue -> met.copy(annotations = annotations, provenance = provenance, declares = declares)
            is SequenceValue -> met.copy(annotations = annotations, declares = declares)
            else -> met
        }
    }

    /** The definitions a value was written against (SPEC §4.5). */
    private val Value.provenance: List<Definition>
        get() = when (this) {
            is StructValue -> provenance
            is Top -> provenance
            is Awaiting -> provenance
            else -> emptyList()
        }

    /** A formula joins whatever else the field meets, met at the run; a range a run bounds refuses at load what the load knows it excludes
     * (SPEC §10.4). */
    private fun meetFormula(left: Value, right: Value): Value {
        val formula = (left as? FormulaValue) ?: (right as FormulaValue)
        val other = if (left === formula) right else left
        if (other is FormulaValue && other.written.body === formula.written.body) {
            return formula.keeping(*other.constraints.filter { it !in formula.constraints }.toTypedArray())
        }
        val refused = if (other is FormulaValue) other.refusing?.invoke(formula) else formula.refusing?.invoke(other)
        return refused ?: formula.keeping(other)
    }

    /** This formula keeping [constraints] for its run, read for the field being built, whose path a run says what it finds under. */
    private fun FormulaValue.keeping(vararg constraints: Value): FormulaValue =
        copy(constraints = this.constraints + constraints, path = Thunk.buildingPath() ?: path)

    /** Of values that are not constraints, a function meets only `_` and itself (SPEC §7.1): two of one name conflict rather than shadow;
     *  one a contract declares composes as the contract does (SPEC §10.3). */
    private fun meetFunction(left: Value, right: Value): Value {
        if (left is FunctionValue && right is FunctionValue && left.declaredByContract && right.declaredByContract) {
            if (left.parameters.size == right.parameters.size) return left.composedWith(right)
            val takes = { function: FunctionValue -> counted(function.parameters.size, "parameter") }
            return differ(ErrorCode.CONFLICT, left, right) { "the contract declares it with ${takes(left)} and with ${takes(right)}" }
        }
        val function = (left as? FunctionValue) ?: (right as FunctionValue)
        val other = if (left === function) right else left
        // Itself: one declaration closing over one container, or one host function however often handed over (SPEC §7.1).
        val host = other is FunctionValue && other.host != null && other.host.function === function.host?.function
        if (other is FunctionValue && (other.isDeclaration(function) || host)) return function
        return differ(ErrorCode.CONFLICT, left, right, hint = editHint(left, right)) {
            "a function meets only `_`, `#function` and itself, not ${if (other is FunctionValue) "another function" else valueText(other)}"
        }
    }

    /** A constraint, which a pattern given as data is not (SPEC §8.2). */
    private val Value.isConstraint: Boolean get() = this is ConstraintValue && !(this is PatternValue && isDatum)

    /** A shape whose meet can reach the same pair again; only vocabulary may refer to itself (SPEC §3.2). */
    private val Value.mayDescribeItself: Boolean
        get() = role == Role.VOCABULARY && (this is KeyedValue || this is ListValue || this is DisjunctionValue)

    private val ListValue.isEmpty: Boolean get() = itemThunks.isEmpty() && tailThunk == null

    private fun emptySequence(list: ListValue) = SequenceValue(emptyMap(), role = list.role, span = list.span, isWrittenEmpty = true)
}

/** Two declarations a contract writes of one function: each answer is held to every one (SPEC §10.3). */
private fun FunctionValue.composedWith(other: FunctionValue): FunctionValue {
    val declarations = everyDeclaration.toMutableList()
    for (declaration in other.everyDeclaration) if (declarations.none { it.isDeclaration(declaration) }) declarations += declaration
    return if (declarations.size == 1) this else copy(declarations = declarations)
}
