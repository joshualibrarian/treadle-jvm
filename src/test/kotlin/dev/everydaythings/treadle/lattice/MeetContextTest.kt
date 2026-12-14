package dev.everydaythings.treadle.lattice

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.value.Binding
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Top
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** A meet started now and made later is made in the context it was started in: its probe and edit. */
class MeetContextTest {
    @Test
    fun `a lazy meet is made in the context it was started in, whoever forces it`() {
        val meet = Meet(Budget())
        var seen: MeetContext? = null
        val started = meet.inProbe {
            meet.lazyMeet {
                seen = meet.context
                Top(span = Span.SYNTHETIC)
            }
        }
        meet.unprobed { started.force() }
        assertEquals(MeetContext(probing = true), seen)
        assertEquals(MeetContext(), meet.context)
    }

    @Test
    fun `a scope restores the context it replaced, even when its block throws`() {
        val meet = Meet(Budget())
        assertFailsWith<IllegalStateException> { meet.inProbe { error("stopped") } }
        assertEquals(MeetContext(), meet.context)
    }

    @Test
    fun `an expression read outside is in no probe, and in its edit`() {
        val meet = Meet(Budget())
        val edit = Binding(Thunk.of(Top(span = Span.SYNTHETIC)))
        val inside = meet.within(MeetContext(probing = true, edit = edit)) { meet.outside { meet.context } }
        assertEquals(MeetContext(edit = edit), inside)
        assertNull(meet.context.edit)
    }
}
