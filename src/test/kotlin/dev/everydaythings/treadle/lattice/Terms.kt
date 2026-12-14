package dev.everydaythings.treadle.lattice

import kotlin.random.Random

/** A value written as treadle source, which a failing case is shrunk through, one [smaller] term at a time. */
internal sealed interface Term {
    val source: String

    /** Terms like this one but smaller, the simplest first: `_` is the smallest, and every step is down. */
    fun smaller(): List<Term>
}

/** A scalar, a constraint or `_`, written as it is. */
internal data class Atom(override val source: String) : Term {
    override fun smaller(): List<Term> = when (source) {
        "_" -> emptyList()
        "1" -> listOf(TOP)
        else -> listOf(TOP, Atom("1"))
    }
}

private val TOP = Atom("_")

internal data class FieldTerm(val name: String, val value: Term, val optional: Boolean = false) {
    val source: String get() = "$name${if (optional) "?" else ""}: ${value.source}"
}

/** `{ p: 1 }`; in a shape, with optional fields and a key rule `_: T` (SPEC §4.2). */
internal data class StructTerm(val fields: List<FieldTerm>, val keyRule: Term? = null) : Term {
    override val source: String
        get() = (fields.map { it.source } + listOfNotNull(keyRule?.let { "_: ${it.source}" })).joinToString(", ", "{ ", " }")

    override fun smaller(): List<Term> = buildList {
        add(TOP)
        if (keyRule != null) add(copy(keyRule = null))
        fields.indices.forEach { index -> add(copy(fields = fields - fields[index])) }
        fields.forEachIndexed { index, field ->
            if (field.optional) add(copy(fields = fields.replaced(index, field.copy(optional = false))))
            field.value.smaller().forEach { add(copy(fields = fields.replaced(index, field.copy(value = it)))) }
        }
        keyRule?.smaller()?.forEach { add(copy(keyRule = it)) }
    }
}

/** `[p: 1, q: 2]`: keyed, its order data (SPEC §2.4). */
internal data class SequenceTerm(val entries: List<FieldTerm>) : Term {
    override val source: String get() = entries.joinToString(", ", "[", "]") { it.source }

    override fun smaller(): List<Term> = buildList {
        add(TOP)
        entries.indices.forEach { index -> add(SequenceTerm(entries - entries[index])) }
        entries.forEachIndexed { index, entry ->
            if (entry.optional) add(SequenceTerm(entries.replaced(index, entry.copy(optional = false))))
            entry.value.smaller().forEach { add(SequenceTerm(entries.replaced(index, entry.copy(value = it)))) }
        }
    }
}

/** `[1, 2, ...#int]`. */
internal data class ListTerm(val items: List<Term>, val tail: Term? = null) : Term {
    override val source: String
        get() = (items.map { it.source } + listOfNotNull(tail?.let { "...${it.source}" })).joinToString(", ", "[", "]")

    override fun smaller(): List<Term> = buildList {
        add(TOP)
        if (tail != null) add(copy(tail = null))
        items.indices.forEach { index -> add(copy(items = items - items[index])) }
        items.forEachIndexed { index, item -> item.smaller().forEach { add(copy(items = items.replaced(index, it))) } }
        tail?.smaller()?.forEach { add(copy(tail = it)) }
    }
}

/** `*a | b`, the arm at [default] marked; a `*` on an arm that is a disjunction marks each arm it brings (SPEC §3.4). */
internal data class DisjunctionTerm(val arms: List<Term>, val default: Int? = null) : Term {
    override val source: String
        get() = arms.mapIndexed { index, arm -> (if (index == default) "*" else "") + arm.source }.joinToString(" | ", "(", ")")

    override fun smaller(): List<Term> = buildList {
        add(TOP)
        addAll(arms)
        if (default != null) add(copy(default = null))
        if (arms.size > 2) {
            arms.indices.forEach { index ->
                add(
                    DisjunctionTerm(
                        arms - arms[index],
                        default?.let {
                            when {
                                it == index -> null
                                it > index -> it - 1
                                else -> it
                            }
                        },
                    ),
                )
            }
        }
        arms.forEachIndexed { index, arm -> arm.smaller().forEach { add(DisjunctionTerm(arms.replaced(index, it), default)) } }
    }
}

/** `a & b`. */
internal data class MeetTerm(val parts: List<Term>) : Term {
    override val source: String get() = parts.joinToString(" & ", "(", ")") { it.source }

    override fun smaller(): List<Term> = buildList {
        add(TOP)
        addAll(parts)
        parts.forEachIndexed { index, part -> part.smaller().forEach { add(MeetTerm(parts.replaced(index, it))) } }
    }
}

/** This list with the item at [index] [replacedBy] another. */
internal fun <T> List<T>.replaced(index: Int, replacedBy: T): List<T> = toMutableList().also { it[index] = replacedBy }

/** Values of every kind, seeded: scalars, quantities, constraints, containers, disjunctions, and the shapes they meet (SPEC §3.3, §3.4). */
internal class TermGenerator(private val random: Random) {
    private val names = listOf("p", "q", "r")

    /** The definitions a case writes, `#D0` first; each reads only those before it. */
    fun definitions(): List<Term> = List(random.nextInt(4)) { index -> shape(depth = 2, definitionsBefore = index) }

    /** A value a claim may write: no optional field and no key rule. */
    fun claim(definitions: Int, depth: Int = 2): Term = value(depth, definitions, inShape = false)

    private fun shape(depth: Int, definitionsBefore: Int): Term = when (random.nextInt(8)) {
        0 -> sequence(depth, definitionsBefore, inShape = true)
        // Disjunctions of shapes, whose arms name each other's fields often, as three names are all they have (SPEC §3.4).
        1, 7 -> marked(List(2 + random.nextInt(2)) { struct(depth, definitionsBefore, inShape = true) })
        2 -> MeetTerm(listOf(atomOf(TYPES), atomOf(RANGES)))
        // A shape that holds itself, where a field may be left out, so a claim of it is finite (SPEC §3.2).
        3 -> StructTerm(fields(depth, definitionsBefore, inShape = true) + FieldTerm("next", Atom("#D$definitionsBefore"), optional = true))
        else -> struct(depth, definitionsBefore, inShape = true)
    }

    private fun value(depth: Int, definitions: Int, inShape: Boolean): Term {
        if (depth <= 0) return atom()
        return when (random.nextInt(15)) {
            in 0..4 -> atom()
            5, 6 -> struct(depth, definitions, inShape)
            7 -> sequence(depth, definitions, inShape)
            8 -> list(depth, definitions, inShape)
            9, 10 -> disjunction(depth, definitions, inShape)
            11 -> MeetTerm(List(2) { value(depth - 1, definitions, inShape) })
            12 -> if (definitions == 0) atom() else shapes(definitions)
            else -> if (definitions == 0) atom() else reference(definitions, depth, inShape)
        }
    }

    /** A disjunction of shapes a claim may write: definitions, and types, which are vocabulary too (SPEC §3.2). */
    private fun shapes(definitions: Int): Term =
        marked(List(2 + random.nextInt(2)) { if (random.nextInt(4) == 0) atomOf(TYPES) else Atom("#D${random.nextInt(definitions)}") })

    private fun reference(definitions: Int, depth: Int, inShape: Boolean): Term {
        val definition = Atom("#D${random.nextInt(definitions)}")
        return if (random.nextBoolean()) definition else MeetTerm(listOf(definition, struct(depth - 1, definitions, inShape)))
    }

    private fun fields(depth: Int, definitions: Int, inShape: Boolean): List<FieldTerm> =
        names.shuffled(random).take(random.nextInt(names.size + 1)).map { name ->
            FieldTerm(name, value(depth - 1, definitions, inShape), optional = inShape && random.nextInt(3) == 0)
        }

    private fun struct(depth: Int, definitions: Int, inShape: Boolean): Term =
        StructTerm(fields(depth, definitions, inShape), keyRule = if (inShape && random.nextInt(4) == 0) atom() else null)

    private fun sequence(depth: Int, definitions: Int, inShape: Boolean): Term = SequenceTerm(fields(depth, definitions, inShape))

    private fun list(depth: Int, definitions: Int, inShape: Boolean): Term =
        ListTerm(List(random.nextInt(3)) { value(depth - 1, definitions, inShape) }, tail = if (random.nextInt(3) == 0) atom() else null)

    private fun disjunction(depth: Int, definitions: Int, inShape: Boolean): Term =
        marked(List(2 + random.nextInt(2)) { value(depth - 1, definitions, inShape) })

    /** [arms] as a disjunction, one of them marked half the time. */
    private fun marked(arms: List<Term>): Term =
        DisjunctionTerm(arms, default = if (random.nextBoolean()) random.nextInt(arms.size) else null)

    private fun atom(): Term = when (random.nextInt(10)) {
        in 0..3 -> atomOf(SCALARS)
        4, 5 -> atomOf(QUANTITIES)
        6, 7 -> atomOf(TYPES)
        8 -> atomOf(RANGES)
        else -> atomOf(OTHER_CONSTRAINTS)
    }

    private fun atomOf(pool: List<String>): Term = Atom(pool[random.nextInt(pool.size)])

    private companion object {
        val SCALARS =
            listOf("0", "1", "2", "-1", "1/2", "0.5", "1.0", "\"a\"", "\"b\"", "true", "false", "null", "instant`2026-01-01T00:00:00Z`")

        /** Linear units of two dimensions, a point on an offset scale, a level on a logarithmic one, and a huge unit. */
        val QUANTITIES = listOf(
            "1s", "1000ms", "90s", "1.5min", "1min", "60s", "1km", "1000m", "20°C", "68°F", "30dBm", "1W", "1000mW", "1wk", "604800s",
        )
        val TYPES = listOf("#int", "#float", "#rational", "#number", "#string", "#bool", "#instant", "_")
        val RANGES = listOf("0..2", "1..5", "-1..1", "0.5..1.5", "0s..60s", "1km..2km")
        val OTHER_CONSTRAINTS = listOf("pattern`[a-z]+`", "pattern`a.*`", "~duration", "~length", "~temperature")
    }
}
