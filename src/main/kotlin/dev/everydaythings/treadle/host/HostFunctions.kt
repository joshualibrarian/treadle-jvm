package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.ExportOptions
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.Hosted
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.spentOn
import dev.everydaythings.treadle.value.valueText

/** Calls the host answers (SPEC §10.2): their arguments cross as data, so the host can call nothing of the document's. */
internal class HostFunctions(
    /** The load, or the run, under way: it asks, keeps and spends. */
    private val moment: () -> HostMoment,
    /** A formula an argument holds, read as any is: at load the call waits for the run (SPEC §10.4). */
    private val readFormula: (FormulaValue, Span, String) -> Value,
    /** A contract's function given arguments, each as the document writes it if it does: the shape each answer is held to (SPEC §10.3). */
    private val answerShape: (FunctionValue, List<Value>, List<Expr?>, Span) -> Value,
) {
    /** What the host answers [function] for [arguments], each as [written] writes it, at [span]: one per arguments in a load or a run. */
    fun answer(function: FunctionValue, hosted: Hosted, arguments: List<Value>, written: List<Expr?>, span: Span): Value {
        // Said at the path the document reads it by, as any host value is; with none where no contract declares it.
        val path = hosted.contract?.path
        val moment = moment()
        val budget = moment.meet.budget
        val data = ArrayList<Crossing>(arguments.size)
        val read = { formula: FormulaValue -> readFormula(formula, span, path ?: "argument") }
        fun refused(code: ErrorCode, why: String) = Bottom(TreadleError(code, why, span).of(path))
        for (argument in arguments) {
            // A value crosses once in a load or a run, however many calls pass it, and is charged as it crosses (SPEC §11).
            val crossing = moment.callAnswers.crossing(argument) { asArgument(argument, budget, read) } ?: return budget.bottom()
            if (crossing.data === ExportOptions.OMIT) {
                return refused(ErrorCode.TYPE_MISMATCH, "the host takes data, and ${valueText(argument)} is not data")
            }
            data += crossing
        }
        // An answer costs a step, and one read again costs none (SPEC §11); the load keeps a constant's for its runs (SPEC §10.2).
        val answer = moment.callAnswers.answered(hosted.function, data) ?: run {
            if (!budget.step()) return budget.bottom()
            val asked = budget.spentOn(Importer(moment.host, budget.budgets).convert(hosted.ask(data.map { it.data })))
            // A failure is that call's answer, said once, where the call that asked is (SPEC §10.2).
            val failed = (asked as? Bottom)?.error?.takeUnless { it.code.isBudget }
            moment.callAnswers.keep(hosted.function, data, failed?.let { refused(it.code, it.message) } ?: asked)
        }
        // One answer, held to the contract each oracle reads it by, on each read (SPEC §10.3).
        val contract = hosted.contract ?: return answer
        return if (answer is Bottom) answer else contract.check(answer, answerShape(contract.function, arguments, written, span))
    }
}
