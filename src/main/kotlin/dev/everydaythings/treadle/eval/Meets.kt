package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.grouped
import dev.everydaythings.treadle.host.ContractPart
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.admits
import dev.everydaythings.treadle.lattice.isShapeTerm
import dev.everydaythings.treadle.lattice.mergedArms
import dev.everydaythings.treadle.lattice.withDefaultsDecided
import dev.everydaythings.treadle.lattice.written
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.disjunctionArms
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FieldPlaces
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Marking
import dev.everydaythings.treadle.value.Operand
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.matches
import dev.everydaythings.treadle.value.readIn
import dev.everydaythings.treadle.value.withRole
import dev.everydaythings.treadle.value.writtenOf
import java.util.IdentityHashMap

/** `&` and `|` as a document writes them: a chain met in written order, and a disjunction's arms (SPEC §3.3, §3.4). */
internal class Meets(private val evaluator: Evaluator) {
    private val budget: Budget get() = evaluator.budget
    private val meet: Meet get() = evaluator.meet

    /** A chain of `&` is one meet: its terms are the operands of one fold, a ⊥ term deciding it; a read [selected] from it, from each (SPEC §3.3). */
    fun meetOf(chain: MeetChain, scope: Scope, role: Role, place: Place?, selected: List<String> = emptyList()): Value {
        val entry = Binding(Thunk.of(Top(span = chain.span)), places = FieldPlaces(span = chain.span, valueSpan = chain.span))
        val operands = meetOperands(chain).map { term ->
            val literal = term is ContainerLiteral || term is ListLiteral
            Operand(
                Thunk.lazy { evaluator.unlessOnRing(term, evaluator.evaluate(term, scope, role, place, selected)) },
                entry,
                if (literal) Operand.Kind.WRITTEN else Operand.Kind.HANDED,
                span = term.span,
            )
        }
        return chained(operands, role)
    }

    /** One expression's chain of [operands] met, waiting whole where a term waits for a run; a claim's composes its own shapes (SPEC §3.3, §10.4). */
    fun chained(operands: List<Operand>, role: Role): Value =
        answering(meet.fold.of(operands, Thunk.buildingPath().orEmpty(), waitsWhole = true, own = role == Role.CLAIM), operands)

    /** [met], held to the contracts its [operands] answer to: a read names only what they or the document name (SPEC §10.3). */
    private fun answering(met: Value, operands: List<Operand>): Value {
        if (met !is KeyedValue) return met
        val held = evaluator.world.contractParts
        val parts = operands.mapNotNull { operand -> operand.thunk.takeIf { it.isForced }?.let { held[it.force()] } }.ifEmpty { return met }
        held.putIfAbsent(met, parts.singleOrNull() ?: ContractPart(parts.first().oracle, ConjunctionValue(parts.map { it.shape })))
        return met
    }

    /** A disjunction used as an arm contributes its arms and its marks; a `*` on it marks every arm it contributes (SPEC §3.4). */
    fun disjunction(disjunction: DisjunctionChain, scope: Scope, role: Role, place: Place?): Value {
        val terms = disjunctionArms(disjunction)
        val values = terms.map { alternative(it, scope, role, place) }
        // An arm that is ⊥ makes its disjunction ⊥, and each such arm says its own error; each other arm is still judged (SPEC §12.2).
        val bottoms = values.filterIsInstance<Bottom>()
        if (bottoms.isNotEmpty()) {
            val path = Thunk.buildingPath().orEmpty()
            bottoms.drop(1).filter { it.span.isWritten && !it.error.code.isBudget }.forEach { evaluator.errors.report(it.error) }
            values.filter { it !is Bottom }.forEach { meet.setAside(path, Thunk.of(it)) }
            return bottoms.first()
        }
        // A written disjunction is one marking: every arm marked in it, by its own `*` or one it brings, carries it (SPEC §3.4).
        val marking = setOf(mapOf(Marking() to 1))
        val arms = terms.zip(values).flatMap { (term, value) ->
            val starred = term is DefaultMark
            fun arm(thunk: Thunk, marked: Boolean, via: DisjunctionValue? = null) =
                DisjunctionValue.Arm(thunk, marked, if (marked) marking else emptySet(), via)
            if (value is DisjunctionValue) {
                value.arms.map { arm(it.thunk, starred || it.isDefault, value) }
            } else {
                // An arm hands over its value, never an edit (SPEC §9).
                listOf(arm(Thunk.of(meet.gather.handed(value)), starred))
            }
        }
        val merged = withDefaultsDecided(mergedArms(arms, budget, meet.readToCompare))
        // An ambiguous default is said where it is written, once, though only reading the default is ⊥ (SPEC §3.4, §12.2).
        val written = terms.count { it is DefaultMark }
        val defaults = maxOf(written, merged.count { it.isDefault })
        val ambiguity = if (defaults > 1) ambiguousDefault(defaults, disjunction.span).also { evaluator.errors.report(it) } else null
        if (merged.size == 1) return merged[0].thunk.force()
        return DisjunctionValue(merged, disjunction.span, role, ambiguity.takeIf { merged.count { it.isDefault } > 1 })
    }

    /** A claim's literal arm is a claim at its field's [place], read in the container it makes there (SPEC §3.5). */
    private fun alternative(term: Expr, scope: Scope, role: Role, place: Place?): Value {
        val literal = ((term as? DefaultMark)?.operand ?: term).ungrouped
        if (role != Role.CLAIM || literal !is ContainerLiteral) return evaluator.evaluateField(term, scope, role)
        return try {
            evaluator.evaluateLiteral(literal, scope, role, LiteralSite.ARM, place = place)
        } catch (_: WaitsForRun) {
            FormulaValue(term, scope, term.span, role, path = Thunk.buildingPath())
        }
    }
}

/** Made where the disjunction is built, carried to where it is read ([DisjunctionValue.ambiguity]): said once. */
private fun ambiguousDefault(count: Int, span: Span): TreadleError =
    TreadleError(ErrorCode.AMBIGUOUS_DEFAULT, "${grouped(count)} arms are marked `*` — mark one at most", span)
