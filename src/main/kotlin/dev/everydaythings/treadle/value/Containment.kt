package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import java.util.IdentityHashMap

/** A claim that holds itself (SPEC §3.2), said at the reference that returns to it. */
internal fun containsItself(at: Span): TreadleError =
    TreadleError(ErrorCode.REFERENCE_CYCLE, "this claim contains itself — only a definition may describe itself", at)

/** The claims on containment rings, each ⊥ wherever read (SPEC §3.2); [reads] tells a reference written where a ring may close. */
internal class Containment(private val reads: (Span) -> Boolean) {
    /** Each claim decided, with the ring it is on, if any. */
    private val decided = IdentityHashMap<Value, Bottom?>()

    /** ⊥ by the ring [value] is on, which a walk of the bundle says (SPEC §12.2); null where it is on none or that cannot be told yet. */
    fun ringOf(value: Value): Bottom? {
        if (!value.isClaim) return null
        if (value !in decided) Thunk.comparing { decide(value) } ?: return null
        return decided[value]
    }

    /** Whether [value] is on a ring, or holds a claim that is, at any depth (SPEC §3.2). */
    fun reachesRing(value: Value): Boolean {
        if (ringOf(value) != null) return true
        val seen = identitySet<Value>()
        val toVisit = ArrayDeque(listOf(value))
        while (toVisit.isNotEmpty()) {
            val held = toVisit.removeLast()
            if (!seen.add(held)) continue
            if (decided[held] != null) return true
            holdings(held).forEach { (thunk, _) -> thunk.force().takeIf { it.mayHoldClaim }?.let(toVisit::addLast) }
        }
        return false
    }

    /** A claim being walked: its order of discovery, the lowest one it reaches, and what it holds still to read. */
    private class Visit(val value: Value, val index: Int, val holds: Iterator<Pair<Thunk, Span>>) {
        var lowest = index
    }

    /** Decides every claim reachable from [start], by its strongly connected component: a ring where it closes one (Tarjan). */
    private fun decide(start: Value) {
        val visits = IdentityHashMap<Value, Visit>()
        val walking = ArrayDeque<Visit>()
        val unfinished = ArrayDeque<Visit>()
        val isUnfinished = identitySet<Visit>()
        fun enter(value: Value) = Visit(value, visits.size, holdings(value).iterator()).also {
            visits[value] = it
            walking.addLast(it)
            unfinished.addLast(it)
            isUnfinished.add(it)
        }
        enter(start)
        while (walking.isNotEmpty()) {
            val visit = walking.last()
            if (visit.holds.hasNext()) {
                val held = visit.holds.next().first.force()
                if (!held.mayHoldClaim || held in decided) continue
                val seen = visits[held]
                when {
                    seen == null -> enter(held)
                    seen in isUnfinished -> visit.lowest = minOf(visit.lowest, seen.index)
                }
                continue
            }
            walking.removeLast()
            walking.lastOrNull()?.let { it.lowest = minOf(it.lowest, visit.lowest) }
            if (visit.lowest != visit.index) continue
            val component = arrayListOf<Value>()
            do {
                val member = unfinished.removeLast()
                isUnfinished.remove(member)
                component += member.value
            } while (member !== visit)
            val ring = component.any { it.isClaim } &&
                (component.size > 1 || holdings(visit.value).any { it.first.isForced && it.first.force() === visit.value })
            component.forEach { decided[it] = if (ring) RING else null }
        }
    }

    /** What a claim holds that a ring may run through: forced, or read where this bundle's text writes it, never a host's unread field. */
    private fun holdings(value: Value): List<Pair<Thunk, Span>> {
        val held = when (value) {
            is KeyedValue -> value.fields.values.map { it.thunk to it.span } + value.annotations.values.map { it.thunk to it.span }
            is ListValue -> (value.itemThunks + listOfNotNull(value.tailThunk)).map { it to it.span }
            is DisjunctionValue -> value.arms.map { it.thunk to Span.SYNTHETIC }
            else -> emptyList()
        }
        return held.filter { (thunk, at) -> if (at.isWritten) reads(at) else thunk.isForced }
    }

    private val Value.isClaim: Boolean get() = role == Role.CLAIM && (this is KeyedValue || this is ListValue || this is DisjunctionValue)

    /** A claim, or a container a shape gives a claim, through which the claim may hold itself (SPEC §3.2, §3.5). */
    private val Value.mayHoldClaim: Boolean get() = isClaim || this is KeyedValue || this is ListValue

    private companion object {
        /** A claim on a ring: ⊥, which the walk that finds the ring says, so no reader says it again (SPEC §12.2). */
        val RING = Bottom.unsaid(containsItself(Span.SYNTHETIC))
    }
}
