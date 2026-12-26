package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.syntax.PREDECLARED_CONSTANTS

/** Names a scope's reader may not read, and every oracle where [oracles], [why] said after "is not in scope"; a read notes [readBy], its
 * contract (SPEC §6.2, §10.3). */
internal class Unreadable(
    val names: Set<String>,
    val why: String,
    val readBy: Span? = null,
    val oracles: Boolean = false,
    val contract: Boolean = false,
)

/** A lexical scope, values and `#` definitions in separate namespaces so a field can sit beside its shape. */
internal class Scope(
    private val parent: Scope?,
    private val values: Map<String, Thunk>,
    private val definitions: Map<String, Definition> = emptyMap(),
    /** Where it was written, where it reads another container, as a definition's field does in a claim's. */
    private val writtenAt: Scope? = null,
    /** Whether a generated entry of the container gives a name, which what decides its fields cannot read (SPEC §3.5). */
    private val generated: (String) -> Boolean = { false },
    /** The axes' or the contracts' scope: names the bundle binds, which what it reads may not (SPEC §6.2, §10.3); null elsewhere. */
    private val unreadable: Unreadable? = null,
) {
    /** A name's binding, innermost first; `true`, `false`, `null` and `_` are no field's name (SPEC §2.3). */
    fun value(name: String): Thunk? = PREDECLARED[name] ?: find(name)

    private fun find(name: String): Thunk? = values[name] ?: parent?.find(name)

    /** Whether this scope or one around it binds [name]. */
    fun binds(name: String): Boolean = name in values || parent?.binds(name) == true

    /** The claim's field a read of [name] here finds, where a claim's container holds it. */
    fun claimField(name: String): Binding? = claimFields(name)?.claimField(name)

    /** The claim's container whose field a read of [name] here finds, where one holds it. */
    fun claimFields(name: String): ClaimFields? {
        if (name in PREDECLARED) return null
        var scope: Scope? = this
        while (scope != null) {
            if (name in scope.values) return scope.values as? ClaimFields
            scope = scope.parent
        }
        return null
    }

    fun definition(name: String): Definition? = definitions[name] ?: parent?.definition(name)

    /** A scope inside this one: [writtenAt] where it reads another container, and [generated], names it cannot read (SPEC §3.5). */
    fun child(
        bindings: Map<String, Thunk>,
        writtenAt: Scope? = null,
        generated: (String) -> Boolean = { false },
        definitions: Map<String, Definition> = emptyMap(),
    ): Scope = Scope(this, bindings, definitions, writtenAt = writtenAt, generated = generated)

    /** Whether this scope binds what [other] binds, from the same containers: a declaration closing over either is one function (SPEC §7.1). */
    fun bindsAsOne(other: Scope): Boolean {
        if (this === other) return true
        val alike = bindOneContainer(values, other.values) && definitions.entries.all { (name, it) -> other.definitions[name] === it } &&
            definitions.size == other.definitions.size && unreadable === other.unreadable
        if (!alike) return false
        val parent = parent ?: return other.parent == null
        return other.parent != null && parent.bindsAsOne(other.parent)
    }

    /** Whether [name], read here and bound nowhere, is one only a generated entry of a deciding container gives (SPEC §3.5). */
    fun onlyGenerated(name: String): Boolean = generated(name) || parent?.onlyGenerated(name) == true

    /** Why [name], read here and bound nowhere, is one the bundle binds that may not be read here; null where it is none. */
    fun unreadable(name: String): Unreadable? =
        if (unreadable != null) unreadable.takeIf { name in unreadable.names } else parent?.unreadable(name)

    /** Whether a contract reads here (SPEC §10.3). */
    fun readByContract(): Boolean = if (unreadable != null) unreadable.contract else parent?.readByContract() == true

    /** Why no oracle may be read here; null where one may. */
    fun oraclesUnreadable(): Unreadable? = if (unreadable != null) unreadable.takeIf { it.oracles } else parent?.oraclesUnreadable()

    /** This scope as it was written, where what decides a definition's fields reads, not in each claim it is met into (SPEC §7.3). */
    fun whereWritten(): Scope {
        writtenAt?.let { return it.whereWritten() }
        val written = parent?.whereWritten()
        return if (written === parent) this else Scope(written, values, definitions)
    }

    /** Drops this scope's own values, since what decides a container's fields looks outward past them (SPEC §3.5). */
    fun withoutValues(): Scope = Scope(parent, emptyMap(), definitions)

    companion object {
        /** A `#` primitive, asked before the document's names, as no document may shadow one (SPEC §2.3). */
        fun primitiveType(name: String): Thunk? = PRIMITIVE_TYPES[name]

        fun isPrimitiveType(name: String): Boolean = name in PRIMITIVE_TYPES

        fun isPredeclared(name: String): Boolean = name in PREDECLARED

        /** No names: the scope of a function the host answers, whose body reads none. */
        val EMPTY: Scope = Scope(null, emptyMap())

        /** Top and the three literal values; a type is reached only with `#`, so a bare `int` is free (SPEC §2.3). */
        fun predeclared(): Scope = Scope(null, PREDECLARED)

        /** The axes' scope: [definitions] alone, and the bundle's other [names] and its oracles, which a size may not read (SPEC §6.2). */
        fun ofSizes(definitions: Map<String, Definition>, names: Set<String>): Scope {
            val unreadable = Unreadable(names, "in a unit's size — a size reads units and definitions only", oracles = true)
            return Scope(predeclared(), emptyMap(), definitions, unreadable = unreadable)
        }

        /** The contracts' scope: [definitions], not the bundle's [claims], read for the contract at [readBy]. */
        fun ofContracts(definitions: Map<String, Definition>, claims: Set<String>, readBy: Span? = null): Scope {
            val unreadable = Unreadable(claims, "— a contract reads definitions, axes and oracles only", readBy, contract = true)
            return Scope(predeclared(), emptyMap(), definitions, unreadable = unreadable)
        }

        /** The primitive types (SPEC §2.3); `#bool` and `#number` are unions the standard library builds from them. */
        private val PRIMITIVE_TYPES: Map<String, Thunk> =
            PrimitiveType.entries.associate { it.label to Thunk.of(TypeValue(it)) }

        private val PREDECLARED: Map<String, Thunk> = buildMap {
            put("_", Thunk.of(Top(span = Span.SYNTHETIC)))
            for (name in PREDECLARED_CONSTANTS) {
                put(name, Thunk.of(if (name == "null") NullValue(Span.SYNTHETIC) else BooleanValue(name == "true")))
            }
        }
    }
}
