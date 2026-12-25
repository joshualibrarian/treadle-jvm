package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.TagParser
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.COLOR_TAG
import dev.everydaythings.treadle.syntax.foldName
import dev.everydaythings.treadle.syntax.isIdentifier
import dev.everydaythings.treadle.value.Scope

/** What a message says a host's tag's name must be. */
internal const val HOST_TAG_RULE: String = "a host's tag is a name a definition may have, in NFC, and no primitive type's"

/** Whether a host may give a tag of this name: one a definition may have, in NFC, and no primitive type's (SPEC §8.1). */
internal fun isHostTagName(name: String): Boolean = isIdentifier(name) && foldName(name) == name && !Scope.isPrimitiveType(name)

/** Refuses a host's [tags] where one has a name no host's tag may have (SPEC §8.1). */
internal fun requireHostTags(tags: Map<String, TagParser>) {
    for (name in tags.keys) require(isHostTagName(name)) { "${stringText(name, whole = true)} cannot be a host's tag — $HOST_TAG_RULE" }
}

/** The canonical text a payload of [tag] writes, the language's colour or a host's tag: null where it is no payload of the tag. */
internal fun canonicalText(tag: String, payload: String, tags: Map<String, TagParser>): String? =
    if (tag == COLOR_TAG) canonicalColor(payload) else tags.getValue(tag).parse(payload)
