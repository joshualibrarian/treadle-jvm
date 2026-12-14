package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.annotationPath
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.oraclePath
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.children
import dev.everydaythings.treadle.syntax.expressions

/** Each function [documents] write, into [paths] by the path declaring it, as a message names it: `math.abs`, `#d.g`, `$pantry.restock`. */
internal fun declareFunctionPaths(documents: List<Document>, paths: MutableMap<FunctionLiteral, String>) {
    // A walk on its own stack, as a document nests as deep as its depth budget allows.
    val entries = ArrayDeque<Pair<String, Entry>>()
    val expressions = ArrayDeque<Pair<String, Expr>>()
    for (document in documents) document.entries.forEach { entries.addLast("" to it) }
    while (entries.isNotEmpty() || expressions.isNotEmpty()) {
        if (expressions.isEmpty()) {
            val (path, entry) = entries.removeLast()
            expressions.addAll(entryValues(path, entry))
            continue
        }
        val (within, expression) = expressions.removeLast()
        when (expression) {
            // A function's body is no container of the bundle: what it declares is named from its own root.
            is FunctionLiteral -> {
                paths.putIfAbsent(expression, within)
                expressions.addLast("" to expression.body)
            }
            is ContainerLiteral -> expression.entries.forEach { entries.addLast(within to it) }
            is ListLiteral -> {
                expression.items.forEachIndexed { index, item -> expressions.addLast(itemPath(within, index) to item) }
                expression.tail?.let { expressions.addLast(within to it) }
            }
            else -> expression.children().forEach { expressions.addLast(within to it) }
        }
    }
}

/** What [entry], in the container at [path], writes, each with the path it is written at. */
private fun entryValues(path: String, entry: Entry): List<Pair<String, Expr>> = when {
    entry is Field && entry.key is NameKey -> {
        val key = entry.key
        val at = when {
            key.isDefinition -> definitionPath(path, key.name)
            entry.isAnnotation -> annotationPath(path, key.name)
            else -> pathJoin(path, key.name)
        }
        listOf(at to entry.value)
    }
    entry is ContractEntry -> listOf(oraclePath(entry.name) to entry.shape)
    else -> entry.expressions().map { path to it }
}
