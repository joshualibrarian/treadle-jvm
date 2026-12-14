package dev.everydaythings.treadle.value

import dev.everydaythings.treadle.ErrorCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Deferred values (SPEC §3.5, §11): computed once, and a value defined in terms of itself is a cycle, not a hang. */
class ThunkTest {
    @Test
    fun `a thunk computes its value once`() {
        var computed = 0
        val thunk = Thunk.lazy {
            computed++
            NumberValue.integer(1)
        }
        thunk.force()
        thunk.force()
        assertEquals(1, computed)
        assertTrue(thunk.isForced)
    }

    @Test
    fun `a thunk read while it is computing is a reference cycle, which is not its value`() {
        var reentered: Value? = null
        lateinit var thunk: Thunk
        thunk = Thunk.lazy(name = "x") {
            reentered = thunk.force()
            StringValue("done")
        }
        assertEquals(StringValue("done"), thunk.force())
        assertEquals(ErrorCode.REFERENCE_CYCLE, assertIs<Bottom>(reentered).error.code)
        assertEquals(StringValue("done"), thunk.force())
    }

    @Test
    fun `a cycle names the path that closed it`() {
        lateinit var first: Thunk
        val second = Thunk.lazy(name = "b") { first.force() }
        first = Thunk.lazy(name = "a") { second.force() }
        val cycle = assertIs<Bottom>(first.force())
        assertEquals("a: depends on itself through `b`", cycle.error.message)
    }

    @Test
    fun `a cycle is found by the thunks it passes, not by their names`() {
        lateinit var first: Thunk
        val third = Thunk.lazy(name = "x") { first.force() }
        val second = Thunk.lazy(name = "x") { third.force() }
        first = Thunk.lazy(name = "x") { second.force() }
        val cycle = assertIs<Bottom>(first.force())
        assertEquals("x: depends on itself", cycle.error.message)
    }

    @Test
    fun `comparing stops at a value still being built, and closes no cycle`() {
        var compared: Value? = NumberValue.integer(0)
        lateinit var thunk: Thunk
        thunk = Thunk.lazy {
            compared = Thunk.comparing { thunk.force() }
            NumberValue.integer(1)
        }
        assertEquals(NumberValue.integer(1), thunk.force())
        assertNull(compared)
    }

    @Test
    fun `a shape written as one definition names it without being read`() {
        val definition = Thunk.of(NumberValue.integer(1))
        val shape = Thunk.lazy(writtenAs = Thunk.WrittenAs(namesNothing = false, definition = { definition })) { error("not read") }
        assertSame(definition, shape.definition)
        assertNull(shape.known)
        val literal = Thunk.lazy(writtenAs = Thunk.WrittenAs(namesNothing = true, definition = { null })) { NumberValue.integer(2) }
        assertEquals(NumberValue.integer(2), literal.known)
    }
}
