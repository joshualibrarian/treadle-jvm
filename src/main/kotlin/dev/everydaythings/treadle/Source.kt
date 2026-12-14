package dev.everydaythings.treadle

import dev.everydaythings.treadle.syntax.BYTE_ORDER_MARK
import dev.everydaythings.treadle.syntax.nfc

/** A named source text, one part of a bundle; a name like `locale/es` selects a facet key (SPEC §2.7, §6.3). */
public class Fragment @JvmOverloads constructor(
    name: String,
    /** Its text. */
    public val source: String,
    /** The file it was read from, which orders two fragments of one name (SPEC §2.7); null for text no file holds. */
    public val path: String? = null,
) {
    /** Its name in the bundle, in NFC: `recipe`, `locale/es` (SPEC §2.7). */
    public val name: String = nfc(name)

    /** The bundle a `use` imported this copy from, by the name the `use` gives; null for a fragment of the bundle loaded (SPEC §2.8). */
    internal var bundle: String? = null
        private set

    /** Its place in the load that reads it, an index into [Evaluation.fragments]; null outside one. */
    internal var placeInLoad: Int? = null

    /** What the load that reads this copy of it said: a fault it said is said by no load it hands its values to (SPEC §12.6). */
    internal var said: Errors? = null

    /** The fragment this one is a load's copy of. */
    private var original: Fragment? = null

    /** Read by another load, whose value this load was handed (SPEC §12.6). */
    private var ofAnotherLoad: Boolean = false

    /** The fragment as the host gave it, which a load's copy stands for. */
    internal val given: Fragment get() = original ?: this

    /** As a place names it: `main`, or `B:main` for a fragment of the bundle `use B` imports (SPEC §2.8). */
    internal val placeName: String get() = bundle?.let { "$it:$name" } ?: name

    /** The same text at no place, as a load says the fragment of another load whose value it was handed (SPEC §12.6). */
    internal val unplaced: Fragment by lazy { copy().also { it.ofAnotherLoad = true } }

    /** Its index in [Evaluation.fragments], [Span.HOST_FRAGMENT_INDEX] for another load's, null for one no load read. */
    internal val index: Int? get() = placeInLoad ?: Span.HOST_FRAGMENT_INDEX.takeIf { ofAnotherLoad }

    private val lineStarts: IntArray by lazy {
        val starts = arrayListOf(0)
        source.forEachIndexed { index, char -> if (char == '\n') starts.add(index + 1) }
        starts.toIntArray()
    }

    /** The 1-based line and column of a UTF-16 [offset], the column counting code points; a leading byte-order mark is none (SPEC §2.1). */
    public fun positionOf(offset: Int): Position {
        val clamped = offset.coerceIn(0, source.length)
        var low = 0
        var high = lineStarts.size - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (lineStarts[middle] <= clamped) low = middle else high = middle - 1
        }
        val lineStart = if (low == 0 && source.startsWith(BYTE_ORDER_MARK) && clamped > 0) 1 else lineStarts[low]
        return Position(low + 1, source.codePointCount(lineStart, clamped) + 1)
    }

    /** The UTF-16 offset at which [line] begins. */
    internal fun lineStart(line: Int): Int = lineStarts[(line - 1).coerceIn(lineStarts.indices)]

    internal fun lineText(line: Int): String {
        val index = line - 1
        if (index !in lineStarts.indices) return ""
        val start = lineStarts[index]
        val end = if (index + 1 < lineStarts.size) lineStarts[index + 1] - 1 else source.length
        return source.substring(start, end.coerceAtLeast(start)).trimEnd('\r')
    }

    override fun equals(other: Any?): Boolean = this === other || other is Fragment && name == other.name && source == other.source

    override fun hashCode(): Int = 31 * name.hashCode() + source.hashCode()

    override fun toString(): String = "Fragment($name)"

    /** The same text as a load reads it, to be given its own place in that load; [bundle], the import it is read from. */
    internal fun copy(bundle: String? = this.bundle): Fragment = Fragment(name, source, path).also {
        it.original = given
        it.bundle = bundle
    }
}

/** A 1-based line and column, the column counting code points. */
public class Position internal constructor(public val line: Int, public val column: Int) {
    override fun equals(other: Any?): Boolean = this === other || other is Position && line == other.line && column == other.column

    override fun hashCode(): Int = 31 * line + column

    override fun toString(): String = "Position(line=$line, column=$column)"
}

/** A half-open range of a fragment's UTF-16 offsets; [SYNTHETIC] for a value no source wrote. */
public class Span(
    fragment: Fragment?,
    /** Its first UTF-16 offset. */
    public val start: Int,
    /** The UTF-16 offset just past it. */
    public val end: Int,
) {
    /** The fragment as the load that read it placed it there, a copy of the host's; null for [SYNTHETIC]. */
    internal val placed: Fragment? = fragment

    /** The fragment it is a range of, the very object the host gave; null for [SYNTHETIC]. */
    public val fragment: Fragment? get() = placed?.given

    /** The bundle a `use` imported its fragment from, by the name the `use` gives; null for the bundle loaded (SPEC §2.8). */
    public val bundle: String? get() = placed?.bundle

    /** Its fragment as a place names it: `main`, or `B:main` for a fragment of the bundle `use B` imports; null for [SYNTHETIC]. */
    public val placeName: String? get() = placed?.placeName

    /** The 1-based line it starts on; 0 where it has no fragment. */
    public val line: Int get() = position.line

    /** The 1-based column it starts at; 0 where it has no fragment. */
    public val column: Int get() = position.column

    /** Its fragment's index in [Evaluation.fragments]; [HOST_FRAGMENT_INDEX] for another load's fragment (SPEC §12.6). */
    public val fragmentIndex: Int? get() = placed?.index

    internal val position: Position get() = placed?.positionOf(start) ?: Position(0, 0)

    internal val isWritten: Boolean get() = placed != null

    /** Whether this span begins within [outer]'s text, both in one fragment. */
    internal fun startsWithin(outer: Span): Boolean =
        isWritten && placed === outer.placed && start >= outer.start && start < maxOf(outer.end, outer.start + 1)

    /** This span as the load that read [fragments] says it: another load's fragment is named, with no place here (SPEC §12.6). */
    internal fun among(fragments: List<Fragment>): Span {
        val place = placed?.placeInLoad ?: return this
        return if (fragments.getOrNull(place) === placed.given) this else copy(placed = placed.unplaced)
    }

    internal fun copy(placed: Fragment? = this.placed, start: Int = this.start, end: Int = this.end): Span = Span(placed, start, end)

    /** From this span's start to [other]'s end, where both are in one fragment. */
    internal fun through(other: Span): Span =
        if (placed !== other.placed) this else Span(placed, minOf(start, other.start), maxOf(end, other.end))

    /** The same offsets of equal fragments, read from one bundle: one place, in this load or another of the same text. */
    override fun equals(other: Any?): Boolean = this === other ||
        other is Span && start == other.start && end == other.end && fragment == other.fragment && bundle == other.bundle

    override fun hashCode(): Int = 31 * (31 * fragment.hashCode() + start) + end

    override fun toString(): String = when (placed) {
        null -> "<synthetic>"
        else -> "${placed.placeName}:$line:$column"
    }

    public companion object {
        /** The [fragmentIndex] of a fragment another load read, in a value handed over from it (SPEC §12.6). */
        public const val HOST_FRAGMENT_INDEX: Int = -1

        /** The span of a value no source wrote: a host's, or the evaluator's own. */
        @JvmField public val SYNTHETIC: Span = Span(null, 0, 0)
    }
}
