package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError

/** An entry or a list item being read from [start]; malformed by its first [error] alone (SPEC §12.2). */
internal class OpenEntry(val start: Int) {
    var error: TreadleError? = null
        private set

    /** Where [error] was found: a refused character's place, or the token where the grammar found its error. */
    var errorAt: Int? = null
        private set

    /** The grammar's first error stops reading it, though an earlier refusal is its error (SPEC §12.2). */
    var stopped: Boolean = false

    /** What the lexers of the interpolations read in it refused, where no entry inside them claimed it. */
    val interpolatedRefusals: MutableList<TreadleError> = arrayListOf()

    fun fail(error: TreadleError, at: Int) {
        this.error = error
        errorAt = at
    }

    /** Back to its start, to be read again. */
    fun reset() = restore(Reading(null, null, stopped = false, refusals = 0))

    /** How far it has been read, to come back to. */
    data class Reading(val error: TreadleError?, val errorAt: Int?, val stopped: Boolean, val refusals: Int)

    fun reading(): Reading = Reading(error, errorAt, stopped, interpolatedRefusals.size)

    fun restore(reading: Reading) {
        error = reading.error
        errorAt = reading.errorAt
        stopped = reading.stopped
        interpolatedRefusals.subList(reading.refusals, interpolatedRefusals.size).clear()
    }
}

/** The entries being read, innermost last, and the one error each reports: its first, and nothing after it (SPEC §12.2). */
internal class EntryErrors(private val errors: Errors, refusals: Collection<TreadleError>) : Halting {
    private val open = arrayListOf<OpenEntry>()

    /** What the fragment's lexer refused, then what the lexer of each interpolation being read refused, innermost last. */
    private val lexers = arrayListOf(LexerErrors(refusals))

    override fun halted(): Boolean = open.lastOrNull()?.stopped == true

    fun begin(start: Int): OpenEntry = OpenEntry(start).also { open.add(it) }

    /** Ends [entry] at [until], claiming what the lexers refused in it: the first, said where that is the entry's error (SPEC §12.2). */
    fun end(entry: OpenEntry, until: Int) {
        close(entry)
        val refused = (lexers.flatMap { it.claim(entry.start, until) } + entry.interpolatedRefusals).minByOrNull { it.span.start }
        // An enclosing entry's refusal before this one is that entry's first error, and nothing after it is said.
        if (refusedAround(entry.start) != null) return
        if (refused != null && entry.error == null) {
            entry.fail(refused, refused.span.start)
            errors.report(refused)
        }
    }

    /** Whether what is read now is read on trial, and all it says taken back. */
    var onTrial = false
        private set

    /** Whether [read], reading on trial from [from] to the offset it answers, says nothing, a lexer included; all it says is taken back. */
    fun saysNothing(from: Int, read: () -> Int): Boolean {
        val entry = open.last()
        val reading = entry.reading()
        val reported = errors.size
        onTrial = true
        try {
            val through = read() - 1
            val lexersSaid = lexers.any { it.firstUnclaimedWithin(from, through) != null }
            return !lexersSaid && errors.size == reported && entry.reading() == reading
        } finally {
            onTrial = false
            errors.truncate(reported)
            entry.restore(reading)
            for (refusals in lexers) refusals.release(from)
        }
    }

    /** Ends [entry] claiming nothing, as a budget's exhaustion unwinds to the root entry. */
    fun abandon(entry: OpenEntry) = close(entry)

    private fun close(entry: OpenEntry) = check(open.removeAt(open.lastIndex) === entry) { "an entry ends inside the one opened after it" }

    /** Back to [entry], to be read again: its error and the entries opened inside it are gone, and what they claimed is unclaimed. */
    fun rewind(entry: OpenEntry) {
        while (open.last() !== entry) open.removeAt(open.lastIndex)
        entry.reset()
        lexers.first().release(entry.start)
    }

    /** Reports the current entry's first error, at [foundAt], unless a refusal in it or around it is first; and stops reading it. */
    fun report(code: ErrorCode, span: Span, message: String, foundAt: Int, hint: () -> String?): TreadleError {
        val entry = open.lastOrNull()
        if (entry != null) {
            entry.stopped = true
            entry.error?.let { return it }
            refusedAround(foundAt)?.let { return it }
        }
        val error = TreadleError(code, span, emptyList(), hint) { message }
        entry?.fail(error, foundAt)
        errors.report(error)
        return error
    }

    /** Reports what leaves its entry well formed, a name bound twice, unless the entry has failed or a refusal before it explains it. */
    fun reportBeside(error: TreadleError) {
        val entry = open.lastOrNull()
        if (entry != null && (entry.error != null || refusedAround(error.span.start) != null)) return
        errors.report(error)
    }

    /** Reports nesting past `depth`, found at [foundAt], as the root [entry]'s error, unless a character refused before is (SPEC §11). */
    fun reportTooDeep(entry: OpenEntry, error: TreadleError, foundAt: Int) {
        if (entry.error != null || refusedBefore(entry, foundAt) != null) return
        entry.fail(error, foundAt)
        errors.report(error)
    }

    /** What [read] reads of an interpolation whose lexer refused [refusals], each in its place in its entry (SPEC §12.2). */
    fun <T> interpolated(refusals: Collection<TreadleError>, read: () -> T): T {
        val said = LexerErrors(refusals)
        lexers.add(said)
        val value = try {
            read()
        } finally {
            lexers.removeAt(lexers.lastIndex)
        }
        val entry = open.lastOrNull()
        if (entry == null) {
            said.unclaimed().forEach(errors::report)
        } else {
            entry.interpolatedRefusals += said.unclaimed()
        }
        return value
    }

    /** What the fragment's lexer refused outside every entry, each reported on its own. */
    fun reportUnclaimed() {
        lexers.first().unclaimed().forEach(errors::report)
    }

    /** The first character a lexer refused through [at] in an open entry that no entry inside it claimed. */
    private fun refusedAround(at: Int): TreadleError? = open.firstNotNullOfOrNull { refusedBefore(it, at) }

    /** The first character a lexer refused in [entry] through [at] that no entry inside it claimed. */
    private fun refusedBefore(entry: OpenEntry, at: Int): TreadleError? =
        (lexers.mapNotNull { it.firstUnclaimedWithin(entry.start, at) } + entry.interpolatedRefusals)
            .filter { it.span.start <= at }
            .minByOrNull { it.span.start }
}

/** What a lexer said, in source order; each is claimed by the entry it falls in (SPEC §12.2). */
private class LexerErrors(said: Collection<TreadleError>) {
    private val said: List<TreadleError> = said.sortedBy { it.span.start }
    private val starts: IntArray = IntArray(this.said.size) { this.said[it].span.start }

    /** Where a search from each goes next: to itself while it is unclaimed, else toward the next one that is. */
    private val next: IntArray = IntArray(this.said.size) { it }

    /** The first one no entry has claimed in `[from, through]`. */
    fun firstUnclaimedWithin(from: Int, through: Int): TreadleError? =
        unclaimedFrom(firstAt(from)).takeIf { it < said.size && starts[it] <= through }?.let(said::get)

    /** Claims those unclaimed in `[from, until)`, in order. */
    fun claim(from: Int, until: Int): List<TreadleError> {
        val claimed = arrayListOf<TreadleError>()
        var index = unclaimedFrom(firstAt(from))
        while (index < said.size && starts[index] < until) {
            claimed += said[index]
            next[index] = index + 1
            index = unclaimedFrom(index + 1)
        }
        return claimed
    }

    /** Unclaims those at or after [from], for an entry read again. */
    fun release(from: Int) {
        val first = firstAt(from)
        for (index in first until said.size) next[index] = index
        for (index in 0 until first) if (next[index] > first) next[index] = first
    }

    fun unclaimed(): List<TreadleError> = said.filterIndexed { index, _ -> next[index] == index }

    private fun firstAt(offset: Int): Int {
        val found = starts.binarySearch(offset)
        if (found < 0) return -found - 1
        var index = found
        while (index > 0 && starts[index - 1] == offset) index--
        return index
    }

    /** The first unclaimed one at or after [index], the way there shortened for the next search. */
    private fun unclaimedFrom(index: Int): Int {
        var found = index
        while (found < said.size && next[found] != found) found = next[found]
        var step = index
        while (step < found) {
            val after = next[step]
            next[step] = found
            step = after
        }
        return found
    }
}
