package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.quotedKey
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequencePart
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.alreadySaid
import dev.everydaythings.treadle.value.answers

/** The orders a sequence's shapes declare (SPEC §3.3); a single-key one orders nothing but marks a shape's key. */
internal fun declaredOrders(sequence: SequenceValue): List<List<String>> = when {
    sequence.orders != null -> sequence.orders
    sequence.role == Role.VOCABULARY && sequence.fields.isNotEmpty() -> listOf(sequence.fields.keys.toList())
    else -> emptyList()
}

/** Whether [field] holds no entry: unfilled, or ⊥ by its own error, but a read of the container's names, silently ⊥ (SPEC §3.5, §3.7). */
internal fun isUnfilledSlot(field: Binding, inShape: Boolean): Boolean {
    if (!inShape && !field.isUnfilled) return false
    return Thunk.comparing { field.thunk.force().let { !it.answers && !(it.alreadySaid && it.isSilent) } }
        ?: (field.thunk.definition != null)
}

/** A ⊥ said nowhere, standing for a value a read by itself cannot see (SPEC §3.5). */
private val Value.isSilent: Boolean get() = this !is Bottom || error.silent

/** A sequence part's keys, what its generators gave among them, and those of them that are entries. */
internal data class PartKeys(val keys: List<String>, val entries: List<String>)

/** How a sequence's parts order: met in turn, or why two do not meet. */
internal sealed interface SequenceOrdering {
    /** They meet laid out as [layout], under the orders they [declared]. */
    class Ordered(val layout: List<String>, val declared: List<List<String>>) : SequenceOrdering

    /** The parts [said] and [beside] do not meet by [verdict]: said of [said], whose keys are [saidKeys], on the [here] side. */
    class Conflict(
        private val verdict: SequenceVerdict.Conflict,
        private val said: SequencePart,
        private val beside: SequencePart,
        private val here: Side,
        private val saidKeys: List<String>,
    ) : SequenceOrdering {
        /** The ⊥ it is: said of the claim's sequence where a shape's meets it, which "this sequence" then names (SPEC §12.2). */
        fun said(meet: Meet): Bottom = meet.clash(ErrorCode.SEQUENCE_ORDER, said.contribution, beside.contribution, "the other sequence") {
            sequenceConflictText(verdict, here, saidKeys)
        }
    }
}

/** The order [parts] come to, met in turn, under every order their shapes declare and each part's entries (SPEC §3.3, §3.7); null past [budget].
 * One operand [byItself] leaves keys nothing orders to its field. */
internal fun orderOf(budget: Budget, parts: List<SequencePart>, byItself: Boolean, keysOf: (SequencePart) -> PartKeys): SequenceOrdering? {
    val read = parts.map(keysOf)
    // Every order the parts' shapes declare holds each meet of them, whichever part brought it.
    val orders = parts.indices.flatMap { index ->
        (if (parts[index].isDeclaring && read[index].keys.isNotEmpty()) listOf(read[index].keys) else emptyList()) + parts[index].orders
    }.distinct()
    val held = read.map { it.entries }.filter { it.isNotEmpty() }
    var entries = read.first().entries
    var layout = read.first().keys
    var other = 0
    for (index in 1 until parts.size) {
        val (keys, own) = read[index]
        var verdict = sequenceVerdict(budget, entries, own, orders)
        // Where neither side's order holds the other's entries, the other parts' orders may settle it (SPEC §3.7).
        if (verdict.unsettled) {
            if (!budget.step((orders + held).sumOf { it.size }.toLong())) return null
            verdict = sequenceVerdict(budget, entries, own, orders, held)
        }
        if (byItself && verdict is SequenceVerdict.Conflict.BothExtend) {
            val written = entries.toHashSet()
            verdict = SequenceVerdict.Ordered(entries + own.filterNot(written::contains), Side.LEFT)
        }
        when (verdict) {
            is SequenceVerdict.Ordered -> {
                layout = arranged(if (verdict.base == Side.RIGHT) keys + layout else layout + keys, verdict.order, orders)
                entries = verdict.order
                if (verdict.base == Side.RIGHT) other = index
            }
            is SequenceVerdict.Conflict -> {
                // Said of the claim's sequence where a shape's meets it, beside the shape (SPEC §12.2).
                val shape = (index - 1 downTo 0).firstOrNull { parts[it].isVocabulary } ?: other
                return when {
                    !parts[other].isVocabulary && parts[index].isVocabulary ->
                        SequenceOrdering.Conflict(verdict, parts[other], parts[index], Side.LEFT, read[other].keys)
                    else -> SequenceOrdering.Conflict(
                        verdict,
                        parts[index],
                        parts[if (parts[index].isVocabulary) other else shape],
                        Side.RIGHT,
                        keys,
                    )
                }
            }
        }
    }
    return SequenceOrdering.Ordered(layout, orders)
}

/** How two sequences' orders meet. */
internal sealed interface SequenceVerdict {
    /** Neither side's order holds the other's entries, so the chain's other operands may settle it. */
    val unsettled: Boolean get() = this is Conflict.BothExtend || (this is Ordered && base == null)

    /** They meet in [order], laid out from [base], the side holding the other's entries, or null for a shape's. */
    class Ordered(val order: List<String>, val base: Side?) : SequenceVerdict

    sealed interface Conflict : SequenceVerdict {
        /** Each adds keys the other lacks and nothing orders them: [left] from one side, [right] from the other. */
        class BothExtend(val left: String, val right: String) : Conflict

        /** An order, of the side [by] or else a declared one, that puts the [agreed] order's keys otherwise: as [disagreeing]. */
        class Disagree(val agreed: List<String>, val disagreeing: List<String>, val by: Side?) : Conflict
    }
}

/** One order must hold both sides' entries and every other agree, or `&` hangs on fragment order (SPEC §3.3); comparing spends [budget]. */
internal fun sequenceVerdict(
    budget: Budget,
    left: List<String>,
    right: List<String>,
    declared: List<List<String>>,
    held: List<List<String>> = emptyList(),
): SequenceVerdict {
    val inLeft = left.toHashSet()
    val inRight = right.toHashSet()
    val leftExtra = left.firstOrNull { it !in inRight }
    val rightExtra = right.firstOrNull { it !in inLeft }
    val entries = left + right.filter { it !in inLeft }
    val (whole, base) = when {
        rightExtra == null -> left to Side.LEFT
        leftExtra == null -> right to Side.RIGHT
        else -> (
            declared.firstOrNull { it.toHashSet().containsAll(entries) } ?: shapesFirst(budget, left, right, declared, held)
                // Where the two sides compose but another operand's order does not agree, the orders disagree (SPEC §3.7).
                ?: shapesFirst(budget, left, right, declared, emptyList())
                ?: return bothExtend(left, right, leftExtra, rightExtra, declared)
            ) to null
    }
    val order = whole.filter { it in inLeft || it in inRight }
    val positions = order.positions()
    for (other in listOf(left, right) + declared + held) {
        val own = other.filter { it in positions }
        val sorted = own.sortedBy { positions.getValue(it) }
        if (own != sorted) {
            val by = when {
                other === right -> Side.RIGHT
                other === left -> Side.LEFT
                else -> null
            }
            return SequenceVerdict.Conflict.Disagree(sorted, own, by)
        }
    }
    return SequenceVerdict.Ordered(order, base)
}

/** Each side adds a key nothing orders: the first each adds that no shape declares, else the first each adds. */
private fun bothExtend(
    left: List<String>,
    right: List<String>,
    leftExtra: String,
    rightExtra: String,
    declared: List<List<String>>,
): SequenceVerdict.Conflict.BothExtend {
    val named = declared.flatten().toHashSet()
    fun added(keys: List<String>, there: Set<String>) = keys.firstOrNull { it !in there && it !in named }
    return SequenceVerdict.Conflict.BothExtend(added(left, right.toHashSet()) ?: leftExtra, added(right, left.toHashSet()) ?: rightExtra)
}

/** Each key's place in this order. */
internal fun List<String>.positions(): Map<String, Int> = HashMap<String, Int>(size).also { positions ->
    forEachIndexed { index, key -> positions[key] = index }
}

/** Why two sequences do not meet, as the error said at the [here] side, which writes [hereKeys], says it (SPEC §3.3). */
internal fun sequenceConflictText(conflict: SequenceVerdict.Conflict, here: Side, hereKeys: List<String>): String = when (conflict) {
    is SequenceVerdict.Conflict.Disagree -> {
        val (mine, theirs) = if (conflict.by == here) conflict.disagreeing to conflict.agreed else conflict.agreed to conflict.disagreeing
        val swapped = firstSwapped(mine, theirs)
        // "Here" is the order the sequence at the error's place writes, whichever order disagreed.
        val positions = hereKeys.positions()
        val (first, then) = swapped.takeIf { (first, then) -> (positions[first] ?: -1) <= (positions[then] ?: Int.MAX_VALUE) }
            ?: (swapped.second to swapped.first)
        "${quotedKey(first)} comes before ${quotedKey(then)} here, and after it in the other sequence — order them alike"
    }
    is SequenceVerdict.Conflict.BothExtend -> {
        val (mine, theirs) = if (here == Side.RIGHT) conflict.right to conflict.left else conflict.left to conflict.right
        val adds = "this sequence adds ${quotedKey(mine)} and the other adds ${quotedKey(theirs)}"
        "$adds, and nothing orders the two — write them in one sequence"
    }
}

/** The first two keys [here] orders, in its order, that [there] orders the other way: one scan, by the least position after each. */
private fun firstSwapped(here: List<String>, there: List<String>): Pair<String, String> {
    val positions = there.positions().let { inThere -> here.map { inThere[it] } }
    val leastAfter = IntArray(here.size + 1) { Int.MAX_VALUE }
    for (index in here.indices.reversed()) leastAfter[index] = minOf(positions[index] ?: Int.MAX_VALUE, leastAfter[index + 1])
    val first = positions.indices.firstOrNull { index -> positions[index]?.let { it > leastAfter[index + 1] } == true }
        ?: return here.first() to here.last()
    val before = positions[first] ?: Int.MAX_VALUE
    val then = (first + 1 until here.size).first { index -> positions[index]?.let { it < before } == true }
    return here[first] to here[then]
}

/** The order every order allows, shapes' entries first unless ordered after (SPEC §3.3); null where none exists. */
private fun shapesFirst(
    budget: Budget,
    left: List<String>,
    right: List<String>,
    declared: List<List<String>>,
    held: List<List<String>>,
): List<String>? {
    val named = declared.flatten().toHashSet()
    val entries = LinkedHashSet(left + right)
    val orders = listOf(left, right) + declared + held
    val throughHeld = LinkedHashSet(entries).apply { held.forEach(::addAll) }
    // Orders compose through the keys the other operands hold and the entries shapes declare, where those agree (SPEC §3.7).
    for (keys in listOf(LinkedHashSet(throughHeld).apply { addAll(named) }, throughHeld, entries)) {
        when (val walked = topological(budget, orders, keys, entries, named)) {
            is Topological.Ordered -> return walked.keys
            Topological.Unordered -> return null
            Topological.Stuck -> continue
        }
    }
    return null
}

/** [Topological.Unordered]: two entries nothing orders; [Topological.Stuck]: the orders disagree. */
private sealed interface Topological {
    class Ordered(val keys: List<String>) : Topological

    data object Unordered : Topological

    data object Stuck : Topological
}

/** [entries] in the one order [orders] allow over [keys], a step per key placed; a key that is no entry goes first, only carrying order. */
private fun topological(
    budget: Budget,
    orders: List<List<String>>,
    keys: Set<String>,
    entries: Set<String>,
    named: Set<String>,
): Topological {
    val kept = orders.map { order -> order.filter { it in keys } }.filter { it.isNotEmpty() }
    val positions = kept.map { it.positions() }
    val next = IntArray(kept.size)
    val out = ArrayList<String>(entries.size)
    repeat(keys.size) {
        if (!budget.step(kept.size.toLong())) return Topological.Stuck
        // A key is ready when it is the next of every order that holds it.
        val ready = kept.indices.mapNotNull { kept[it].getOrNull(next[it]) }.distinct()
            .filter { key -> positions.indices.all { index -> positions[index][key]?.let { it == next[index] } ?: true } }
        val shaped = ready.filter { it in named }
        val pick = shaped.ifEmpty { ready }
        if (pick.count { it in entries } > 1) return Topological.Unordered
        val key = pick.firstOrNull { it !in entries } ?: pick.firstOrNull()
            ?: return if (out.size == entries.size) Topological.Ordered(out) else Topological.Stuck
        if (key in entries) out += key
        positions.indices.forEach { index -> if (positions[index][key] == next[index]) next[index]++ }
    }
    return Topological.Ordered(out)
}

/** [order] with each slot after its nearest declared predecessor, or first; undeclared keys last (SPEC §3.3). */
internal fun arranged(keys: Collection<String>, order: List<String>, declared: List<List<String>>): List<String> {
    val placed = order.toHashSet()
    val positions = declared.map { it.positions() }
    val first = arrayListOf<String>()
    val last = arrayListOf<String>()
    val following = hashMapOf<String, MutableList<String>>()
    for (slot in LinkedHashSet(keys)) {
        if (slot in placed) continue
        var anchor: String? = null
        var shaped = false
        declared.forEachIndexed { orderIndex, declaredOrder ->
            val index = positions[orderIndex][slot] ?: return@forEachIndexed
            shaped = true
            var before = index - 1
            while (anchor == null && before >= 0) {
                if (declaredOrder[before] in placed) anchor = declaredOrder[before]
                before--
            }
        }
        val after = anchor
        when {
            after != null -> following.getOrPut(after) { arrayListOf() } += slot
            shaped -> first += slot
            else -> last += slot
        }
        placed += slot
    }
    val out = ArrayList<String>(placed.size)
    val stack = ArrayDeque((first + order).asReversed())
    while (stack.isNotEmpty()) {
        val key = stack.removeLast()
        out += key
        following[key]?.asReversed()?.let { stack.addAll(it) }
    }
    return out + last
}
