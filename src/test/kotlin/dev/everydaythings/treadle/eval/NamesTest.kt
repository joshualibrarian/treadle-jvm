package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.value.PrimitiveType
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Names and references (SPEC §2.3, §3.5): what is predeclared, what the standard library brings, and what a read finds. */
class NamesTest {
    @ParameterizedTest
    @EnumSource(PrimitiveType::class)
    fun `a primitive type resolves with nothing declared`(type: PrimitiveType) {
        loadOne("x: #${type.label}").assertClean()
    }

    @ParameterizedTest
    @ValueSource(strings = ["#bool", "#number", "#text", "math", "math.abs(1)"])
    fun `without the standard library, its types and functions are not there`(name: String) {
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), loadOne("x: $name").codes())
    }

    @Test
    fun `the standard library's types are content, so a document may declare them itself`() {
        loadOne("#bool: true | false\n#number: #int | #float\nx: 1 & #number").assertClean()
    }

    @Test
    fun `an arm is a container of its own, which holds no name another arm writes`() {
        assertEquals(mapOf("b" to 2L, "x" to mapOf("e" to 2L)), loadOne("b: 2\nx: *{ e: b } | { b: 1 }").assertClean().toHost())
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME), loadOne("x: *{ e: b } | { b: 1 }").codes())
        assertEquals(listOf(ErrorCode.REFERENCE_CYCLE), loadOne("a: { e: a } | { a: \"s\" }").codes())
    }

    @Test
    fun `a read the nearest declaration of its name finds, which nothing fills, says which declaration it found`() {
        val recipes = loadOne(
            "serves: 4\n#recipe: { name: #string, serves?: #int, flour?: #int }\n" +
                "pancakes: #recipe & { name: \"Pancakes\", flour: serves * 100 }\n" +
                "#batch: #recipe & { flour: serves * 50 }\ncrepes: #batch & { name: \"Crêpes\" }",
        )
        val errors = recipes.verify()
        assertEquals(
            listOf(ErrorCode.MISSING_REQUIRED to "crepes.flour", ErrorCode.TYPE_MISMATCH to "pancakes.flour"),
            errors.map {
                it.code to
                    it.path
            }.sortedBy { it.second },
        )
        for (error in errors) {
            assertTrue("`serves` here is `#recipe`'s `serves`, which nothing fills" in error.message, error.message)
            val declaration = error.related.single { it.message == "the declaration it finds" }.span
            assertEquals("serves?: #int", checkNotNull(declaration.fragment).source.substring(declaration.start, declaration.end))
        }
    }
}
