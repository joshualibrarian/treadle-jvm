package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.HostFunction
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.formula
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.runField
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import java.time.Duration
import java.time.Instant
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** A host's function (SPEC §10.2): answered for each call, from its arguments as data, and held to its contract (SPEC §10.3). */
class HostFunctionsTest {
    private val pantryContract = "\$pantry: { restock(item, after): #instant | null, within(low, high): low..high }\n"
    private val at = "at: instant`2026-01-01T00:00:00Z`\n"
    private val restocked = Instant.parse("2026-01-04T00:00:00Z").toEpochMilli()

    /** A pantry that restocks every item three days after the instant it is asked about, but saffron never, and keeps what it is asked. */
    private class Pantry {
        val asked = mutableListOf<List<Any?>>()
        val functions = mapOf(
            "restock" to HostFunction { arguments ->
                asked += arguments
                val (item, after) = arguments
                if ((item as Map<*, *>)["item"] == "saffron") null else (after as Instant).plus(Duration.ofDays(3))
            },
            "within" to HostFunction { (_, high) -> (high as Long) + 1 },
        )
    }

    @Test
    fun `a host's function meets a contract's #function, and its calls are answered`() {
        val evaluation = loadOne("\$tools: { twice: #function }\nfour: \$tools.twice(2)").assertClean()
        val twice = HostFunction { (x) -> (x as Long) * 2 }
        assertEquals(4L, evaluation.runField("four", mapOf("tools" to mapOf("twice" to twice))).value.toHost())
    }

    @Test
    fun `a call of a host's function waits for the run, which answers it`() {
        val evaluation = loadOne(
            pantryContract + at + "p: \$pantry.restock({ item: \"flour\" }, at)\nq: \$pantry.restock({ item: \"saffron\" }, at)",
        ).assertClean()
        assertIs<FormulaValue>(evaluation.field("p"))
        val answers = mapOf("pantry" to Pantry().functions)
        assertEquals(restocked, evaluation.runField("p", answers).value.toHost())
        assertNull(evaluation.runField("q", answers).value.toHost())
    }

    @Test
    fun `a run asks the host once for each set of arguments, and another run asks again`() {
        val source =
            pantryContract + at +
                "flour: { item: \"flour\" }\nlater(t): \$pantry.restock(flour, t)\np: later(at)\nq: later(at) < later(at + 1d)"
        val evaluation = loadOne(source, standardLibrary = true).assertClean()
        val pantry = Pantry()
        val runs = List(2) {
            val run = Run(evaluation, mapOf("pantry" to pantry.functions))
            listOf("p", "q").map { run.evaluate(evaluation.formula(it)).value.toHost() } to pantry.asked.size
        }
        assertEquals(listOf(listOf(restocked, true) to 2, listOf(restocked, true) to 4), runs)
    }

    @Test
    fun `its arguments cross as data, an instant as the platform's own, and one that is no data is refused at load`() {
        val evaluation = loadOne(
            pantryContract + at + "p: \$pantry.restock({ item: \"flour\", shelf: 0 }, at)\nq: \$pantry.restock(math.max, at)",
            standardLibrary = true,
        )
        assertEquals(listOf("\$pantry.restock: the host takes data, and a function is not data"), evaluation.messages())
        val pantry = Pantry()
        evaluation.runField("p", mapOf("pantry" to pantry.functions))
        assertEquals(listOf(listOf(mapOf("item" to "flour", "shelf" to 0L), Instant.parse("2026-01-01T00:00:00Z"))), pantry.asked)
    }

    @Test
    fun `an argument that holds a formula makes the call wait for the run, which reads it`() {
        val evaluation = loadOne(
            "\$site: { staple: #string }\n" + pantryContract + at + "order: { item: \$site.staple }\np: \$pantry.restock(order, at)",
            standardLibrary = true,
        ).assertClean()
        assertIs<FormulaValue>(evaluation.field("p"))
        val pantry = Pantry()
        evaluation.runField("p", mapOf("site" to mapOf("staple" to "flour"), "pantry" to pantry.functions))
        assertEquals(listOf(listOf(mapOf("item" to "flour"), Instant.parse("2026-01-01T00:00:00Z"))), pantry.asked)
    }

    @Test
    fun `each answer is held to the shape the contract's function gives for its arguments`() {
        val evaluation = loadOne(pantryContract + "p: \$pantry.within(1, 5)\nr: \$pantry.within(1, 1)").assertClean()
        fun said(name: String, answers: Map<String, Any?>) = evaluation.runField(name, answers).errors.map { it.message }
        val answers = mapOf("pantry" to Pantry().functions)
        assertEquals(listOf("\$pantry.within: the host's answer does not satisfy `\$pantry` — 6 is outside 1..5"), said("p", answers))
        val notAFunction = mapOf("pantry" to Pantry().functions + ("within" to 5))
        assertEquals(
            listOf("\$pantry.within: the host's answer does not satisfy `\$pantry` — 5 is not a function"),
            said("r", notAFunction),
        )
    }

    @Test
    fun `a host that cannot answer makes what reads it ⊥, whether a call or a field it computes`() {
        val evaluation = loadOne(
            "\$pantry: { restock(item, after): #instant }\n" + at + "p: \$pantry.restock({ item: \"flour\" }, at)",
        ).assertClean()
        val closed = mapOf("restock" to HostFunction { throw IllegalStateException("the supplier is closed") })
        assertEquals(
            listOf(ErrorCode.HOST_FAILURE to "\$pantry.restock: the host could not answer — the supplier is closed"),
            evaluation.runField("p", mapOf("pantry" to closed)).errors.map { it.code to it.message },
        )
        val fields = loadOne("\$db: { count: #int }\np: \$db.count + 1").assertClean()
        val down = mapOf("count" to Supplier<Any> { throw IllegalStateException("the database is down") })
        assertEquals(
            listOf(ErrorCode.HOST_FAILURE to "\$db.count: the host could not answer — the database is down"),
            fields.runField("p", mapOf("db" to down)).errors.map { it.code to it.message },
        )
    }

    @Test
    fun `a host's throw is its failure to answer, said with no reason where it gives none or its reason cannot be read`() {
        val evaluation = loadOne("\$scale: { weigh(item): #int }\np: \$scale.weigh(1)").assertClean()
        val unreadable = object : RuntimeException() {
            override val message: String get() = throw IllegalStateException("the message itself throws")
        }
        for (thrown in listOf(IllegalStateException(), Exception(), unreadable)) {
            val weigh = HostFunction { throw thrown }
            assertEquals(
                listOf(ErrorCode.HOST_FAILURE to "\$scale.weigh: the host could not answer"),
                evaluation.runField("p", mapOf("scale" to mapOf("weigh" to weigh))).errors.map { it.code to it.message },
                thrown.javaClass.name,
            )
        }
    }

    @Test
    fun `a function handed over at load is asked once, and the load keeps its answer for every run`() {
        val pantry = Pantry()
        val source =
            pantryContract + at +
                "\$tick: #int\np: \$pantry.restock({ item: \"flour\" }, at)\nq: \$tick > 0 ? \$pantry.restock({ item: \"flour\" }, at) : null"
        val evaluation = loadOne(
            source,
            options = LoadOptions(constants = mapOf("pantry" to pantry.functions)),
        ).assertClean()
        assertEquals(restocked, evaluation.field("p").toHost())
        assertEquals(restocked, evaluation.runField("q", mapOf("tick" to 1)).value.toHost())
        assertEquals(restocked, evaluation.runField("q", mapOf("tick" to 2)).value.toHost())
        // A constant gives the same arguments the same answer at the load and at every run (SPEC §10.2).
        assertEquals(1, pantry.asked.size)
    }

    @Test
    fun `two of a host's functions meet only where they are one function, at the load and at a run`() {
        val functions = Pantry().functions
        val source = pantryContract + "same: \$pantry.restock & \$pantry.restock\nother: \$pantry.restock & \$pantry.within"
        val atLoad = loadOne(source, options = LoadOptions(constants = mapOf("pantry" to functions)))
        assertEquals(listOf("other: a function meets only `_`, `#function` and itself, not another function"), atLoad.messages())
        assertIs<FunctionValue>(atLoad.field("same"))
        val evaluation = loadOne(source).assertClean()
        assertIs<FunctionValue>(evaluation.runField("same", mapOf("pantry" to functions)).value)
        assertEquals(
            listOf("other: a function meets only `_`, `#function` and itself, not another function"),
            evaluation.runField("other", mapOf("pantry" to functions)).errors.map { it.message },
        )
    }

    @Test
    fun `one function's answer is held to the contract of each oracle that hands it over`() {
        val roll = HostFunction { 3L }
        val evaluation = loadOne(
            "\$a: { roll(sides): 1..sides }\n\$b: { roll(sides): #string }\nx: \$a.roll(6)\ny: \$b.roll(6)",
            options = LoadOptions(constants = mapOf("a" to mapOf("roll" to roll), "b" to mapOf("roll" to roll))),
        )
        // One answer for the same arguments, held to each contract on each read (SPEC §10.2, §10.3).
        assertEquals(mapOf("x" to 3L), evaluation.toHost())
        assertEquals(listOf(ErrorCode.TYPE_MISMATCH), evaluation.verify().map { it.code })
    }

    @Test
    fun `one host function handed over twice meets itself`() {
        val roll = HostFunction { (sides) -> sides }
        val evaluation = loadOne(
            "both: \$one & \$two\nx: both(6)",
            options = LoadOptions(constants = mapOf("one" to roll, "two" to roll)),
        ).assertClean()
        assertEquals(6L, evaluation.field("x").toHost())
    }

    @Test
    fun `a fold applies a host's function as any other`() {
        val evaluation = loadOne(
            "\$tally: { add(total, x): #int }\np: math.fold(1..4, 0, \$tally.add)",
            standardLibrary = true,
        ).assertClean()
        val tally = mapOf("add" to HostFunction { (total, x) -> (total as Long) + (x as Long) * 10 })
        assertEquals(100L, evaluation.runField("p", mapOf("tally" to tally)).value.toHost())
    }

    @Test
    fun `a function no contract declares takes the arguments it is given`() {
        val count = HostFunction { arguments -> arguments.size }
        val evaluation = loadOne(
            "a: \$shop.count()\nb: \$shop.count(1, \"two\")",
            options = LoadOptions(constants = mapOf("shop" to mapOf("count" to count))),
        ).assertClean()
        assertEquals(mapOf("a" to 0L, "b" to 2L), evaluation.toHost())
    }

    @Test
    fun `a run asks the host again for arguments that cross alike but differ, an instant and its text, an integer and a float`() {
        val evaluation = loadOne(
            "\$catalog: { kind(x): #string }\na: \$catalog.kind(instant`2026-01-01T00:00:00Z`)\n" +
                "b: \$catalog.kind(\"2026-01-01T00:00:00.000Z\")\nc: \$catalog.kind(1)\nd: \$catalog.kind(1.0)",
        ).assertClean()
        val asked = mutableListOf<Any?>()
        val kind = HostFunction { (argument) ->
            asked += argument
            argument?.javaClass?.simpleName
        }
        val run = Run(evaluation, mapOf("catalog" to mapOf("kind" to kind)))
        assertEquals(
            listOf("Instant", "String", "Long", "Double"),
            listOf("a", "b", "c", "d").map {
                run.evaluate(evaluation.formula(it)).value.toHost()
            },
        )
        assertEquals(4, asked.size)
    }

    @Test
    fun `a sequence crosses with its order, so two that differ only in order are asked for apart`() {
        val first = HostFunction { (sequence) -> (sequence as Map<*, *>).keys.first() }
        val evaluation = loadOne(
            "\$fx: { first(s): #string }\nx: \$fx.first([ a: 1, b: 2 ])\ny: \$fx.first([ b: 2, a: 1 ])",
            options = LoadOptions(constants = mapOf("fx" to mapOf("first" to first))),
        ).assertClean()
        assertEquals(mapOf("x" to "a", "y" to "b"), evaluation.toHost())
    }

    @Test
    fun `a function no contract declares that cannot answer is said without a path`() {
        val evaluation = loadOne("\$shop: _\nclosed: \$shop.restock()", standardLibrary = true).assertClean()
        val shop = mapOf("restock" to HostFunction { throw IllegalStateException("the supplier is closed") })
        val said = evaluation.runField("closed", mapOf("shop" to shop)).errors.map { it.message }
        assertEquals(listOf("the host could not answer — the supplier is closed"), said)
    }

    @Test
    fun `a formula that is null at the run crosses to the host as null`() {
        val source = "\$flags: { quiet: #bool }\n\$log: { write(entry): #string }\n" +
            "entry: { level: \$flags.quiet ? null : \"info\" }\nout: \$log.write(entry)"
        val evaluation = loadOne(source, standardLibrary = true).assertClean()
        val written = mutableListOf<Any?>()
        val log = mapOf(
            "write" to HostFunction { (entry) ->
                written += entry
                "ok"
            },
        )
        assertEquals("ok", evaluation.runField("out", mapOf("flags" to mapOf("quiet" to true), "log" to log)).value.toHost())
        assertEquals(listOf<Any?>(mapOf("level" to null)), written)
    }

    @Test
    fun `an argument is charged to steps as its export is, so one that shares its parts along every path stops the load`() {
        val nested = (1..24).fold("[1, 2]") { inner, _ -> "two($inner)" }
        val constants = mapOf("fx" to mapOf("f" to HostFunction { 1L }))
        val evaluation = loadOne("\$fx: { f(x): #int }\ntwo(x): [x, x]\ny: \$fx.f($nested)", options = LoadOptions(constants = constants))
        assertEquals(listOf(ErrorCode.BUDGET_STEPS), evaluation.verify().map { it.code })
    }
}
