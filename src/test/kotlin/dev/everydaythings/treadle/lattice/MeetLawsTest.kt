package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.load
import dev.everydaythings.treadle.value.Admission
import dev.everydaythings.treadle.value.Awaiting
import dev.everydaythings.treadle.value.AxisKeyValue
import dev.everydaythings.treadle.value.AxisKeysValue
import dev.everydaythings.treadle.value.BooleanValue
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.KeyPredicate
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.NullValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Top
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.canonicalText
import dev.everydaythings.treadle.value.identitySet
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail

/** The meet's laws (SPEC §3.3, §3.4) over generated values of every kind, seeded; a broken law prints the smallest document breaking it. */
class MeetLawsTest {
    @Test
    fun `the meet is commutative, in its value and in what it says`() =
        holds(Law("commutative", Agreement.VALUE_AND_CODES) { listOf("x: first & second") against listOf("x: second & first") })

    @Test
    fun `a meet written in place is commutative too`() = holds(
        Law("commutative in place", Agreement.VALUE) {
            listOf("x: ${first.source} & ${second.source}") against
                listOf("x: ${second.source} & ${first.source}")
        },
    )

    @Test
    fun `the meet is associative, through the names that hold each step`() = holds(
        Law("associative", Agreement.VALUE, excused = ::aStepIsAClaimsOwn) {
            val steps = listOf("ab: first & second", "bc: second & third")
            steps + "x: ab & third" against steps + "x: first & bc"
        },
    )

    /** A step's name may keep fewer arms than the chain where a claim's container is an operand; the chain says which (SPEC §3.4). */
    private fun aStepIsAClaimsOwn(case: Case, left: LawOutcome, right: LawOutcome): Boolean {
        val chain = case.fragments(Side(listOf("x: first & second & third")))
        val operands = (load(chain).root as KeyedValue).fields
        val claimAmong = listOf("first", "second", "third").any { name -> operands[name]?.value?.let(::holdsClaimContainer) == true }
        val asOne = outcome(chain, listOf("x"), Agreement.VALUE).value
        return claimAmong && (asOne == left.value || asOne == right.value)
    }

    private fun holdsClaimContainer(value: Value): Boolean = when (value) {
        is KeyedValue, is ListValue -> value.role == Role.CLAIM
        is DisjunctionValue -> value.arms.any { holdsClaimContainer(it.value) }
        else -> false
    }

    @Test
    fun `a chain of meets comes to one value however it is ordered`() =
        holds(Law("one chain", Agreement.VALUE) { listOf("x: first & second & third") against listOf("x: third & first & second") })

    @Test
    fun `the meet is idempotent`() = holds(
        Law("idempotent", Agreement.VALUE) {
            val again = "again: ${first.source}"
            listOf(again, "x: first & again") against listOf(again, "x: first")
        },
    )

    @Test
    fun `a meet with a disjunction meets each arm, as and meets or`() = holds(
        Law("distributive", Agreement.VALUE, excused = { case, _, _ -> (case.definitions + case.operands).any { it.marked } }) {
            val arms = listOf("first", "second")
            // An arm's own fault makes its disjunction ⊥; one its meet introduces drops it (SPEC §3.4, §12.2).
            val met = arms.map { "($it & third)" }
            val kept = if (arms.any { isBottom(this, it) }) met else met.filterNot { isBottom(this, it) }
            listOf("x: (first | second) & third") against listOf("x: ${kept.ifEmpty { met }.joinToString(" | ")}")
        },
    )

    /** Whether a `*` marks an arm here: the default is the meet's, which an arm met alone loses where it comes to one value (SPEC §3.4). */
    private val Term.marked: Boolean
        get() = when (this) {
            is DisjunctionTerm -> default != null || arms.any { it.marked }
            is StructTerm -> fields.any { it.value.marked } || keyRule?.marked == true
            is SequenceTerm -> entries.any { it.value.marked }
            is ListTerm -> items.any { it.marked } || tail?.marked == true
            is MeetTerm -> parts.any { it.marked }
            is Atom -> false
        }

    /** Whether [expression], written in [case]'s own fragment, holds a ⊥ at any depth, but one the whole load judges (SPEC §3.4). */
    private fun isBottom(case: Case, expression: String): Boolean {
        val seen = identitySet<Value>()
        fun holds(value: Value, depth: Int): Boolean = depth < MAX_DEPTH && seen.add(value) && when (value) {
            is Bottom -> value.error.code != ErrorCode.UNDECIDED
            is KeyedValue -> value.fields.values.any { holds(it.value, depth + 1) }
            is ListValue -> (value.items + listOfNotNull(value.tail)).any { holds(it, depth + 1) }
            is DisjunctionValue -> value.arms.any { holds(it.value, depth + 1) }
            else -> false
        }
        val read = (load(case.fragments(Side(listOf("x: $expression")))).root as? KeyedValue)?.fields?.get("x")?.value
        return read != null && holds(read, 0)
    }

    @Test
    fun `top is the meet's identity, on either side`() {
        holds(Law("`_` on the right", Agreement.VALUE_AND_CODES) { listOf("x: first & _") against listOf("x: first") })
        holds(Law("`_` on the left", Agreement.VALUE_AND_CODES) { listOf("x: _ & first") against listOf("x: first") })
    }

    @Test
    fun `⊥ absorbs every value, on either side`() {
        holds(Law("⊥ on the right", Agreement.BOTTOM) { listOf("x: first & (1 & 2)") against emptyList() })
        holds(Law("⊥ on the left", Agreement.BOTTOM) { listOf("x: (1 & 2) & first") against emptyList() })
    }

    @Test
    fun `a field written in several fragments comes to what one chain of their contributions does`() = holds(
        Law("split as one chain", Agreement.VALUE) {
            Side(listOf("x: first"), listOf(listOf("x: second"), listOf("x: third"))) to Side(listOf("x: first & second & third"))
        },
    )

    @Test
    fun `a field comes to one value at the root and one level down, in one chain or across fragments`() {
        holds(
            Law("nested in one chain", Agreement.VALUE_AND_CODES) {
                Side(listOf("x: first & second")) to Side(listOf("n: { x: first & second }"), at = listOf("n", "x"))
            },
        )
        holds(
            Law("nested across fragments", Agreement.VALUE) {
                Side(listOf("x: first"), listOf(listOf("x: second"))) to
                    Side(listOf("n: { x: first }"), listOf(listOf("n: { x: second }")), at = listOf("n", "x"))
            },
        )
        holds(
            Law("nested across three fragments", Agreement.VALUE) {
                Side(listOf("x: first"), listOf(listOf("x: second"), listOf("x: third"))) to
                    Side(listOf("n: { x: first }"), listOf(listOf("n: { x: second }"), listOf("n: { x: third }")), at = listOf("n", "x"))
            },
        )
    }

    @Test
    fun `a field written as one chain, as literals or across fragments, then edited in a later fragment, comes to one value`() {
        val chain = Side(listOf("x: first & second"), listOf(listOf("x = third")))
        holds(
            Law("edited, across fragments", Agreement.VALUE) {
                Side(listOf("x: first"), listOf(listOf("x: second"), listOf("x = third"))) to
                    chain
            },
        )
        holds(
            Law("edited, as literals", Agreement.VALUE) {
                Side(listOf("n: { x: first } & { x: second }"), listOf(listOf("n: { x = third }")), at = listOf("n", "x")) to chain
            },
        )
    }

    @Test
    fun `an edit read through a name hands over its value, as one written there would not`() = holds(
        Law("an edit read through a name", Agreement.VALUE) {
            listOf("e: { v = second }", "x: { v: first } & e") against listOf("x: { v: first } & { v: second }")
        },
    )

    @Test
    fun `documents the model gives one value come to it, however written`() {
        val broken = PINNED.filter { pinned -> pinnedOutcome(pinned, pinned.left) != pinnedOutcome(pinned, pinned.right) }.map { it.name }
        val fixed = PINNED.map { it.name }.filter { it in KNOWN_TO_BREAK && it !in broken }
        if (fixed.isNotEmpty()) fail("$fixed hold now: take them off KNOWN_TO_BREAK")
        val newlyBroken = broken.filter { it !in KNOWN_TO_BREAK }
        if (newlyBroken.isNotEmpty()) fail("$newlyBroken break: ${newlyBroken.map { name -> PINNED.first { it.name == name } }}")
    }

    @Test
    fun `a piece nested deep through a key rule's three arms costs steps in proportion to its depth`() {
        val name = "a nested piece's steps"
        val shallow = nestedPieceSteps(NESTED_PIECES)
        val deep = nestedPieceSteps(2 * NESTED_PIECES)
        val linear = deep <= shallow * 9 / 4
        if (name in KNOWN_TO_BREAK) {
            if (linear) fail("`$name` holds now: take it off KNOWN_TO_BREAK")
        } else if (!linear) {
            fail("$NESTED_PIECES pieces deep take $shallow steps, and ${2 * NESTED_PIECES} take $deep")
        }
    }

    /** Steps a load takes for a piece [depth] deep, each level met with the key rule's three arms: a part, an assembly or a sequence of assemblies. */
    private fun nestedPieceSteps(depth: Int): Long {
        val piece = (1..depth).fold("{ name: \"leaf\" }") { inner, _ -> "{ p: $inner }" }
        val source = """
            #assembly: { name?: #string, pattern`[a-z]+`: #piece }
            #part:     { kind: "panel" | "screw", pattern`[a-z]+`: #detail }
            #detail:   { name?: #string, _: _ }
            #piece:    (#part | #assembly | [ pattern`[a-z]+`: #assembly ])
            x: #assembly & $piece
        """.trimIndent()
        val evaluation = load(listOf(Fragment("t", source)))
        if (evaluation.verify().isNotEmpty()) fail("$source\nsays ${evaluation.verify()}")
        return evaluation.budget.stepsTaken
    }

    /** A document written two ways the model gives one value at `x`: [left]'s fragments and [right]'s, the first of each named `t`. */
    private data class Pinned(val name: String, val left: List<String>, val right: List<String>, val agreement: Agreement = Agreement.VALUE)

    private fun pinnedOutcome(pinned: Pinned, sources: List<String>): Pair<String, List<String>?> {
        val fragments = sources.mapIndexed { index, source -> Fragment(if (index == 0) "t" else "u$index", source) }
        val outcome = outcome(fragments, listOf("x"), pinned.agreement)
        return outcome.value to outcome.codes.takeIf { pinned.agreement == Agreement.VALUE_AND_CODES }
    }

    private enum class Agreement {
        /** The same value at `x`, and the same codes said, wherever each is said (SPEC §12.2). */
        VALUE_AND_CODES,

        /** The same value at `x`, what the load faults being ⊥; which part says so grouping and order decide (SPEC §12.2). */
        VALUE,

        /** The left side's `x` is ⊥. */
        BOTTOM,
    }

    /** Two documents, each [Side] a [Case] writes, that must agree where each reads, unless the SPEC [excused] their difference. */
    private class Law(
        val name: String,
        val agreement: Agreement,
        val excused: (Case, LawOutcome, LawOutcome) -> Boolean = { _, _, _ -> false },
        val sides: Case.() -> Pair<Side, Side>,
    )

    /** What a side of a law adds to a [Case]: [lines] in its own fragment, each further fragment's lines, and the path it reads. */
    private class Side(val lines: List<String>, val fragments: List<List<String>> = emptyList(), val at: List<String> = listOf("x"))

    /** Two sides, each the [lines][Side.lines] it adds to the case's own fragment, read at `x`. */
    private infix fun List<String>.against(other: List<String>): Pair<Side, Side> = Side(this) to Side(other)

    /** A case's definitions, `#D0` first, and its three operands, written as the fields `first`, `second` and `third`. */
    private class Case(val definitions: List<Term>, val operands: List<Term>) {
        val first: Term get() = operands[0]
        val second: Term get() = operands[1]

        fun fragments(side: Side): List<Fragment> = listOf(Fragment("t", document(side.lines))) +
            side.fragments.mapIndexed { index, lines -> Fragment("u$index", lines.joinToString("") { "$it\n" }) }

        private fun document(lines: List<String>): String = buildString {
            definitions.forEachIndexed { index, definition -> appendLine("#D$index: ${definition.source}") }
            listOf("first", "second", "third").forEachIndexed { index, name -> appendLine("$name: ${operands[index].source}") }
            lines.forEach(::appendLine)
        }

        fun smaller(): Sequence<Case> = sequence {
            operands.forEachIndexed { index, operand ->
                operand.smaller().forEach { yield(Case(definitions, operands.replaced(index, it))) }
            }
            definitions.forEachIndexed { index, definition ->
                definition.smaller().forEach { yield(Case(definitions.replaced(index, it), operands)) }
            }
        }
    }

    /** What a document comes to at [at], and the codes it says. */
    private class LawOutcome(val document: String, val at: String, val value: String, val codes: List<String>) {
        override fun toString(): String = "$document--> $at is $value, saying ${codes.ifEmpty { listOf("nothing") }}"
    }

    private fun outcome(fragments: List<Fragment>, at: List<String>, agreement: Agreement): LawOutcome {
        val evaluation = load(fragments)
        val read = at.fold<String, Value?>(evaluation.root) { container, name -> (container as? KeyedValue)?.fields?.get(name)?.value }
        val canonical = Canonical(evaluation, bottomInsideIsBottom = agreement == Agreement.VALUE)
        val value = read?.let { canonical.of(it) }?.let { if (it == FAULTED) "⊥" else it } ?: "absent"
        val document = fragments.joinToString("") { if (it === fragments.first()) it.source else "--- ${it.name}\n${it.source}" }
        return LawOutcome(document, at.joinToString("."), value, evaluation.verify().map { it.code.text }.sorted())
    }

    private fun outcome(case: Case, side: Side, agreement: Agreement): LawOutcome = outcome(case.fragments(side), side.at, agreement)

    /** The two outcomes of [law] on [case], where they disagree; null where the law holds. */
    private fun broken(law: Law, case: Case): Pair<LawOutcome, LawOutcome?>? {
        val (left, right) = law.sides(case)
        val leftOutcome = outcome(case, left, law.agreement)
        if (law.agreement == Agreement.BOTTOM) return if (leftOutcome.value == "⊥") null else leftOutcome to null
        val rightOutcome = outcome(case, right, law.agreement)
        val agree =
            leftOutcome.value == rightOutcome.value &&
                (law.agreement != Agreement.VALUE_AND_CODES || leftOutcome.codes == rightOutcome.codes)
        return if (agree || law.excused(case, leftOutcome, rightOutcome)) null else leftOutcome to rightOutcome
    }

    private fun holds(law: Law) {
        val random = Random(SEED + law.name.hashCode())
        val knownToBreak = law.name in KNOWN_TO_BREAK
        repeat(CASES) { index ->
            val generator = TermGenerator(random)
            val definitions = generator.definitions()
            val case = Case(definitions, List(3) { generator.claim(definitions.size) })
            broken(law, case) ?: return@repeat
            if (knownToBreak) return
            val smallest = shrunk(law, case)
            val (left, right) = checkNotNull(broken(law, smallest))
            fail(
                "the law `${law.name}` breaks (case $index of seed $SEED), shown at its " +
                    "smallest:\n\n$left\n\n${right ?: "but x should be ⊥"}",
            )
        }
        if (knownToBreak) fail("the law `${law.name}` holds now: take it off KNOWN_TO_BREAK")
    }

    /** [case] made as small as it goes while [law] still breaks on it. */
    private fun shrunk(law: Law, case: Case): Case {
        var smallest = case
        repeat(SHRINK_STEPS) {
            smallest = smallest.smaller().firstOrNull { broken(law, it) != null } ?: return smallest
        }
        return smallest
    }

    /** A value as the laws compare it, without what operand order may spell apart: field order, a unit, an arm's place (SPEC §3.7). */
    private class Canonical(private val evaluation: Evaluation, private val bottomInsideIsBottom: Boolean) {
        /** [value] unfolded to [MAX_DEPTH], so a shape that holds itself reads alike wherever its unfolding starts. */
        fun of(value: Value, depth: Int = 0): String {
            if (depth > MAX_DEPTH) return "…"
            val text = written(value, depth + 1)
            // A disjunction's arms carry their own roles.
            return if (value.role == Role.VOCABULARY && text != "⊥" && value !is DisjunctionValue) "$text'" else text
        }

        private fun written(value: Value, depth: Int): String = when (value) {
            is Bottom -> "⊥"
            is Top -> "_"
            is Awaiting -> "awaiting ${value.names.sorted()}"
            is NumberValue -> number(value)
            is StringValue -> "\"${value.value}\""
            is BooleanValue -> value.value.toString()
            is NullValue -> "null"
            is InstantValue -> "instant ${value.epochMillis}"
            is TaggedValue -> "${value.tag} ${value.text}"
            // A point or a level and an amount that meet are one value, spelled as the left operand is (SPEC §6.2).
            is QuantityValue -> "${evaluation.inBaseUnits(value)?.let(::number)} ${value.dimension.toSortedMap()}"
            is TypeValue -> "#${value.type.label}"
            is TagTypeValue -> "#${value.tag}"
            is RangeValue -> "${value.low?.let { of(it, depth) }.orEmpty()}..${value.high?.let { of(it, depth) }.orEmpty()}"
            is PatternValue -> "pattern`${value.pattern.source}`${if (value.isDatum) " datum" else ""}"
            is MeasureValue -> "~${value.name}"
            is AxisKeyValue -> "~${value.axis}.${value.key}"
            is AxisKeysValue -> "~${value.axis}._"
            is ConjunctionValue -> value.parts.map { of(it, depth) }.sorted().joinToString(" & ", "(", ")")
            is StructValue -> keyed(value, depth, "{", "}", sortFields = true) +
                if (value.conditionals.isEmpty()) "" else " with ${value.conditionals.size} conditionals"
            is SequenceValue -> keyed(value, depth, "[", "]", sortFields = false)
            is ListValue -> {
                val items = value.items.map { of(it, depth) }
                val tail = listOfNotNull(value.tail?.let { "...${of(it, depth)}" })
                when {
                    !bottomInsideIsBottom || value.role != Role.CLAIM -> (items + tail).joinToString(", ", "[", "]")
                    "⊥" in items -> "⊥"
                    FAULTED in items -> FAULTED
                    else -> (items + tail).joinToString(", ", "[", "]")
                }
            }
            is DisjunctionValue -> disjunction(value, depth)
            is FormulaValue -> "formula"
            is FunctionValue -> "function(${value.parameters.joinToString()})"
        }

        /** Its arms as a set, less an unmarked arm another wholly admits, as only equal arms merge (SPEC §3.4); ⊥ where one holds ⊥. */
        private fun disjunction(value: DisjunctionValue, depth: Int): String {
            val written = value.arms.map { it to of(it.value, depth) }
            if (bottomInsideIsBottom && written.any { (_, text) -> "⊥" in text }) return "⊥"
            val arms = written.filter { (_, text) -> !bottomInsideIsBottom || FAULTED !in text }
            val kept = arms.filter { (arm, text) ->
                arm.isDefault && value.ambiguity == null ||
                    arms.none { (other, otherText) -> otherText != text && admitsWholly(other.value, arm.value, text, depth) }
            }
            // Where two marks are written there is no default: which part says so is grouping's to decide, as a conflict's is (SPEC §3.4, §12.2).
            val marked = value.ambiguity == null
            val texts = kept.map { (arm, text) -> (if (marked && arm.isDefault) "*" else "") + text }.distinct().sorted()
            if (bottomInsideIsBottom && texts.size <= 1) return texts.singleOrNull()?.removePrefix("*") ?: "⊥"
            return texts.joinToString(" | ", "(", if (value.ambiguity != null && !bottomInsideIsBottom) ") ambiguous" else ")")
        }

        private fun admitsWholly(wider: Value, narrower: Value, narrowerText: String, depth: Int): Boolean {
            val meet = evaluation.evaluator.meet
            return of(meet.within(meet.context.copy(probing = true)) { meet.meet(narrower, wider) }, depth) == narrowerText
        }

        private fun keyed(value: KeyedValue, depth: Int, open: String, close: String, sortFields: Boolean): String {
            val values = value.fields.mapValues { (_, binding) -> of(binding.value, depth) }
            faultOf(value, values)?.let { return it }
            val fields = value.fields.entries.map { (key, binding) ->
                "$key${if (binding.isRequired) "!" else ""}${if (binding.isUnfilled) "?" else ""}: ${values.getValue(key)}"
            }
            // The rules as a set: of each literal's rules the first to admit a name applies, so one met twice adds nothing (SPEC §4.2).
            val rules = value.keyRules.map { rule ->
                "${predicate(rule.predicate)}: ${rule.shape?.let { of(it, depth) } ?: "_"}"
            }.distinct().sorted()
            val closed = if (value.isClosed) "closed " else ""
            return closed + ((if (sortFields) fields.sorted() else fields) + rules).joinToString(", ", open, close)
        }

        private fun predicate(predicate: KeyPredicate): String = when (predicate) {
            KeyPredicate.AnyKey -> "_"
            is KeyPredicate.Matching -> "pattern`${predicate.pattern.source}`"
            is KeyPredicate.Excluding -> "!pattern`${predicate.pattern.source}`"
            is KeyPredicate.AxisKeys -> "(~${predicate.axis.name})"
        }

        /** ⊥ for a claim holding ⊥ or a shape demanding one, [FAULTED] for a refused field or an unanswered demand, else null. */
        private fun faultOf(value: KeyedValue, values: Map<String, String>): String? {
            if (!bottomInsideIsBottom) return null
            val claim = value.role == Role.CLAIM
            val demanded = value.fields.filter { (_, binding) -> claim || binding.isRequired }.keys
            return when {
                demanded.any { values[it] == "⊥" } -> "⊥"
                demanded.any { values[it] == FAULTED } -> FAULTED
                claim && value.fields.values.any { binding ->
                    binding.isRequired && !binding.value.answers ||
                        binding.admission is Admission.Pending && !binding.isWrittenOnlyByMalformedEntries
                } -> FAULTED
                else -> null
            }
        }

        private fun number(number: NumberValue): String = if (number.isExact) canonicalText(number) else "float ${number.value}"
    }

    private companion object {
        val SEED = System.getProperty("treadle.meetLawSeed")?.toInt() ?: 1
        val CASES = System.getProperty("treadle.meetLawCases")?.toInt() ?: 1000
        const val SHRINK_STEPS = 500

        /** What the load faults without a ⊥ in it: an arm so faulted is left out, and `x` so faulted is ⊥. */
        const val FAULTED = "faulted"
        const val MAX_DEPTH = 8

        val PINNED = listOf(
            Pinned(
                "a disjunction across fragments meets every shape before it chooses",
                listOf("#A: { a?: #int }\n#B: { b?: #int }\nx: ({ a: 1 } | { k: 3 }) & #B", "x: #A"),
                listOf("#A: { a?: #int }\n#B: { b?: #int }\nx: ({ a: 1 } | { k: 3 }) & #B & #A"),
            ),
            Pinned(
                "an edit keeps the constraints a shape writes",
                listOf("#s: { n: 1..10 & 4 }\nx: #s", "x: { n = 11 }"),
                listOf("x: { n: 1..10 } & { n: 11 }"),
            ),
            Pinned("an edit through a name", listOf("e: { a = 2 }\nx: { a: 1 } & e"), listOf("x: { a: 1 } & { a: 2 }")),
            Pinned("an edit through a call", listOf("f(v): { a = v }\nx: { a: 1 } & f(2)"), listOf("x: { a: 1 } & { a: 2 }")),
            Pinned("an edit through an arm", listOf("x: { a: 1 } & ({ a = 2 } | { b: 1 })"), listOf("x: { a: 1, b: 1 }")),
            Pinned(
                "a shape after an edit meets what it replaced with",
                listOf("#mug: { colour: \"white\" }\nx: { colour = \"blue\" } & #mug"),
                listOf("x: { colour: \"blue\" } & { colour: \"white\" }"),
            ),
            Pinned(
                "an if entry's edit after a shape replaces its datum",
                listOf("#mug: { colour: \"white\" }\nx: #mug & { if true { colour = \"blue\" } }"),
                listOf("#mug: { colour: \"white\" }\nx: #mug & { colour = \"blue\" }"),
            ),
            Pinned(
                "an if entry's edit after a shape replaces its datum across fragments",
                listOf("#mug: { colour: \"white\" }\nx: #mug", "x: { if true { colour = \"blue\" } }"),
                listOf("#mug: { colour: \"white\" }\nx: #mug", "x: { colour = \"blue\" }"),
            ),
            Pinned(
                "two fields that meet one value each say the fault their own meet makes",
                listOf("$OPTIONAL_M\neb: { m = \"y\" }\nx: #o & ({ g: true } & eb)\ny: #o & eb & { g: true }"),
                listOf("$OPTIONAL_M\neb: { m = \"y\" }\nfb: { m = \"y\" }\nx: #o & ({ g: true } & eb)\ny: #o & fb & { g: true }"),
                Agreement.VALUE_AND_CODES,
            ),
            Pinned(
                "a shape's default arm is read again in each claim it meets",
                listOf("#a: *{ n?: #int, d: n * 2 } | { z: 1 }\nx: #a & { n: c.d }\nc: #a & { n: 3 }"),
                listOf("#a: *{ n?: #int, d: n * 2 } | { z: 1 }\nx: #a & { n: 6 }"),
            ),
            Pinned(
                "an arm that holds itself deeper than its field is a cycle, as one at its field is",
                listOf("x: { v: 1, gift: { inner: x & { q: v } } } | { w: 1 }"),
                listOf("x: { v: 1, gift: x & { q: v } } | { w: 1 }"),
            ),
        )

        /** A shape whose requirement gives `m` where `g` is answered. */
        const val OPTIONAL_M = "#o: { g?: #bool, m?: #string, ?g: { m: \"x\" } }"

        /** How deep [nestedPieceSteps] nests its shallower piece. */
        const val NESTED_PIECES = 32

        /** The laws and pinned documents treadle-jvm breaks: each comes off this list when the evaluator keeps it. */
        val KNOWN_TO_BREAK = emptySet<String>()
    }
}
