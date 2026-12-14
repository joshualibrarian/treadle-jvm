package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.schema.SchemaVersion
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.resolveDefault
import dev.everydaythings.treadle.value.valueText
import java.math.BigInteger

/** The schema check (SPEC §12.4): the first way [value]'s `@schema` annotation differs from [expected], or nothing. */
internal fun schemaMismatches(value: Value, expected: SchemaVersion): List<TreadleError> {
    fun mismatch(message: String, span: Span) = listOf(TreadleError(ErrorCode.SCHEMA_MISMATCH, message, span))
    val annotation = quoted("@schema: { id: ${stringText(expected.id)}, version: ${expected.version} }")
    val id = stringText(expected.id)
    // A load a budget stopped has no value to read a `@schema` from, which is no pass (SPEC §11, §12.4).
    if (value is Bottom) return mismatch("this bundle's `@schema` was not read — its load stopped", Span.SYNTHETIC)
    val keyed = value as? KeyedValue
    val written = keyed?.annotations?.get("schema")
    if (written == null) {
        // The near miss: the marker written as a field.
        val asField = keyed?.fields?.get("schema") ?: return mismatch("this bundle has no `@schema` — add $annotation", Span.SYNTHETIC)
        val at = asField.thunk.force().span.takeIf { it.isWritten } ?: asField.span
        return mismatch("`schema` is a field here, and the schema is an annotation — write $annotation", at)
    }
    // Read as export reads it, its default taken (SPEC §3.4, §12.4).
    val held = resolveDefault(written.thunk.force())
    // Said at the annotation, the first fragment's where several write it.
    val at = held.span.takeIf { it.isWritten && held !is Bottom } ?: written.span
    if (held is Bottom) {
        return mismatch("this bundle's `@schema` is in error, and this host reads version ${expected.version} of $id", at)
    }
    fun part(name: String): Value? = (held as? StructValue)?.fields?.get(name)?.thunk?.force()?.let(::resolveDefault)
    val writtenId = part("id")
    val version = part("version")
    if (writtenId == null || version == null) {
        return mismatch("@schema: ${valueText(held, byKeys = true)} is not { id, version } — write $annotation", at)
    }
    if (writtenId is Bottom) return mismatch("this bundle's schema id is in error, and this host reads $id", at)
    if (writtenId !is StringValue || writtenId.value != expected.id) {
        return mismatch("this bundle is for the schema ${valueText(writtenId)}, and this host reads $id", at)
    }
    if (version is Bottom) return mismatch("this bundle's version of $id is in error, and this host reads version ${expected.version}", at)
    // Compared exact: `1.0` is a float, and 2^64 + 1 is not version 1.
    if ((version as? NumberValue)?.takeIf { it.isInteger }?.exact?.numerator != BigInteger.valueOf(expected.version)) {
        return mismatch("this bundle is version ${valueText(version)} of $id, and this host reads version ${expected.version}", at)
    }
    return emptyList()
}
