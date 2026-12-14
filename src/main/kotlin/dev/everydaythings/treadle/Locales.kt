package dev.everydaythings.treadle

import dev.everydaythings.treadle.pattern.Pattern
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Value
import java.util.Locale

/** A localized value as a reader of one locale reads it, by RFC 4647 §3.4 lookup (SPEC §6.4). */
internal object Locales {
    /** The tags a lookup tries for [tag], most specific first; a singleton left last goes with the subtag before it. */
    private fun lookupChain(tag: String): List<String> {
        val chain = arrayListOf<String>()
        val subtags = tag.split('-').filterTo(arrayListOf()) { it.isNotEmpty() }
        while (subtags.isNotEmpty()) {
            chain.add(subtags.joinToString("-"))
            subtags.removeAt(subtags.lastIndex)
            if (subtags.lastOrNull()?.length == 1) subtags.removeAt(subtags.lastIndex)
        }
        return chain
    }

    /** [value] for a reader of [tag], then of [lastResort], where it is localized; any other value as it is; null where no key fits. */
    fun resolveLocalized(value: Value, tag: String, lastResort: String? = null): Value? {
        val localized = localized(value) ?: return value
        return lookUp(localized, tag, lastResort) { true }
    }

    /** The text [value] holds for a reader of [tag], then of [lastResort]; a string holds for every reader; null for what is no text. */
    fun resolveText(value: Value, tag: String, lastResort: String? = null): String? {
        if (value is StringValue) return value.value
        val localized = localized(value) ?: return null
        return (lookUp(localized, tag, lastResort) { it is StringValue } as? StringValue)?.value
    }

    /** The locales [value] is written in, where it is localized; none for any other value. */
    fun localeTags(value: Value): List<String> = localized(value)?.fields?.keys?.toList().orEmpty()

    /** [value] where `~locale` stamped it, or where it is `#text` by hand, a string for each `#localeTag` (SPEC §6.3, §6.4); else null. */
    private fun localized(value: Value): StructValue? = (value as? StructValue)?.takeIf { struct ->
        struct.stamps.any { it.facet == "locale" } ||
            struct.fields.all { (key, field) -> LOCALE_TAG.matches(key) == true && field.value is StringValue }
    }

    /** What [localized] holds under the first key of [tag]'s lookup, then of [lastResort]'s, that [accepts] takes, case aside. */
    private fun lookUp(localized: StructValue, tag: String, lastResort: String?, accepts: (Value) -> Boolean): Value? {
        val byLowerCaseTag = hashMapOf<String, Binding>()
        for ((locale, binding) in localized.fields) byLowerCaseTag.putIfAbsent(locale.lowercase(Locale.ROOT), binding)
        for (candidate in lookupChain(tag) + lastResort?.let(::lookupChain).orEmpty()) {
            val held = byLowerCaseTag[candidate.lowercase(Locale.ROOT)]?.value ?: continue
            if (accepts(held)) return held
        }
        return null
    }

    /** `#localeTag`, as the standard library writes it (`core/types.treadle`). */
    val LOCALE_TAG: Pattern =
        Pattern.compile("[a-z]{2,3}(-[A-Z][a-z]{3})?(-([A-Z]{2}|[0-9]{3}))?(-([a-z0-9]{5,8}|[0-9][a-z0-9]{3}))*")
}
