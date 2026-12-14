package dev.everydaythings.treadle

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/** A call the host makes at a run (SPEC §10.4): of a function the document holds, with arguments read as answers are. */
class HostCallsTest {
    /** What [run] gives calling the function at [name] of [evaluation] with [arguments], as host data. */
    private fun call(run: Run, evaluation: Evaluation, name: String, vararg arguments: Any?): Any? =
        run.call(evaluation.field(name), arguments.toList()).value.toHost()

    @Test
    fun `the host calls a function at a run, its arguments read as answers are`() {
        val evaluation = loadedClean("later(t, d): t + d\nsecond(r): r[1]\nwhole(x): x * 2")
        val run = Run(evaluation)
        assertEquals(90 * 60_000L, call(run, evaluation, "later", instant(0), evaluation.quantity(90L, "min")))
        assertEquals("b", call(run, evaluation, "second", listOf("a", "b")))
        assertEquals(listOf(6L, 3.0, 6L), listOf(3, 1.5, BigInteger.valueOf(3)).map { call(run, evaluation, "whole", it) })
    }

    @Test
    fun `the host calls a stamped function at its reader's locale, as it calls one no fragment stamped`() {
        val evaluation = loadOf(
            "main" to "dish: { serves: 4, batches(order): order.guests / serves }",
            "locale/en" to "dish: { caption(order): \"\${order.guests} guests\" }",
            "locale/es" to "dish: { caption(order): \"\${order.guests} invitados\" }",
            standardLibrary = true,
        ).assertClean()
        val run = Run(evaluation)
        fun at(name: String, tag: String): Any? {
            val function = checkNotNull(resolveLocalized(evaluation.field("dish.$name"), tag))
            return run.call(function, listOf(mapOf("guests" to 8))).value.toHost()
        }
        assertEquals(listOf<Any?>("8 guests", "8 invitados", 2L), listOf(at("caption", "en-GB"), at("caption", "es"), at("batches", "es")))
    }

    @Test
    fun `the host calls a built-in as a call written in the document does`() {
        val evaluation = loadedClean("plus(a, b): a + b")
        val run = Run(evaluation)
        assertEquals(6L, call(run, evaluation, "math.sum", listOf(1, 2, 3)))
        assertEquals(6L, call(run, evaluation, "math.fold", listOf(1, 2, 3), 0, evaluation.field("plus")))
        assertEquals("1/2", call(run, evaluation, "math.exact", 0.5))
    }

    @Test
    fun `a host's answer cannot ask the run it answers, by a call or by a formula`() {
        val evaluation = loadedClean("$SITE\$pantry: { stock(item): #int }\nviaHost(item): \$pantry.stock(item)\np: \$site.n + 0")
        val sum = evaluation.formula("p")
        lateinit var asking: Run
        fun ask(how: (Run) -> Unit): RunResult {
            val answering = HostFunction {
                how(asking)
                1
            }
            asking = Run(evaluation, mapOf("site" to mapOf("n" to 1), "pantry" to mapOf("stock" to answering)))
            return asking.call(evaluation.field("viaHost"), listOf(1))
        }
        for (result in listOf(ask { it.call(evaluation.field("viaHost"), listOf(2)) }, ask { it.evaluate(sum) })) {
            assertEquals(
                listOf(
                    ErrorCode.HOST_FAILURE to "\$pantry.stock: the host could not answer — a host's answer cannot ask the run it answers",
                ),
                result.errors.map { it.code to it.message },
            )
        }
        assertEquals(1L, asking.evaluate(sum).value.toHost(), "and the run answers what it is asked after")
    }

    @Test
    fun `a function another load gave is called as this run's, reading this run's answers`() {
        val shared = loadOf("table" to "${SITE}plus(x): x + \$site.n", standardLibrary = true).assertClean()
        val reader = loadedClean("${SITE}k: 1")
        assertEquals(42L, Run(reader, mapOf("site" to mapOf("n" to 40))).call(shared.field("plus"), listOf(2)).value.toHost())
    }
}
