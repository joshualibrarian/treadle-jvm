package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Span

/** A `#name` declaration (SPEC §4.1): its shape, read on first use, where it is written, and its own annotations (SPEC §4.4). */
public class Definition internal constructor(
    /** Its name, without the `#`. */
    public val name: String,
    /** Where it is written, as an error names it (SPEC §12.2): `#recipe`, `menu.#course`. */
    public val path: String,
    internal val thunk: Thunk,
    internal val ownAnnotations: Thunk? = null,
    /** Where it is written, `#name: value` whole. */
    public val span: Span = Span.SYNTHETIC,
    internal val valueSpan: Span = span,
    /** Its `///` comments, the first declaration's that has any. */
    internal val docs: List<String> = emptyList(),
    /** Each fragment's declaration it is composed of, where several declare it (SPEC §2.7). */
    internal val declarations: List<Thunk> = emptyList(),
    /** The definitions its text is written against, `#len` of `#len2: #len` (SPEC §4.4). */
    internal val writtenAgainst: () -> List<Definition> = { emptyList() },
) {
    /** Its shape, read on first use. */
    public val value: Value get() = forced(thunk)

    private var referenced: Value? = null

    /** What `#name` brings, alike at every reference: the shape, its name and what it declares, no annotations (SPEC §4.4, §4.5). */
    internal fun referenced(): Value = when (val value = thunk.force()) {
        is StructValue -> stamped { value.copy(provenance = listOf(this), annotations = emptyMap()) }
        is SequenceValue -> if (value.annotations.isEmpty()) value else stamped { value.copy(annotations = emptyMap()) }
        is ListValue -> stamped { value.copy(definition = name) }
        // A definition of `_` brings only its name, for provenance to record where it is worn, and what it keeps (SPEC §3.5).
        is Awaiting -> stamped {
            value.constraint?.let { value.copy(annotations = emptyMap(), provenance = listOf(this)) }
                ?: Top(provenance = listOf(this), span = value.span, role = value.role, declares = value.declares)
        }
        is Top -> stamped { Top(provenance = listOf(this), span = value.span, role = value.role, declares = value.declares) }
        // Its reading is a value of its own, so an alias's reading is not its target's (SPEC §12.3).
        is DisjunctionValue -> stamped { value.copy() }
        else -> stamped { value.copiedAt(value.span) }
    }

    /** Whether its own shape is a value it would give, rather than a description that waits for data (SPEC §12.1). */
    internal val givesOnItsOwn: Boolean by lazy { value.given }

    private inline fun stamped(stamp: () -> Value): Value = referenced ?: stamp().also { referenced = it }

    /** What it declares of the annotations of a value written against it: its shape's, or its braces' where its shape holds none, and
     * those of the definitions it is written against, each read once, however long the chain (SPEC §4.4). */
    internal val declares: Map<String, Binding>
        get() {
            val read = hashSetOf<Definition>()
            val pending = ArrayDeque(listOf(this))
            var declared = emptyMap<String, Binding>()
            while (pending.isNotEmpty()) {
                val definition = pending.removeFirst()
                if (!read.add(definition)) continue
                declared = (definition.annotationsApart() ?: definition.thunk.force()).declares + declared
                pending.addAll(definition.writtenAgainst())
            }
            return declared
        }

    /** What braces of only annotations say of it where its shape holds no annotations, as `("red" | "blue") & { @name: … }` (SPEC §4.4). */
    internal fun annotationsApart(): Value? = when (thunk.force()) {
        is KeyedValue, is Top, is Awaiting -> null
        else -> ownAnnotations?.force()
    }

    override fun toString(): String = "#$name"
}
