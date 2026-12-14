package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.value.DisjunctionValue.Arm
import dev.everydaythings.treadle.value.Marking

/** [arms], each a default if a way of making it carries every surviving mark as often as any does, else if it carries any (SPEC §3.4). */
internal fun withDefaultsDecided(arms: List<Arm>): List<Arm> {
    val most = hashMapOf<Marking, Int>()
    arms.forEach { arm -> arm.marks.forEach { way -> way.forEach { (marking, times) -> most.merge(marking, times, ::maxOf) } } }
    fun carriesAll(arm: Arm) = arm.marks.any { way -> most.all { (marking, times) -> way[marking] == times } }
    val meetTogether = most.isNotEmpty() && arms.any(::carriesAll)
    return arms.map { arm ->
        val isDefault = if (meetTogether) carriesAll(arm) else arm.marks.any { it.isNotEmpty() }
        if (isDefault == arm.isDefault) arm else arm.copy(isDefault = isDefault)
    }
}

/** The marks of a meet of arms with [marks]: each way of making one with each way of making the others, their marks counted together. */
internal fun marksOfMeeting(marks: List<Set<Map<Marking, Int>>>): Set<Map<Marking, Int>> =
    marks.fold(setOf(emptyMap<Marking, Int>())) { ways, more ->
        if (more.isEmpty()) {
            ways
        } else {
            ways.flatMapTo(hashSetOf()) { way ->
                more.map { other -> (way.keys + other.keys).associateWith { (way[it] ?: 0) + (other[it] ?: 0) } }
            }
        }
    }.filterTo(hashSetOf()) { it.isNotEmpty() }
