package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.answers
import dev.everydaythings.treadle.value.given
import dev.everydaythings.treadle.value.givesItself
import dev.everydaythings.treadle.value.heldByClaim
import dev.everydaythings.treadle.value.holdsBottom
import dev.everydaythings.treadle.value.nests
import dev.everydaythings.treadle.value.notedAt
import java.util.IdentityHashMap

/** What claims take of what their shapes give, each value worked out once where nothing in it was left to a claim (SPEC §3.2, §3.4, §4.3). */
internal class Taking(private val meet: Meet) {
    /** What each value given came to, where nothing it holds was left to its claim or met again around it. */
    private val taken: MutableMap<Value, Value> = IdentityHashMap()

    /** Whether every value taken came to itself. */
    val tookNothing: Boolean get() = taken.all { (given, held) -> given === held }

    /** What a claim takes of [given]: each disjunction of shapes as its answering arm, else as written `{}` there, which [judged] decides. */
    fun of(given: Value, judged: (Value) -> Value = { it }): Value = when {
        given is DisjunctionValue && given.role != Role.VOCABULARY && given.isOfShapes -> taken.getOrPut(given) { defaulted(given) }
        given.role != Role.VOCABULARY || !given.nests -> given
        else -> taken[given] ?: Path(judged).of(given)
    }

    /** [disjunction], shapes a default decides among, without the arms that leave a demand unanswered which another does not; where
     *  every arm does, as it is (SPEC §3.4). */
    private fun defaulted(disjunction: DisjunctionValue): Value {
        if (disjunction.defaults.isEmpty() || holdsBottom(disjunction.arms)) return disjunction
        val beyond = lackingBeyondShared(disjunction.arms.map { lackingIn(it.thunk.force()) })
        return without(disjunction, disjunction.arms.filterIndexed { index, _ -> beyond[index] != null })
    }

    /** [disjunction] without the arms [lacking], a default deciding among those left; where none or every arm lacks, as it is (SPEC §3.4). */
    private fun without(disjunction: DisjunctionValue, lacking: List<DisjunctionValue.Arm>): Value {
        if (lacking.isEmpty() || lacking.size == disjunction.arms.size) return disjunction
        val kept = withDefaultsDecided(disjunction.arms.filter { arm -> lacking.none { it === arm } })
        return kept.singleOrNull()?.thunk?.force()
            ?: disjunction.copy(arms = kept, ambiguity = disjunction.ambiguity.takeIf { kept.count { it.isDefault } > 1 })
    }

    /** The fields [arm] requires that hold no value (SPEC §4.3). */
    private fun lackingIn(arm: Value): List<String> = (arm as? KeyedValue)?.fields.orEmpty().mapNotNull { (key, field) ->
        key.takeIf { field.isRequired && meet.readToCompare(field.thunk)?.answers == false }
    }

    /** Whether [data] are one datum, so nothing is left to choose (SPEC §3.4). */
    fun agree(data: List<Value>): Boolean =
        mergedArms(data.map { DisjunctionValue.Arm(Thunk.of(it), isDefault = false) }, meet.budget, meet.readToCompare).size == 1

    /** One taking, from a claim's field down. */
    private inner class Path(private val judged: (Value) -> Value) {
        /** The values being taken, by how many were under way around each. */
        private val onPath: MutableMap<Value, Int> = IdentityHashMap()

        /** Where each disjunction being taken is written, likewise: one read anew inside itself is met again. */
        private val writtenOnPath = hashMapOf<Span, Int>()

        /** The outermost value under way that taking met again inside itself. */
        private var outermost = Int.MAX_VALUE

        /** How many disjunctions were left to the claim to decide, each in its own field. */
        private var leftOpen = 0

        fun of(value: Value): Value {
            if (value.role != Role.VOCABULARY || value !is KeyedValue && value !is ListValue && value !is DisjunctionValue) return value
            taken[value]?.let { return it }
            val written = (value as? DisjunctionValue)?.notedAt
            (onPath[value] ?: written?.let(writtenOnPath::get))?.let { level ->
                outermost = minOf(outermost, level)
                return value
            }
            val level = onPath.size
            val outer = outermost
            val open = leftOpen
            outermost = Int.MAX_VALUE
            onPath[value] = level
            written?.let { writtenOnPath[it] = level }
            val held = meet.budget.nested({ value }) { if (value is DisjunctionValue) ofArms(value, level) else once(value) }
            onPath.remove(value)
            written?.let(writtenOnPath::remove)
            if (outermost >= level && leftOpen == open) taken[value] = held
            outermost = minOf(outer, if (outermost < level) outermost else Int.MAX_VALUE)
            return held
        }

        /** [value] with what it holds taken: each field a demand reads or a read has read, or every field of an arm. */
        private fun once(value: Value, isArm: Boolean = false): Value = when (value) {
            is KeyedValue -> {
                var fields: MutableMap<String, Binding>? = null
                for ((key, field) in value.fields) {
                    if (!isArm && !field.isRequired && !field.thunk.isForced) continue
                    val held = field.thunk.force()
                    val took = of(held)
                    if (took === held) continue
                    val holding = fields ?: LinkedHashMap(value.fields).also { fields = it }
                    holding[key] = field.copy(thunk = Thunk.of(took), readInContainer = null)
                }
                fields?.let(value::withFields) ?: value
            }
            is ListValue -> {
                var items: MutableList<Thunk>? = null
                value.itemThunks.forEachIndexed { index, item ->
                    val held = item.force()
                    val took = of(held)
                    if (took !== held) (items ?: value.itemThunks.toMutableList().also { items = it })[index] = Thunk.of(took)
                }
                items?.let { value.copy(itemThunks = it) } ?: value
            }
            else -> value
        }

        /** [disjunction]'s answering arm, those agreeing on data as the first, judged before a default decides; one back at its own definition
         * is unread (SPEC §3.2, §3.4). */
        private fun ofArms(disjunction: DisjunctionValue, level: Int): Value {
            if (holdsBottom(disjunction.arms)) return disjunction
            val own = arrayListOf<DisjunctionValue.Arm>()
            val judged = arrayListOf<Value>()
            val judgedArms = arrayListOf<DisjunctionValue.Arm>()
            var givesData = false
            var lacksNothing = false
            for (arm in disjunction.arms) {
                val value = arm.thunk.force()
                if (value !is KeyedValue && value !is ListValue) {
                    lacksNothing = true
                    continue
                }
                val outer = outermost
                outermost = Int.MAX_VALUE
                val held = taken[value] ?: meet.budget.nested({ value }) { once(value, isArm = true) }
                val comesBack = outermost <= level
                outermost = minOf(outer, outermost)
                if (comesBack) continue
                own += arm
                if (!givesItself(held)) {
                    judged += held
                    judgedArms += arm
                }
                givesData = givesData || (held.heldByClaim() as? KeyedValue)?.fields?.isNotEmpty() == true
            }
            // An arm that leaves only what every arm leaves unanswered takes as one that answers does; one that gives no container
            // leaves nothing (SPEC §3.4).
            val lacks = judged.map { if (it.given) emptyList() else lackingIn(it) }
            val beyond = lackingBeyondShared(if (lacksNothing) lacks + listOf(emptyList()) else lacks)
            if (disjunction.defaults.isNotEmpty()) {
                return without(
                    disjunction,
                    judgedArms.filterIndexed { index, _ ->
                        beyond[index] != null
                    },
                )
            }
            val answering = judged.filterIndexed { index, held -> held.given || lacks[index].isNotEmpty() && beyond[index] == null }
            if (answering.isNotEmpty() && agree(answering.map { it.heldByClaim() })) return answering[0]
            if (answering.isEmpty() && !givesData) return disjunction
            leftOpen++
            return judged(meet.meet(disjunction.copy(arms = own), StructValue(emptyMap(), role = Role.CLAIM)))
        }
    }
}

/** For each arm, the first demand it leaves unanswered that another arm does not: a demand every arm leaves unanswered chooses none
 *  of them (SPEC §3.4). */
internal fun lackingBeyondShared(unanswered: List<List<String>>): List<String?> {
    val shared = unanswered.firstOrNull().orEmpty().filter { at -> unanswered.all { at in it } }
    return unanswered.map { lacks -> lacks.firstOrNull { it !in shared } }
}

/** [this] with [fields] in place of its own. */
internal fun KeyedValue.withFields(fields: Map<String, Binding>): KeyedValue = when (this) {
    is StructValue -> copy(fields = fields)
    is SequenceValue -> copy(fields = fields)
}
