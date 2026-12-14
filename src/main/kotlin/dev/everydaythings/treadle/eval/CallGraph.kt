package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.linksText
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.AxisEntry
import dev.everydaythings.treadle.syntax.Call
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.EachItem
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.ForEntry
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.GeneratorEntry
import dev.everydaythings.treadle.syntax.IfEntry
import dev.everydaythings.treadle.syntax.Iteration
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.UseEntry
import dev.everydaythings.treadle.syntax.children
import dev.everydaythings.treadle.syntax.expressions
import dev.everydaythings.treadle.syntax.meetOperands
import dev.everydaythings.treadle.syntax.ungrouped
import java.util.IdentityHashMap

/** Refuses any cycle in the lexical call graph at load, even one no call reaches yet (SPEC §7.1); through a value, at re-entry. */
internal class CallGraph(private val errors: Errors, private val budget: Budget, private val paths: Map<FunctionLiteral, String>) {
    private class Node(val name: String, val function: FunctionLiteral) {
        /** Each function it calls by name, at its first call of it. */
        val calls = linkedMapOf<Node, Call>()
    }

    /** A field that is not a function shadows an outer function of its name. */
    private class FunctionScope(val parent: FunctionScope?, val functions: Map<String, Node>, val shadows: Set<String>) {
        fun resolve(name: String): Node? = if (name in shadows) null else functions[name] ?: parent?.resolve(name)
    }

    /** In declaration order, so what is reported does not depend on hashing. */
    private val nodes = arrayListOf<Node>()
    private val nodeOf = IdentityHashMap<FunctionLiteral, Node>()

    /** Functions in load order: by fragment, then by where each is written. */
    private val loadOrder: Comparator<Node> = compareBy({ it.function.span.fragmentIndex ?: 0 }, { it.function.span.start })

    /** Reports each cycle once, returning its error for every function on it, keyed by body. */
    fun check(documents: List<Document>): Map<Expr, TreadleError> {
        // Every fragment's root is one scope (SPEC §2.7).
        val root = documents.flatMap { declaredOnce(it.entries) }
        visitEntries(root, level(null, root), null)
        return cycles()
    }

    private fun level(parent: FunctionScope?, entries: List<Entry>): FunctionScope {
        val functions = hashMapOf<String, Node>()
        val shadows = hashSetOf<String>()
        for (entry in entries) {
            val key = (entry as? Field)?.key as? NameKey ?: continue
            // `#` is another namespace: a call names a bare value.
            if (key.isDefinition) continue
            val function = entry.value as? FunctionLiteral
            if (function == null) {
                shadows.add(key.name)
                continue
            }
            val node = Node(paths[function] ?: key.name, function)
            nodes.add(node)
            nodeOf[function] = node
            functions[key.name] = node
        }
        // A field one fragment writes a function and another a value is still the function's to call, and a conflict besides (SPEC §7.1).
        return FunctionScope(parent, functions, shadows - functions.keys)
    }

    /** One field's literals, across fragments or met with `&`, are one level, walked at the first (SPEC §3.5, §7.1). */
    private fun visitEntries(list: List<Entry>, scope: FunctionScope, caller: Node?) {
        val containers = linkedMapOf<FieldName, MutableList<ContainerLiteral>>()
        for (entry in list) {
            val field = entry as? Field ?: continue
            val name = field.fieldName() ?: continue
            for (term in meetOperands(field.value)) {
                if (term is ContainerLiteral) containers.getOrPut(name) { arrayListOf() } += term
            }
        }
        val walked = hashSetOf<FieldName>()
        for (entry in list) {
            when (entry) {
                is Field -> {
                    val function = entry.value as? FunctionLiteral
                    val self = function?.let { nodeOf[it] }
                    val name = entry.fieldName()
                    if (function != null && self != null) {
                        visitExpression(function.body, function.bodyScope(scope), self)
                    } else if (name == null) {
                        visitExpression(entry.value, scope, caller)
                    } else {
                        for (term in meetOperands(entry.value)) {
                            if (term !is ContainerLiteral) visitExpression(term, scope, caller)
                        }
                        // One stack frame per level of nesting, not per entry.
                        val literals = containers[name]
                        if (walked.add(name) && literals != null) {
                            val inside = literals.flatMap { declaredOnce(it.entries) }
                            visitEntries(inside, level(scope, inside), caller)
                        }
                    }
                }
                is KeyRuleEntry, is RequirementEntry, is AxisEntry, is ContractEntry, is UseEntry ->
                    entry.expressions().forEach { visitExpression(it, scope, caller) }
                is GeneratorEntry -> visitGenerator(entry, scope, caller)
            }
        }
    }

    /** Drops repeated declarations, which bind nothing (SPEC §2.2); a malformed one makes none (SPEC §12.2). */
    private fun declaredOnce(entries: List<Entry>): List<Entry> {
        // The entry that declares each name: the first well-formed one, else the first malformed one.
        val declaring = hashMapOf<FieldName, Entry>()
        for (entry in entries) {
            val name = entry.fieldName() ?: continue
            declaring.putOnce(name, entry, declaring[name]?.isMalformed(), entry.isMalformed())
        }
        return entries.filter { entry -> entry.fieldName()?.let { declaring[it] === entry } ?: true }
    }

    private fun Entry.isMalformed(): Boolean = this is Field && isMalformed

    private data class FieldName(val name: String, val definition: Boolean, val annotation: Boolean)

    private fun Entry.fieldName(): FieldName? {
        if (this !is Field) return null
        val key = key as? NameKey ?: return null
        return FieldName(key.name, key.isDefinition, isAnnotation)
    }

    private fun visitGenerator(entry: GeneratorEntry, scope: FunctionScope, caller: Node?) {
        when (entry) {
            is ForEntry -> visitIteration(entry, scope, caller)
            is IfEntry -> {
                visitExpression(entry.condition, scope, caller)
                visitExpression(entry.body, scope, caller)
            }
        }
    }

    /** Its source in [scope]; its guard and body where its variables hide the functions of their names. */
    private fun visitIteration(iteration: Iteration, scope: FunctionScope, caller: Node?) {
        visitExpression(iteration.source, scope, caller)
        val loop = FunctionScope(scope, emptyMap(), setOfNotNull(iteration.keyVariable?.name, iteration.valueVariable.name))
        iteration.guard?.let { visitExpression(it, loop, caller) }
        visitExpression(iteration.body, loop, caller)
    }

    private fun visitExpression(expression: Expr, scope: FunctionScope, caller: Node?) {
        when (expression) {
            is Call -> {
                val callee = expression.base.ungrouped
                if (caller != null && callee is Reference && !callee.isDefinition) {
                    scope.resolve(callee.name)?.let { caller.calls.putIfAbsent(it, expression) }
                }
                expression.children().forEach { visitExpression(it, scope, caller) }
            }
            is ContainerLiteral -> declaredOnce(expression.entries).let { visitEntries(it, level(scope, it), caller) }
            is EachItem -> visitIteration(expression, scope, caller)
            // A function that is no field's value has no name to be called by, so its body's calls add no edge.
            is FunctionLiteral -> visitExpression(expression.body, expression.bodyScope(scope), null)
            else -> expression.children().forEach { visitExpression(it, scope, caller) }
        }
    }

    /** What its body calls by: [scope], its parameters hiding the functions of their names. */
    private fun FunctionLiteral.bodyScope(scope: FunctionScope): FunctionScope = FunctionScope(scope, emptyMap(), parameterNames.toSet())

    /** Each cycle a back edge closes in a depth-first walk from the functions in load order, calls in source order, on its own stack. */
    private fun cycles(): Map<Expr, TreadleError> {
        val found = IdentityHashMap<Expr, TreadleError>()
        val state = IdentityHashMap<Node, Visit>()
        val onPathAt = IdentityHashMap<Node, Int>()
        for (start in nodes.sortedWith(loadOrder)) {
            if (state[start] != null) continue
            val path = arrayListOf(start)
            val callees = arrayListOf(calleesOf(start))
            val nextEdge = arrayListOf(0)
            state[start] = Visit.ON_PATH
            onPathAt[start] = 0
            while (path.isNotEmpty()) {
                val node = path.last()
                val edge = nextEdge.last()
                if (edge == callees.last().size) {
                    state[node] = Visit.DONE
                    onPathAt.remove(node)
                    path.removeAt(path.lastIndex)
                    callees.removeAt(callees.lastIndex)
                    nextEdge.removeAt(nextEdge.lastIndex)
                    continue
                }
                nextEdge[nextEdge.lastIndex] = edge + 1
                val callee = callees.last()[edge]
                when (state[callee]) {
                    null -> {
                        state[callee] = Visit.ON_PATH
                        onPathAt[callee] = path.size
                        path.add(callee)
                        callees.add(calleesOf(callee))
                        nextEdge.add(0)
                    }
                    Visit.ON_PATH -> {
                        val cycle = path.subList(onPathAt.getValue(callee), path.size)
                        // Listing a cycle costs its length, so a dense call graph is the budget's to stop (SPEC §11).
                        if (!budget.step(cycle.size.toLong())) return found
                        val error = recursion(cycle)
                        errors.report(error)
                        cycle.forEach { found.putIfAbsent(it.function.body, error) }
                    }
                    Visit.DONE -> Unit
                }
            }
        }
        return found
    }

    /** The functions [node] calls, in the order of its first call of each. */
    private fun calleesOf(node: Node): List<Node> = node.calls.entries.sortedBy { it.value.span.start }.map { it.key }

    private enum class Visit { ON_PATH, DONE }

    /** [cycle] said at its function declared first in load order, at that function's call of the next (SPEC §7.1). */
    private fun recursion(cycle: List<Node>): TreadleError {
        val first = cycle.indexOf(cycle.minWith(loadOrder))
        val ring = cycle.drop(first) + cycle.take(first)
        val head = ring[0]
        val opening = head.calls.getValue(ring.getOrElse(1) { head })
        val how = if (ring.size == 1) {
            "${quoted(head.name)} calls itself"
        } else {
            "${quoted(head.name)} calls itself through " + linksText(ring.drop(1).map { quoted(it.name) })
        }
        return TreadleError(
            ErrorCode.RECURSION,
            how,
            opening.span,
            related = listOf(declaredHere(head.name, head.function.span)),
        ).about(head.name)
    }
}

/** The note an `arity` or `recursion` error points at a function's declaration with. */
internal fun declaredHere(name: String, span: Span): TreadleError.Related = TreadleError.Related("${quoted(name)} is declared here", span)
