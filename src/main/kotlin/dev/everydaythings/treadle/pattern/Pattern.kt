package dev.everydaythings.treadle.pattern

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.UnicodeEscape
import dev.everydaythings.treadle.counted
import dev.everydaythings.treadle.nestedTooDeep
import dev.everydaythings.treadle.onWideStackOr
import dev.everydaythings.treadle.patternText
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.scanCodePointEscape
import dev.everydaythings.treadle.syntax.coversPoint
import dev.everydaythings.treadle.withinHostStack
import dev.everydaythings.treadle.writtenText

/** The portable regex subset's matcher (SPEC §8.2): anchored, by code point, and linear, unlike `java.util.regex`. */
public class Pattern internal constructor(
    /** The pattern as written, between its backticks. */
    public val source: String,
    private val program: IntArray,
    private val classes: List<CharacterClass>,
    /** The budgets it was compiled within, which a host's match runs within too. */
    private val budgets: Budgets,
) {
    /** Whether [subject] matches, whole, each step charged to [budget]. */
    internal fun matches(subject: String, budget: Budget): Boolean =
        ThompsonMatcher(program, classes, subject, budget.patternBudget(source)).matches()

    /** Whether [subject] matches, whole; past the `patternSteps` it was compiled within, a [PatternException] (SPEC §11). */
    @Throws(PatternException::class)
    public fun matches(subject: String): Boolean {
        val budget = Budget(budgets.withSteps(Long.MAX_VALUE))
        val matched = matches(subject, budget)
        budget.exhaustion?.let { throw PatternException(it.code, it.message, null) }
        return matched
    }

    override fun toString(): String = patternText(source)

    /** One source, matched within one `patternSteps`: two such patterns answer every subject alike. */
    override fun equals(other: Any?): Boolean =
        other is Pattern && other.source == source && other.budgets.patternSteps == budgets.patternSteps

    override fun hashCode(): Int = 31 * source.hashCode() + budgets.patternSteps.hashCode()

    public companion object {
        /** The pattern [source] writes, or a [PatternException] saying what the portable subset refuses. */
        @JvmStatic
        @JvmOverloads
        @Throws(PatternException::class)
        public fun compile(source: String, options: PatternOptions = PatternOptions()): Pattern = withinHostStack(
            { compile(source, options.budgets) },
            overflowed = { throw tooDeep() },
        )

        /** The pattern a document's text writes: one nested past even the wide stack is refused as too deep, at the pattern (SPEC §11). */
        internal fun compile(source: String, budgets: Budgets): Pattern = onWideStackOr({
            val parsed = PatternParser(source, budgets).parse()
            Pattern(source, PatternCompiler(budgets).compile(parsed.root), parsed.classes, budgets)
        }) { throw tooDeep() }

        private fun tooDeep() = PatternException(ErrorCode.BUDGET_DEPTH, nestedTooDeep("this pattern").message, null)
    }
}

/** How [Pattern.compile] reads a pattern. */
public class PatternOptions(
    /** The budgets of SPEC §11; a pattern reads `depth`, `patternProgram`, and `patternSteps` for each match. */
    public val budgets: Budgets = Budgets.DEFAULT,
) {
    /** These options with [budgets]. */
    public fun withBudgets(budgets: Budgets): PatternOptions = PatternOptions(budgets)

    override fun toString(): String = "PatternOptions(budgets=$budgets)"
}

/** What the portable subset refuses in a pattern, and where: [offset] counts UTF-16 units into its source. */
public class PatternException internal constructor(
    /** `pattern-syntax`, `pattern-refused`, or a pattern budget's exhaustion. */
    public val code: ErrorCode,
    message: String,
    /** Where in the source the construct refused begins, in UTF-16 units; null where the whole pattern is at fault. */
    public val offset: Int?,
) : IllegalArgumentException(message)

/** A pattern as parsed, before it is compiled. */
private sealed interface Node {
    /** Matches without consuming input, so a quantifier over it, `(a?)*`, would never terminate and is refused. */
    val nullable: Boolean

    data object Empty : Node {
        override val nullable: Boolean get() = true
    }

    data class Literal(val codePoint: Int) : Node {
        override val nullable: Boolean get() = false
    }

    data object AnyCharacter : Node {
        override val nullable: Boolean get() = false
    }

    /** One of the parsed pattern's character classes, by its index. */
    data class Class(val index: Int) : Node {
        override val nullable: Boolean get() = false
    }

    data class Sequence(val parts: List<Node>) : Node {
        override val nullable: Boolean get() = parts.all { it.nullable }
    }

    data class Alternation(val parts: List<Node>) : Node {
        override val nullable: Boolean get() = parts.any { it.nullable }
    }

    data class Repeat(val body: Node, val min: Int, val max: Int?) : Node {
        override val nullable: Boolean get() = min == 0
    }
}

/** Code-point ranges, sorted, as low and high pairs; [negated] flips membership. */
internal class CharacterClass(val ranges: IntArray, val negated: Boolean) {
    operator fun contains(codePoint: Int): Boolean = ranges.coversPoint(codePoint) != negated
}

private class ParsedPattern(val root: Node, val classes: List<CharacterClass>)

/** `patternProgram` refusing a pattern, whose size belongs to the whole of it (SPEC §11). */
private fun programPast(budgets: Budgets): String =
    "this pattern compiles to more than ${counted(budgets.patternProgram, "instruction")} — " +
        "a bounded quantifier is compiled once per repetition"

/** A quantifier's count as written, of any length, compared by its digits (SPEC §8.2). */
private class Count(written: String) : Comparable<Count> {
    private val digits = written.trimStart('0')

    /** A bounded quantifier compiles to copies, so a count past `Int` is past any `patternProgram`, as the compiler finds (SPEC §11). */
    val clamped: Int = if (digits.length > 10) Int.MAX_VALUE else minOf(digits.ifEmpty { "0" }.toLong(), Int.MAX_VALUE.toLong()).toInt()

    override fun compareTo(other: Count): Int = compareValuesBy(this, other, { it.digits.length }, { it.digits })

    companion object {
        val ZERO = Count("0")
        val ONE = Count("1")
    }
}

private const val CLOSES_NO_GROUP = "this `)` closes no group — write `\\)` for the character"

private class PatternParser(private val source: String, private val budgets: Budgets) {
    private val maxDepth: Int = budgets.depth
    private var position = 0
    private var depth = 0
    private val classes = arrayListOf<CharacterClass>()

    fun parse(): ParsedPattern {
        val root = alternation()
        if (position < source.length) refuse(ErrorCode.PATTERN_SYNTAX, CLOSES_NO_GROUP)
        return ParsedPattern(root, classes)
    }

    private fun alternation(): Node {
        val parts = arrayListOf(sequence())
        while (position < source.length && source[position] == '|') {
            position++
            parts.add(sequence())
        }
        return parts.singleOrNull() ?: Node.Alternation(parts)
    }

    private fun sequence(): Node {
        val parts = arrayListOf<Node>()
        while (position < source.length && source[position] != '|' && source[position] != ')') parts.add(quantified())
        return when (parts.size) {
            0 -> Node.Empty
            1 -> parts[0]
            else -> Node.Sequence(parts)
        }
    }

    private fun quantified(): Node {
        val start = position
        val atom = atom()
        if (position >= source.length) return atom
        val quantifier = position
        val (min, max) = when (source[position]) {
            '?' -> {
                position++
                Count.ZERO to Count.ONE
            }
            '*' -> {
                position++
                Count.ZERO to null
            }
            '+' -> {
                position++
                Count.ONE to null
            }
            '{' -> braceQuantifier() ?: return atom
            else -> return atom
        }
        // Whole-string matching makes greed unobservable; ignoring the marker would let one pattern mean two things.
        if (position < source.length && (source[position] == '?' || source[position] == '+')) {
            val written = source.substring(quantifier, position)
            val kind = if (source[position] == '?') "lazy" else "possessive"
            refuse(ErrorCode.PATTERN_REFUSED, "${quoted(written + source[position])} is a $kind quantifier — write ${quoted(written)}")
        }
        if (atom.nullable) {
            refuse(
                ErrorCode.PATTERN_REFUSED,
                "this quantifier repeats what can match nothing — make each repetition match at least one character",
                start,
            )
        }
        if (max != null && max < min) {
            val (low, high) = source.substring(quantifier + 1, position - 1).split(',')
            refuse(ErrorCode.PATTERN_REFUSED, "${quoted("{$low,$high}")} counts down — write ${quoted("{$high,$low}")}", quantifier)
        }
        return Node.Repeat(atom, min.clamped, max?.clamped)
    }

    /** `{n}` or `{n,}` or `{n,m}`; null where the brace is a literal one, as in `a{x}`. */
    private fun braceQuantifier(): Pair<Count, Count?>? {
        val start = position
        position++
        val min = count() ?: run {
            position = start
            return null
        }
        if (position < source.length && source[position] == '}') {
            position++
            return min to min
        }
        if (position < source.length && source[position] == ',') {
            position++
            val max = count()
            if (position < source.length && source[position] == '}') {
                position++
                return min to max
            }
        }
        position = start
        return null
    }

    private fun count(): Count? {
        val start = position
        // ASCII only: isDigit also reads ٣ and ２, and `x{٣}` is that text (SPEC §8.2).
        while (position < source.length && source[position] in '0'..'9') position++
        if (position == start) return null
        return Count(source.substring(start, position))
    }

    private fun atom(): Node {
        if (position >= source.length) return Node.Empty
        val start = position
        return when (val char = source[position]) {
            '(' -> group(start)
            '[' -> Node.Class(characterClass())
            '.' -> {
                position++
                Node.AnyCharacter
            }
            '\\' -> escape()
            '^', '$' -> refuse(ErrorCode.PATTERN_REFUSED, "`$char` anchors nothing — a pattern always matches the whole string", start)
            ')' -> refuse(ErrorCode.PATTERN_SYNTAX, CLOSES_NO_GROUP, start)
            '*', '+', '?' -> refuse(ErrorCode.PATTERN_SYNTAX, "`$char` has nothing to repeat — write `\\$char` for the character", start)
            else -> {
                val codePoint = source.codePointAt(position)
                position += Character.charCount(codePoint)
                Node.Literal(codePoint)
            }
        }
    }

    private fun group(start: Int): Node {
        position++
        // No `(?…)`: groups capture nothing, so `(?:` opts out of nothing, and lookaround is not regular.
        if (position < source.length && source[position] == '?') {
            refuse(ErrorCode.PATTERN_REFUSED, "`(?` begins a group modifier — write a plain `( … )` group", start)
        }
        // Groups recurse here, in the compiler and in `nullable`, so `depth` bounds a document's nesting.
        if (++depth > maxDepth) refuse(ErrorCode.BUDGET_DEPTH, "this pattern nests groups deeper than ${counted(maxDepth, "level")}", start)
        val inner = alternation()
        depth--
        if (position >= source.length || source[position] != ')') refuse(ErrorCode.PATTERN_SYNTAX, "this `(` is never closed", start)
        position++
        return inner
    }

    private fun escape(): Node = when (val item = escaped(inClass = false)) {
        is ClassItem.CodePoint -> Node.Literal(item.value)
        is ClassItem.Shorthand -> Node.Class(addClass(item.characters))
    }

    /** An escape from its backslash: a code point, or a shorthand's set, never negated [inClass]. */
    private fun escaped(inClass: Boolean): ClassItem {
        val start = position
        position++
        if (position >= source.length) {
            refuse(ErrorCode.PATTERN_SYNTAX, "the pattern ends in a lone `\\` — write `\\\\` for the character", start)
        }
        val char = source[position]
        // `\D \W \S` in a class would intersect a negation with a union: not worth two readings.
        if (inClass && char in "DWS") {
            refuse(
                ErrorCode.PATTERN_REFUSED,
                "`\\$char` cannot be used in a character class — negate the class instead, as `[^\\${char.lowercaseChar()}]`",
                start,
            )
        }
        SHORTHANDS[char]?.let {
            position++
            return ClassItem.Shorthand(it)
        }
        CONTROLS[char]?.let {
            position++
            return ClassItem.CodePoint(it)
        }
        if (char == 'u') return ClassItem.CodePoint(unicodeEscape(start))
        if (char in ESCAPABLE) {
            position++
            return ClassItem.CodePoint(char.code)
        }
        // A backreference makes a pattern non-regular, and its matching nonlinear (SPEC §8.2).
        if (char in '1'..'9') {
            refuse(ErrorCode.PATTERN_REFUSED, "`\\$char` is a backreference — a group captures nothing to refer to", start)
        }
        val escaped = String(Character.toChars(source.codePointAt(position)))
        refuse(
            ErrorCode.PATTERN_REFUSED,
            "${quoted(writtenText("\\$escaped"))} is no pattern escape — " +
                "the escapes are `\\d \\w \\s`, their capitals, `\\n \\t \\r \\f \\v \\0`, `\\u` and the pattern's punctuation",
            start,
        )
    }

    /** `\uXXXX` or `\u{X…}`, as a string writes it (SPEC §8.2). */
    private fun unicodeEscape(start: Int): Int {
        val escape = scanCodePointEscape(source, position + 1)
        position = escape.end
        return when (escape) {
            is UnicodeEscape.Ok -> escape.codePoint
            is UnicodeEscape.Bad -> refuse(ErrorCode.PATTERN_SYNTAX, escape.problem, start)
        }
    }

    /** `[…]` or `[^…]`, as the index of the class it adds. */
    private fun characterClass(): Int {
        val start = position
        position++
        val negated = position < source.length && source[position] == '^'
        if (negated) position++
        val ranges = arrayListOf<Int>()
        var any = false
        while (position < source.length && source[position] != ']') {
            any = true
            val low = position
            when (val item = classItem()) {
                // [escaped] refuses negated shorthands, so a shorthand here is a positive set, spliced in.
                is ClassItem.Shorthand -> item.characters.ranges.forEach { ranges.add(it) }
                is ClassItem.CodePoint ->
                    if (position + 1 < source.length && source[position] == '-' && source[position + 1] != ']') {
                        val lowText = source.substring(low, position)
                        position++
                        val high = position
                        when (val end = classItem()) {
                            is ClassItem.CodePoint -> {
                                if (end.value < item.value) {
                                    val highText = source.substring(high, position)
                                    refuse(
                                        ErrorCode.PATTERN_SYNTAX,
                                        "${quoted(writtenText("$lowText-$highText"))} runs backwards — " +
                                            "write ${quoted(writtenText("$highText-$lowText"))}",
                                        low,
                                    )
                                }
                                ranges.add(item.value)
                                ranges.add(end.value)
                            }
                            is ClassItem.Shorthand -> refuse(
                                ErrorCode.PATTERN_SYNTAX,
                                "${quoted(writtenText(source.substring(high, position)))} cannot end a range — " +
                                    "a range's ends are single characters",
                                high,
                            )
                        }
                    } else {
                        ranges.add(item.value)
                        ranges.add(item.value)
                    }
            }
        }
        if (position >= source.length) refuse(ErrorCode.PATTERN_SYNTAX, "this `[` is never closed", start)
        position++
        if (!any) refuse(ErrorCode.PATTERN_SYNTAX, "an empty character class — write `\\]` for the character `]`", start)
        return addClass(CharacterClass(merged(ranges), negated))
    }

    private sealed interface ClassItem {
        data class CodePoint(val value: Int) : ClassItem

        data class Shorthand(val characters: CharacterClass) : ClassItem
    }

    private fun classItem(): ClassItem {
        if (source[position] == '\\') return escaped(inClass = true)
        val codePoint = source.codePointAt(position)
        position += Character.charCount(codePoint)
        return ClassItem.CodePoint(codePoint)
    }

    private fun addClass(characters: CharacterClass): Int {
        classes.add(characters)
        return classes.lastIndex
    }

    /** Low and high pairs, sorted, with overlapping and adjacent ranges merged. */
    private fun merged(flat: List<Int>): IntArray {
        val pairs = (flat.indices step 2).map { flat[it] to flat[it + 1] }.sortedBy { it.first }
        val merged = arrayListOf<Int>()
        for ((low, high) in pairs) {
            if (merged.isNotEmpty() && low <= merged[merged.lastIndex] + 1) {
                merged[merged.lastIndex] = maxOf(merged[merged.lastIndex], high)
            } else {
                merged.add(low)
                merged.add(high)
            }
        }
        return merged.toIntArray()
    }

    private fun refuse(code: ErrorCode, message: String, offset: Int? = position): Nothing = throw PatternException(code, message, offset)

    private companion object {
        /** Normative definitions, so two implementations cannot drift. */
        val DIGIT = CharacterClass(intArrayOf('0'.code, '9'.code), false)
        val WORD = CharacterClass(intArrayOf('0'.code, '9'.code, 'A'.code, 'Z'.code, '_'.code, '_'.code, 'a'.code, 'z'.code), false)
        val SPACE = CharacterClass(intArrayOf('\t'.code, '\r'.code, ' '.code, ' '.code), false)

        val SHORTHANDS: Map<Char, CharacterClass> = mapOf(
            'd' to DIGIT,
            'D' to CharacterClass(DIGIT.ranges, true),
            'w' to WORD,
            'W' to CharacterClass(WORD.ranges, true),
            's' to SPACE,
            'S' to CharacterClass(SPACE.ranges, true),
        )

        val CONTROLS: Map<Char, Int> =
            mapOf('n' to '\n'.code, 't' to '\t'.code, 'r' to '\r'.code, 'f' to '\u000C'.code, 'v' to '\u000B'.code, '0' to 0)

        /** Exactly the grammar's own punctuation: escaping anything else, like `\!`, is nearly always a typo. */
        val ESCAPABLE: Set<Char> = "\\/.*+?()[]{}|^$-".toSet()
    }
}

/** The opcodes of a compiled pattern's instructions, each three ints (opcode, first, second) in a flat array. */
private object Op {
    const val CHAR = 0
    const val CLASS = 1
    const val ANY = 2
    const val SPLIT = 3
    const val JUMP = 4
    const val MATCH = 5
}

private class PatternCompiler(private val budgets: Budgets) {
    private val program = arrayListOf<Int>()

    fun compile(root: Node): IntArray {
        emit(root)
        instruction(Op.MATCH, 0, 0)
        return program.toIntArray()
    }

    private fun emit(node: Node) {
        when (node) {
            is Node.Empty -> Unit
            is Node.Literal -> instruction(Op.CHAR, node.codePoint, 0)
            is Node.Class -> instruction(Op.CLASS, node.index, 0)
            is Node.AnyCharacter -> instruction(Op.ANY, 0, 0)
            is Node.Sequence -> node.parts.forEach { emit(it) }
            is Node.Alternation -> alternation(node)
            is Node.Repeat -> repetition(node)
        }
    }

    /** Each part but the last splits to itself or on to the next, and jumps to the common end. */
    private fun alternation(node: Node.Alternation) {
        val jumps = arrayListOf<Int>()
        for ((index, part) in node.parts.withIndex()) {
            if (index == node.parts.lastIndex) {
                emit(part)
            } else {
                val split = instruction(Op.SPLIT, 0, 0)
                patch(split, 1, next())
                emit(part)
                jumps.add(instruction(Op.JUMP, 0, 0))
                patch(split, 2, next())
            }
        }
        val end = next()
        jumps.forEach { patch(it, 1, end) }
    }

    /** Bounded quantifiers expand, `a{1,500}` to 500 copies: the growth `patternProgram` bounds. */
    private fun repetition(node: Node.Repeat) {
        val max = node.max
        repeat(node.min) { emit(node.body) }
        if (max == null) {
            // `x*` and `x+` share this loop; `+` already emitted its one mandatory copy above.
            val loop = next()
            val split = instruction(Op.SPLIT, 0, 0)
            patch(split, 1, next())
            emit(node.body)
            instruction(Op.JUMP, loop, 0)
            patch(split, 2, next())
        } else {
            val splits = arrayListOf<Int>()
            repeat(max - node.min) {
                val split = instruction(Op.SPLIT, 0, 0)
                patch(split, 1, next())
                splits.add(split)
                emit(node.body)
            }
            val end = next()
            splits.forEach { patch(it, 2, end) }
        }
    }

    /** Where the next instruction will be. */
    private fun next(): Int = program.size

    private fun instruction(opcode: Int, first: Int, second: Int): Int {
        val index = program.size
        program.add(opcode)
        program.add(first)
        program.add(second)
        checkSize()
        return index
    }

    private fun patch(instruction: Int, slot: Int, target: Int) {
        program[instruction + slot] = target
    }

    private fun checkSize() {
        if (program.size / 3 > budgets.patternProgram) {
            throw PatternException(ErrorCode.BUDGET_PATTERN_PROGRAM, programPast(budgets), null)
        }
    }
}

/** A Thompson simulation: each instruction scheduled once per position, so work ≤ |subject| × |program| (SPEC §8.2). */
private class ThompsonMatcher(
    private val program: IntArray,
    private val classes: List<CharacterClass>,
    subject: String,
    private val budget: Budget.PatternBudget,
) {
    /** By code point, since matching is by code point and astral characters are real text. */
    private val codePoints: IntArray = subject.codePoints().toArray()

    private val instructions = program.size / 3

    /** Each instruction's last scheduled position: a thread reaching one already reached there is that thread. */
    private val scheduledAt = IntArray(instructions) { -1 }

    private var current = IntArray(instructions)
    private var currentCount = 0
    private var next = IntArray(instructions)
    private var nextCount = 0

    /** The closure walk's own stack, since a document controls split chains and host recursion could overflow. */
    private val pending = IntArray(instructions)

    /** Schedules [from] and what it splits or jumps to, at subject [position], into the next threads or the current. */
    private fun schedule(intoNext: Boolean, from: Int, position: Int) {
        var pendingCount = 0
        pending[pendingCount++] = from
        while (pendingCount > 0) {
            val instruction = pending[--pendingCount]
            val slot = instruction / 3
            if (scheduledAt[slot] == position) continue
            scheduledAt[slot] = position
            when (program[instruction]) {
                Op.SPLIT -> {
                    pending[pendingCount++] = program[instruction + 2]
                    pending[pendingCount++] = program[instruction + 1]
                }
                Op.JUMP -> pending[pendingCount++] = program[instruction + 1]
                else -> if (intoNext) next[nextCount++] = instruction else current[currentCount++] = instruction
            }
        }
    }

    fun matches(): Boolean {
        schedule(intoNext = false, from = 0, position = 0)
        var position = 0
        while (true) {
            // Anchored: a match counts only once the whole subject is consumed.
            if (position == codePoints.size) {
                for (index in 0 until currentCount) if (program[current[index]] == Op.MATCH) return true
            }
            if (position >= codePoints.size || currentCount == 0) return false
            val codePoint = codePoints[position]
            nextCount = 0
            for (index in 0 until currentCount) {
                if (!budget.step()) return false
                val instruction = current[index]
                val consumes = when (program[instruction]) {
                    Op.CHAR -> codePoint == program[instruction + 1]
                    Op.CLASS -> codePoint in classes[program[instruction + 1]]
                    Op.ANY -> codePoint != '\n'.code
                    else -> false
                }
                if (consumes) schedule(intoNext = true, from = instruction + 3, position = position + 1)
            }
            val swap = current
            current = next
            next = swap
            currentCount = nextCount
            position++
        }
    }
}
