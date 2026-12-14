package dev.everydaythings.treadle.value

import java.util.Collections
import java.util.IdentityHashMap

/** A set by identity, for walks of values that may share or hold themselves, never hashing a value's contents. */
internal fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())

/** A question about values that share parts, answered once per value and context; a cycle answers [onCycle], for its path only. */
internal class Judgements<C>(private val onCycle: Boolean) {
    private val judged = hashMapOf<Judged<C>, Boolean>()
    private val onPath: MutableSet<Any> = identitySet()
    private var cyclesCut = 0

    /** Whether [value] is being judged now, further out on this path. */
    fun isJudging(value: Any): Boolean = value in onPath

    fun judge(value: Any, context: C, judgement: () -> Boolean): Boolean {
        val key = Judged(value, context)
        judged[key]?.let { return it }
        if (!onPath.add(value)) {
            cyclesCut++
            return onCycle
        }
        val cutBefore = cyclesCut
        val answer = try {
            judgement()
        } finally {
            onPath.remove(value)
        }
        if (cyclesCut == cutBefore) judged[key] = answer
        return answer
    }

    private class Judged<C>(val value: Any, val context: C) {
        override fun equals(other: Any?): Boolean = other is Judged<*> && value === other.value && context == other.context

        override fun hashCode(): Int = 31 * System.identityHashCode(value) + context.hashCode()
    }
}
