package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.itemPath
import dev.everydaythings.treadle.lattice.ANOTHER_CONTRIBUTIONS
import dev.everydaythings.treadle.pathJoin
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.Invalid
import dev.everydaythings.treadle.syntax.containerEntries
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.knownOf
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.pendingOf
import dev.everydaythings.treadle.value.settlingOf

/** Where a field's or item's container is in the bundle, read with every fragment, shape and edit (SPEC §3.5). */
internal fun interface Place {
    /** Null while the value is still being built ([Thunk.provisional]). */
    fun value(): Value?

    /** Where it is in the bundle, as a message names it, `pancakes.serves`; null at the root and where it is not known. */
    val path: String? get() = null

    /** What every fragment writes in the container here, as the source has it. */
    val written: WrittenContainer? get() = null

    /** Where a definition wrote the container a claim reads here, which decides its fields (SPEC §7.3). */
    val origin: Place? get() = null

    /** The operands of the field here: what every fragment, shape, arm and key rule gives the container (SPEC §3.3). */
    fun operands(): List<Thunk> = emptyList()

    /** The container's fields; none where it settled ⊥ by its order, and what is written in it reads its own (SPEC §12.2). */
    fun fields(): Map<String, Binding>? = (value() as? KeyedValue)?.fields?.takeUnless { settlingOf(it)?.refusal != null }

    fun definitions(): Map<String, Definition>? = when (val value = value()) {
        is StructValue -> value.definitions
        // An undecided disjunction gives no one definition: one its arms give is ⊥ here, said nowhere (SPEC §3.4, §3.5).
        is DisjunctionValue -> value.arms.flatMap(::definedIn).associateWith { name ->
            Definition(name, definitionPath(path.orEmpty(), name), UNDECIDED)
        }
        else -> null
    }

    /** The value once nothing can change it, the container holding it built and decided; null while something may. */
    fun fixed(): Value? = null

    /** Whether the container here, or one around it, is still being built: what reads it now is provisional ([Thunk.provisional]). */
    fun isBuilding(): Boolean = value() == null

    /** The place of the field [name] here, at [path] in the bundle. */
    fun child(name: String, path: String = pathJoin(this.path.orEmpty(), name)): Place = object : InContainer(this) {
        override fun thunkIn(container: Value?): Thunk? = (container as? KeyedValue)?.fields?.get(name)?.thunk
        override val path: String = path
        override val written: WrittenContainer? = this@Place.written?.field(name)
        override val origin: Place? = this@Place.origin?.child(name)

        override fun operands(): List<Thunk> {
            val holders = fieldsOf(this@Place.value()).ifEmpty { this@Place.operands().flatMap { fieldsOf(readable(it)) } }
            return holders.flatMap { fields -> fields[name]?.operands.orEmpty().map { it.thunk } }
        }
    }

    /** This place, read from [fallback] while it holds nothing. */
    fun orElse(fallback: () -> Value?): Place = object : Place {
        override fun value(): Value? = this@Place.value() ?: fallback()
        override fun fixed(): Value? = this@Place.fixed()
        override val path: String? = this@Place.path
        override val written: WrittenContainer? = this@Place.written
        override val origin: Place? = this@Place.origin
        override fun operands(): List<Thunk> = this@Place.operands()
        override fun isBuilding(): Boolean = this@Place.isBuilding()
    }

    /** The definition [name] declared in the container here, as everything that writes the container has it (SPEC §3.5, §9). */
    fun definition(name: String): Place = object : Place {
        override fun value(): Value? = Place.valueUnlessBuilding(this@Place.definitions()?.get(name)?.thunk)
        override val path: String = definitionPath(this@Place.path.orEmpty(), name)
    }

    fun item(index: Int): Place = object : InContainer(this) {
        override fun thunkIn(container: Value?): Thunk? = (container as? ListValue)?.itemThunks?.getOrNull(index)
        override val path: String? = this@Place.path?.let { itemPath(it, index) }
    }

    companion object {
        /** The place [value] reads in a claim's container, where [origin] is the place a definition wrote it (SPEC §7.3). */
        fun movedFrom(origin: Place?, value: () -> Value?): Place = object : Place {
            override fun value(): Value? = value()
            override val origin: Place? = origin
        }

        /** What [thunk] holds where nothing can change it: forced, and no disjunction a sweep may yet decide (SPEC §3.4). */
        fun fixedIn(thunk: Thunk?): Value? = thunk?.takeIf { it.isForced }?.force()?.takeIf { it !is DisjunctionValue }

        /** What [thunk] holds, or provisionally nothing while it is being built. */
        fun valueUnlessBuilding(thunk: Thunk?): Value? {
            if (thunk == null) return null
            if (thunk.isForcing) {
                Thunk.provisional(thunk)
                return null
            }
            return thunk.force()
        }
    }
}

/** A place in [container]'s value, found there once for good where that is [Place.fixed]: a read costs the same at any depth. */
private abstract class InContainer(private val container: Place) : Place {
    private var found: Thunk? = null

    abstract fun thunkIn(container: Value?): Thunk?

    private fun thunk(): Thunk? =
        found ?: container.fixed()?.let { thunkIn(it).also { thunk -> found = thunk } } ?: thunkIn(container.value())

    override fun value(): Value? = Place.valueUnlessBuilding(thunk())

    override fun fixed(): Value? = Place.fixedIn(found)

    override fun isBuilding(): Boolean = thunk()?.let { Place.valueUnlessBuilding(it) == null } ?: container.isBuilding()
}

/** What every fragment writes in one container, as the source has it: a malformed entry's name outlives its ⊥ (SPEC §12.2). */
internal class WrittenContainer(entries: List<List<Entry>>) {
    /** Each literal's plain fields, a duplicate left out: it binds nothing, and nothing reads it (SPEC §2.2). */
    private val written: List<Pair<String, Field>> = entries.flatMap { literal ->
        val seen = hashMapOf<String, Boolean>()
        literal.filterIsInstance<Field>().mapNotNull { field -> field.plainName?.let { it to field } }.filter { (name, field) ->
            val repeat = seen.putOnce(name, field.isMalformed, seen[name], field.isMalformed)
            repeat != Repeat.DUPLICATE && repeat != Repeat.DROPPED
        }
    }
    private val entriesByField: Map<String, List<List<Entry>>> by lazy {
        val byField = hashMapOf<String, MutableList<List<Entry>>>()
        for ((name, field) in written) {
            // An edit replaces what was written before it, a malformed entry's names too (SPEC §9, §12.2).
            if (field.isEdit) byField.remove(name)
            val containers = containerEntries(field.value)
            if (containers.isNotEmpty()) byField.getOrPut(name) { arrayListOf() } += containers
        }
        byField
    }
    private val fieldContainers = hashMapOf<String, WrittenContainer>()

    /** What its malformed entries write: ⊥, said nowhere again. */
    val malformed: Map<String, Thunk> by lazy {
        written.filter { (_, field) -> field.isMalformed }
            .associate { (name, field) -> name to Thunk.of(Bottom((field.value as Invalid).error)) }
    }

    /** What every fragment writes in the container of its field [name], where any writes one. */
    fun field(name: String): WrittenContainer? =
        entriesByField[name]?.let { entries -> fieldContainers.getOrPut(name) { WrittenContainer(entries) } }
}

/** [scope], and around it what malformed entries write at [place]: a name they write is found if nothing nearer answers it (SPEC §12.2). */
internal fun besideMalformed(scope: Scope, place: Place?): Scope =
    place?.written?.malformed?.takeIf { it.isNotEmpty() }?.let(scope::child) ?: scope

/** [scope], and around it every name an operand at [place] writes: where the container there has no fields, it is ⊥ (SPEC §3.5, §12.2). */
internal fun besideWritten(scope: Scope, place: Place?): Scope =
    if (place == null) scope else besideMalformed(scope.child(WrittenByOperands(place)), place)

/** What a name an operand at [place] writes is, while the container there has no fields: ⊥, said nowhere; each arm of a disjunction there
 * is a container of its own, which the others write nothing in (SPEC §3.5, §12.2). */
private class WrittenByOperands(private val place: Place) : AbstractMap<String, Thunk>() {
    override val entries: Set<Map.Entry<String, Thunk>> get() = emptySet()

    override fun get(key: String): Thunk? = ANOTHER_CONTRIBUTIONS.takeIf {
        place.fields() == null && place.value() !is DisjunctionValue && place.operands().any { writes(readable(it), key) }
    }

    override fun containsKey(key: String): Boolean = get(key) != null
}

/** Whether [value] writes [name]: a container's field or what its generators may give, or an arm's where none holds a fault (SPEC §3.3, §12.2). */
private fun writes(value: Value?, name: String): Boolean = when (value) {
    is KeyedValue -> name in knownOf(value.fields) || pendingOf(value.fields).any { it.generator.mayGive(name) }
    is DisjunctionValue -> value.heldFault == null && value.arms.any { writes(it.thunk.force(), name) }
    else -> false
}

/** The fields of [value], or of each of its arms. */
private fun fieldsOf(value: Value?): List<Map<String, Binding>> = when (value) {
    is KeyedValue -> listOf(knownOf(value.fields))
    is DisjunctionValue -> value.arms.flatMap { fieldsOf(it.thunk.force()) }
    else -> emptyList()
}

/** What [operand] holds, unless it is being built. */
private fun readable(operand: Thunk): Value? = operand.takeUnless { it.isForcing }?.force()

/** The definitions [arm] gives, where it is built. */
private fun definedIn(arm: DisjunctionValue.Arm): Set<String> =
    (arm.thunk.takeIf { it.isForced }?.force() as? StructValue)?.definitions?.keys.orEmpty()

/** What a definition read where a disjunction is undecided is: ⊥, said nowhere (SPEC §3.4). */
private val UNDECIDED: Thunk = Thunk.of(
    Bottom.unsaid(TreadleError(ErrorCode.UNKNOWN_NAME, "an undecided disjunction gives this definition", Span.SYNTHETIC)),
)

/** A literal's frame: the container at [place], or its [own] fields until there is one; read at every lookup; [inClaim], a claim's,
 * which takes what its shapes give as [take] does. */
internal fun mergedView(place: Place?, inClaim: Boolean, take: (Value) -> Value, own: () -> Map<String, Binding>): Map<String, Thunk> =
    if (place == null) liveView(inClaim, take = take, fields = own) else liveView(inClaim, take = take) { byName(place.fields() ?: own()) }

/** [fields] as a name read in their container finds them: while its entries decide, one written literally as written (SPEC §3.5). */
internal fun byName(fields: Map<String, Binding>): Map<String, Binding> {
    val settling = settlingOf(fields)?.takeIf { it.isBuilding } ?: return fields
    return object : AbstractMap<String, Binding>() {
        override val entries: Set<Map.Entry<String, Binding>> get() = fields.entries

        override fun get(key: String): Binding? = settling.plainly[key]?.takeIf { key in settling.written } ?: fields[key]

        override fun containsKey(key: String): Boolean = key in settling.written || fields.containsKey(key)
    }
}

/** [fields] but those [isGenerated], which only a generator gave: what decides a container's fields reads (SPEC §3.5). */
internal class LiterallyWritten(private val fields: Map<String, Binding>, private val isGenerated: (Binding) -> Boolean) :
    AbstractMap<String, Binding>() {
    private fun written(field: Binding?): Binding? = field?.takeUnless(isGenerated)

    override val entries: Set<Map.Entry<String, Binding>> get() = fields.filterValues { written(it) != null }.entries

    override fun get(key: String): Binding? = written(fields[key])

    override fun containsKey(key: String): Boolean = get(key) != null
}

/** The frame a generator's body reads: the [container] its literal lands in, while that settles only fields named literally (SPEC §3.5). */
internal fun generatingView(inClaim: Boolean, take: (Value) -> Value, container: () -> Map<String, Binding>): Map<String, Thunk> =
    liveView(inClaim, take = take) { container().let { fields -> settlingOf(fields)?.takeIf { it.isBuilding }?.written ?: fields } }

/** A literal's definitions: every fragment's and shape's in the container at [place], else [own] (SPEC §3.5). */
internal fun mergedDefinitions(place: Place?, own: Map<String, Definition>): Map<String, Definition> = if (place == null) {
    own
} else {
    object : AbstractMap<String, Definition>() {
        private fun whole(): Map<String, Definition> = place.definitions()?.takeIf { it.isNotEmpty() }?.let { own + it } ?: own
        override val entries: Set<Map.Entry<String, Definition>> get() = whole().entries
        override fun get(key: String): Definition? = place.definitions()?.get(key) ?: own[key]
        override fun containsKey(key: String): Boolean = get(key) != null
    }
}
