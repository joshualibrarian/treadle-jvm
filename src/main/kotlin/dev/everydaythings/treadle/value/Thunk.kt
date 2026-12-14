package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Loop
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError

/** A deferred value, lazy so fragments resolve order-free, and cycle-guarded so a cycle is an error (SPEC §11). */
internal class Thunk private constructor(
    private var compute: (() -> Value)?,
    private var value: Value?,
    /** The name it is filed under, a definition's or a field's path, so a cycle can say which path closed it. */
    val name: String? = null,
    /** Where it is written, so a cycle is reported at a line of the document; none for a field written in several contributions. */
    val span: Span = Span.SYNTHETIC,
    private val writtenAs: WrittenAs? = null,
    /** Where a definition writes it, where it is that definition's text read in a claim: what the text alone makes ⊥ is said there (SPEC §12.2). */
    private val definedAt: String? = null,
    /** The container whose fields were being decided where it was made, which what reading it says is said of (SPEC §12.2). */
    private val decidingAt: String? = innermostNamed()?.decidingAt,
    /** The body being read where it was made, which each round or call reads anew (SPEC §7.1, §7.2, §12.2). */
    private val body: Span? = bodyRead(),
) {
    private var forcing = false

    /** The cycle first found through it, said alike however a later walk enters it: one fault, said once (SPEC §12.2). */
    private var cycle: Bottom? = null

    /** Read from a container still being built: valid while every [provisionalFor] is forcing, recomputed after. */
    private var provisionalValue: Value? = null
    private var provisionalFor: Set<Thunk> = emptySet()

    /** Where the text it reads is written: where a definition writes it, read in a claim, else its own path. */
    val writtenAt: String? get() = definedAt ?: name

    /** What what reading it says is about: the container whose fields were being decided where it was made, else its own path. */
    val about: String? get() = decidingAt ?: name

    /** A forcing container is still being built: a name cannot yet be looked up in it as the bundle has it. */
    val isForcing: Boolean get() = forcing

    val isForced: Boolean get() = value != null

    /** Its value as `toString` writes one, `…` where it has not been read. */
    val shown: String get() = value?.toString() ?: "…"

    /** The value, computed once; a reference-cycle ⊥ if re-entered while forcing. */
    fun force(): Value {
        value?.let { return it }
        // What reads a provisional value is provisional on the same containers.
        provisionalValue?.let { known ->
            if (provisionalFor.all { it.forcing }) return known.also { provisionalFor.forEach(::provisional) }
        }
        val computation = checkNotNull(compute) { "a thunk holds a value or the means to compute one" }
        if (forcing) return reentered()
        val walk = Walk.here()
        val frames = walk.provisional
        frames.addLast(null)
        var completed = false
        return try {
            closedBy(entered(walk, computation)).also { computed ->
                completed = true
                // Provisional if it read another container mid-build; a cycle never is, as it recurs in the bundle too.
                val pending = frames.last()?.apply { remove(this@Thunk) }
                val cycle = computed is Bottom && computed.error.code == ErrorCode.REFERENCE_CYCLE
                if (pending.isNullOrEmpty() || cycle) {
                    value = computed
                    compute = null
                    provisionalValue = null
                    provisionalFor = emptySet()
                } else {
                    provisionalValue = computed
                    provisionalFor = pending.toSet()
                }
            }
        } finally {
            val pending = frames.removeLast()
            if (!completed) pending?.remove(this)
            pending?.forEach { provisional(it) }
        }
    }

    /** [computed], or where it is the cycle this thunk's own read closed, that cycle, said where it closed (SPEC §3.2). */
    private fun closedBy(computed: Value): Value =
        cycle?.takeIf { computed is Bottom && computed.error.fault == it.error.fault } ?: computed

    private inline fun entered(walk: Walk, compute: () -> Value): Value {
        val building = walk.building
        forcing = true
        building.addLast(this)
        try {
            return compute()
        } finally {
            forcing = false
            building.removeLast()
        }
    }

    /** What entering it while it is forcing finds: the cycle through it, said alike however a walk enters it. */
    private fun reentered(): Value {
        val walk = Walk.here()
        // A comparison of arms reads nothing that was being built before it began: it stops here ([comparing]).
        val since = walk.building.lastIndexOf(this)
        if (since < (walk.comparisons.lastOrNull() ?: -1)) throw StillBuilding(since)
        // Re-entry is not cached as its value: it is a fact about this walk, not about the value.
        cycle?.let { return it }
        // Forcing, yet not on this thread's walk: a walk the stack cut short left it so, and names no path.
        val walked = if (since < 0) emptyList() else walk.building.subList(since, walk.building.size)
        val steps = walked.map { Loop.Step(it.name, it.span) }.ifEmpty { listOf(Loop.Step(null, span)) }
        return Bottom(TreadleError(Loop(steps))).also { cycle = it }
    }

    /** Decides what the whole load left undecided, for the host and every run alike (SPEC §3.4, §4.3). */
    fun decide(decided: Value) {
        check(value != null) { "only a forced value is decided" }
        value = decided
    }

    /** What a shape is written as, so arms can compare it unread while it may still be building itself (SPEC §3.4). */
    class WrittenAs(
        /** A literal type or constraint: reading it reaches nothing still being built. */
        val namesNothing: Boolean,
        /** The definition it is written as, when that is one reference `#name`, found without reading it. */
        val definition: () -> Thunk?,
    )

    /** Its value, if forced or safely forceable now ([WrittenAs.namesNothing]); otherwise null. */
    val known: Value? get() = value ?: if (writtenAs?.namesNothing == true) force() else null

    /** The definition it is written as, found without reading it. */
    val definition: Thunk? get() = writtenAs?.definition?.invoke()

    /** A comparison of arms reached a thunk being built since depth [since], before it began; nothing is cached. */
    private class StillBuilding(val since: Int) : RuntimeException(null, null, false, false)

    companion object {
        fun of(value: Value): Thunk = Thunk(null, value, decidingAt = null, body = null)

        /** A thunk that runs [compute] on its first [force]; [name] and [span] let a cycle say where it closed. */
        fun lazy(
            name: String? = null,
            span: Span = Span.SYNTHETIC,
            writtenAs: WrittenAs? = null,
            definedAt: String? = null,
            compute: () -> Value,
        ): Thunk = Thunk(compute, null, name, span, writtenAs, definedAt)

        /** [read], or null if it reaches a thunk already being built, so comparing arms closes no cycle (SPEC §3.4). */
        fun <T : Any> comparing(read: () -> T): T? {
            val walk = Walk.here()
            walk.comparisons.addLast(walk.building.size)
            try {
                return read()
            } catch (stopped: StillBuilding) {
                // The outermost comparison begun since that thunk was entered is the one that stops.
                val outer = walk.comparisons.getOrNull(walk.comparisons.size - 2)
                if (outer != null && outer > stopped.since) throw stopped
                return null
            } finally {
                walk.comparisons.removeLast()
            }
        }

        private fun innermostNamed(): Thunk? = Walk.here().building.lastOrNull { it.name != null }

        /** The path of the innermost named thunk being forced: where a value built without a place of its own sits. */
        fun buildingPath(): String? = innermostNamed()?.name

        /** The field what is said now is about: the one being read, or the container whose fields were being decided where it was made (SPEC §12.2). */
        fun aboutPath(): String? = innermostNamed()?.about

        /** Where a definition writes what is being read, where it is that definition's text read in a claim's container. */
        fun definedPath(): String? = innermostNamed()?.definedAt

        /** The body being read, where a round of a comprehension or a call of a function reads it anew. */
        fun bodyRead(): Span? = Walk.here().building.lastOrNull()?.body

        /** [block], reading the text a definition writes at [path] in the container being read (SPEC §3.5, §12.2). */
        fun <T> definedAs(path: String?, block: () -> T): T =
            if (path == null) block() else reading(Thunk(null, null, buildingPath(), definedAt = path, body = null), block)

        /** [block], a round or a call reading [body] anew (SPEC §7.1, §7.2, §12.2). */
        fun <T> inBody(body: Span, block: () -> T): T =
            reading(Thunk(null, null, buildingPath(), definedAt = definedPath(), body = body), block)

        private inline fun <T> reading(frame: Thunk, block: () -> T): T {
            val building = Walk.here().building
            building.addLast(frame)
            try {
                return block()
            } finally {
                building.removeLast()
            }
        }

        /** [block], what decides the fields of the container being read: a condition, a source or a computed key (SPEC §3.5, §12.2). */
        fun <T> deciding(block: () -> T): T = buildingAt(buildingPath(), deciding = true, block = block)

        /** [block], read as part of the container at [path], whatever is being forced around it; where [deciding], what decides its fields. */
        fun <T> buildingAt(path: String?, deciding: Boolean = false, definedAt: String? = null, block: () -> T): T {
            if (path == null) return block()
            val building = Walk.here().building
            building.addLast(
                Thunk(null, null, path, definedAt = definedAt, decidingAt = if (deciding) path else innermostNamed()?.decidingAt),
            )
            try {
                return block()
            } finally {
                building.removeLast()
            }
        }

        /** The innermost thunk being forced, if any. */
        fun forcing(): Thunk? = Walk.here().building.lastOrNull { it.forcing }

        /** A lookup fell back to its own fragment because [container] is still being built. */
        fun provisional(container: Thunk) {
            val frames = Walk.here().provisional
            if (frames.isNotEmpty()) frames[frames.lastIndex] = (frames.last() ?: identitySet()).apply { add(container) }
        }
    }
}
