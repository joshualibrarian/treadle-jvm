package dev.everydaythings.treadle.value

import java.util.IdentityHashMap

/** What a thread holds while it reads, which a read its stack cuts short leaves as the read found it (SPEC §11). */
internal class Walk private constructor() {
    /** Thunks being forced, innermost last. */
    val building = ArrayDeque<Thunk>()

    /** Each comparison of arms under way ([Thunk.comparing]), as the depth of [building] it began at. */
    val comparisons = ArrayDeque<Int>()

    /** Per thunk being forced, the containers it read mid-build, none yet where null: what read one is recomputed once it is built (SPEC §3.5). */
    val provisional = ArrayDeque<MutableSet<Thunk>?>()

    /** The containers whose generators are deciding their fields, innermost last. */
    val deciding = ArrayDeque<SettlingFields>()

    /** The question of what answers this thread is asking, which judges each value it reaches once (SPEC §11). */
    var asked: Judgements<Unit>? = null

    /** The values being written, each by how many were being written around it: one that recurs inside itself is written `…`. */
    val writing = IdentityHashMap<Any, Int>()

    fun mark(): Mark = Mark(building.size, comparisons.size, provisional.size, deciding.size, asked, writing.size)

    /** This walk as it was at [mark]: what a read cut short since left on it is gone. */
    fun rewind(mark: Mark) {
        building.cutTo(mark.building)
        comparisons.cutTo(mark.comparisons)
        provisional.cutTo(mark.provisional)
        deciding.cutTo(mark.deciding)
        asked = mark.asked
        writing.values.removeIf { it >= mark.writing }
    }

    data class Mark(
        val building: Int,
        val comparisons: Int,
        val provisional: Int,
        val deciding: Int,
        val asked: Judgements<Unit>?,
        val writing: Int,
    )

    companion object {
        private val walks: ThreadLocal<Walk> = ThreadLocal.withInitial(::Walk)

        /** This thread's walk. */
        fun here(): Walk = walks.get()
    }
}

private fun ArrayDeque<*>.cutTo(size: Int) {
    while (this.size > size) removeLast()
}
