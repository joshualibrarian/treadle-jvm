package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.checkSchema
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.schema.SchemaVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The schema check as a host calls it (SPEC §12.4): a bundle's `@schema` against the one a host reads. */
class SchemaCheckTest {
    private val expected = SchemaVersion("example.recipe", 1)

    private fun checked(source: String): List<ErrorCode> = checkSchema(loadOne(source, standardLibrary = true), expected).map { it.code }

    @Test
    fun `the schema check finds one mismatch, whatever else the bundle says`() {
        assertEquals(listOf(ErrorCode.SCHEMA_MISMATCH), checked("@schema: { id: \"example.menu\", version: 1 }"))
        assertEquals(listOf(ErrorCode.SCHEMA_MISMATCH), checked("x: 1 & 2"))
    }

    @Test
    fun `the schema check of a load a budget stopped is one mismatch with no place, never a pass`() {
        val stopped = loadOne("@schema: { id: \"example.recipe\", version: 1 }\na: { for i in 0..10000000 { } }")
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), stopped.verify().map { it.code })
        val mismatches = checkSchema(stopped, expected)
        assertEquals(listOf(ErrorCode.SCHEMA_MISMATCH), mismatches.map { it.code })
        assertFalse(mismatches.single().span.isWritten)
    }
}
