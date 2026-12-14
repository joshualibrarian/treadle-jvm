package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.formula
import dev.everydaythings.treadle.int
import dev.everydaythings.treadle.loadMany
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.loadedClean
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.runField
import dev.everydaythings.treadle.toHost
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.FormulaValue
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The host's side of oracles (SPEC §10.1–10.4): formulas, runs and checked answers. */
class OraclesTest {
    private val request = "\$request: { id: #int, user: #string, origin?: { region: #string } }\n"

    @Test
    fun `reading an oracle makes a formula, and so does reading a formula`() {
        val evaluation = loadOne("\$meter: { reading: #int }\nnext: \$meter.reading + 2\nhigh: next > 20\nfixed: 2 + 2").assertClean()
        // Touch only document names and it folds at load.
        assertEquals(4L, evaluation.int("fixed"))
        assertIs<FormulaValue>(evaluation.field("next"))
        assertIs<FormulaValue>(evaluation.field("high"))
        assertEquals(listOf(listOf("next"), listOf("high")), evaluation.formulas().map { it.path })
    }

    @Test
    fun `a run evaluates a formula with what the host answers`() {
        // The host answers every field the contract requires, and the formula selects the one it reads.
        val evaluation = loadOne("\$meter: { reading: #int, scale: #int }\nnext: \$meter.reading + 2").assertClean()
        val run = evaluation.runField("next", mapOf("meter" to mapOf("reading" to 4, "scale" to 50)))
        assertEquals(6L, run.value.toHost())
        assertEquals(emptyList(), run.errors)
    }

    @Test
    fun `an answer that fails its contract is ⊥, said at the contract`() {
        val evaluation = loadedClean(request + "t: \$request.id + 1")
        val answer = evaluation.runField("t", mapOf("request" to mapOf("id" to "soon", "user" to "ada"))).value
        assertIs<Bottom>(answer)
        assertEquals(ErrorCode.TYPE_MISMATCH, answer.error.code)
        assertEquals("\$request.id: the host's answer does not satisfy `\$request` — \"soon\" is not an #int", answer.error.message)
        assertEquals("main", answer.error.span.fragment?.name)
    }

    @Test
    fun `an answer missing a field its contract requires is said once, naming the field, and its other fields stand`() {
        val evaluation = loadedClean(request + "t: \$request.id + 1")
        val ran = evaluation.runField("t", mapOf("request" to mapOf("id" to 5)))
        assertEquals(6L, ran.value.toHost())
        assertEquals(
            listOf("\$request.user: the host's answer gives it no value — `\$request` requires #string"),
            ran.errors.map { it.message },
        )
    }

    @Test
    fun `a host field the formula never reads is never read to be checked`() {
        var reads = 0
        // Read, it would fail its contract.
        val origin = Supplier {
            reads++
            mapOf("region" to 7)
        }
        val evaluation = loadedClean(request + "t: \$request.id + 1")
        assertEquals(6L, evaluation.runField("t", mapOf("request" to mapOf("id" to 5, "user" to "ada", "origin" to origin))).value.toHost())
        assertEquals(0, reads)
    }

    @Test
    fun `a constant the document never names is never read, nor any field of one it never reads`() {
        var read = 0
        fun port(port: Int) = Supplier {
            read++
            mapOf("port" to port)
        }
        val unused = lazy {
            read++
            mapOf("port" to 4)
        }
        val constants = mapOf("site" to mapOf("eu" to port(1), "us" to port(2)), "whole" to port(3), "unused" to unused)
        loadOf("main" to "x: 1", options = LoadOptions(constants = constants)).assertClean()
        assertEquals(0, read, "nothing the document names, nothing read")
        val evaluation = loadOf(
            "main" to "y: \$site.eu.port",
            options = LoadOptions(constants = constants),
        ).assertClean()
        assertEquals(1, read, "only the field the document read")
        assertEquals(1L, evaluation.int("y"))
    }

    @Test
    fun `an answer takes what its contract gives the fields it lacks, and holds the fields its contract names first, in its order`() {
        val constants = mapOf("site" to linkedMapOf("extra" to 1, "host" to "example.org"))
        val contract = "\$site: { scheme: \"https\", host: #string, port: *80 | #int }\nsite: \$site"
        val evaluation = loadOf("main" to contract, options = LoadOptions(constants = constants)).assertClean()
        val site = mapOf("scheme" to "https", "host" to "example.org", "port" to 80L, "extra" to 1L)
        assertEquals(site.toList(), (evaluation.toHost()?.get("site") as Map<*, *>).toList())
    }

    @Test
    fun `a constant with no treadle meaning is said once, where the load first reads it`() {
        for (constant in listOf(Double.NaN, setOf(1), "\uD800", mapOf(1 to 2))) {
            val evaluation = loadOf("t" to "x: \$c\ny: \$c", options = LoadOptions(constants = mapOf("c" to constant)))
            assertEquals(listOf(ErrorCode.TYPE_MISMATCH to 1), evaluation.verify().map { it.code to it.span.line }, "$constant")
        }
    }

    @Test
    fun `a host field the formula reads is read once, however often, and one _ asks for is never read`() {
        val evaluation = loadedClean("\$stats: { cheap: #int, dear: #int, data: _ }\nonce: \$stats.dear + \$stats.dear")
        var dear = 0
        var data = 0
        val stats = mapOf(
            "cheap" to 1,
            "dear" to Supplier {
                dear++
                41
            },
            "data" to Supplier {
                data++
                mapOf("a" to 1)
            },
        )
        val twice = evaluation.runField("once", mapOf("stats" to stats))
        assertEquals(emptyList(), twice.errors)
        assertEquals(82L, twice.value.toHost())
        assertEquals(1, dear, "a Supplier the formula reads is asked once, however often it is read")
        assertEquals(0, data, "`_` in a contract asks nothing, so it reads nothing")
    }

    @Test
    fun `a host list's item answers to its contract once, however often it is read`() {
        // Read three times or once, the extra reads cost the same whatever the contract asks of the item.
        fun cost(contract: String, reads: Int): Long {
            val sum = List(reads) { "\$xs[0]" }.joinToString(" + ")
            val options = LoadOptions(constants = mapOf("xs" to listOf(1, 2)))
            return loadOne("\$xs: $contract\np: $sum", standardLibrary = true, options = options).assertClean().budget.stepsLeft
        }
        fun extraReads(contract: String) = cost(contract, 1) - cost(contract, 3)
        assertEquals(extraReads("[...#int]"), extraReads("[...#int & 0..9]"))
    }

    @Test
    fun `a bundle declares its own measures and oracles, its declarations holding their units and names`() {
        val evaluation = loadMany("~length: { km: 1000, m: 1, cm: 1/100 }\n~angle: { deg: 1 }\n\$order: { guests: #int }").assertClean()
        assertEquals(1000L, evaluation.declarations.unit("km")?.size?.toHost())
        assertEquals("angle", evaluation.declarations.unit("deg")?.measure, "a unit's axis is its measure's name")
        assertTrue("order" in evaluation.declarations.contracts, "a contract declares the oracle `\$order`")
    }

    @Test
    fun `an answer a Supplier gives is read only when its name is, and a Supplier that throws is a host-failure there`() {
        var reads = 0
        val failing = mapOf(
            "site" to Supplier<Any?> {
                reads++
                throw IllegalStateException("site is down")
            },
        )
        val unread = loadOf("main" to "\$site: { n: #int }\nx: 1", standardLibrary = true, options = LoadOptions(constants = failing))
        assertEquals(emptyList<ErrorCode>() to 0, unread.codes() to reads)
        val read = loadOf("main" to "\$site: { n: #int }\nx: \$site.n", standardLibrary = true, options = LoadOptions(constants = failing))
        assertEquals(listOf("\$site: the host could not answer — site is down") to 1, read.messages() to reads)
        val evaluation = loadedClean("\$site: { n: #int }\nx: \$site.n + 1")
        val run = Run(evaluation, failing)
        assertEquals(1, reads, "a run reads no answer when it is made")
        assertEquals(listOf(ErrorCode.HOST_FAILURE), run.evaluate(evaluation.formula("x")).errors.map { it.code })
    }

    @Test
    fun `a field a constant leaves out waits for a run through an item too, and a run's answer is held to the path it needs`() {
        val dbs = mapOf("site" to mapOf("dbs" to listOf(mapOf("host" to "a"))))
        val source = "\$site: { dbs: [...{ host: #string, port: #int }] }\nhost: \$site.dbs[0].host\nport: \$site.dbs[0].port"
        val evaluation = loadOne(source, options = LoadOptions(constants = dbs)).assertClean()
        assertEquals(mapOf("host" to "a"), evaluation.root.toHost())
        assertEquals(1L, evaluation.runField("port", mapOf("site" to mapOf("dbs" to listOf(mapOf("port" to 1))))).value.toHost())
        val noList = evaluation.runField("port", mapOf("site" to mapOf("dbs" to 5)))
        assertEquals(listOf("\$site.dbs: the host's answer does not satisfy `\$site` — 5 is not a list"), noList.errors.map { it.message })
        val unanswered = evaluation.runField("port")
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED to "\$site.dbs[0].port"), unanswered.errors.map { it.code to it.path })
    }

    @Test
    fun `a read past a field a constant leaves out is judged at load, through a name that holds the constant`() {
        val evaluation =
            loadOne(
                "\$site: { port: #int }\ns: \$site\nk: s.port.k",
                options = LoadOptions(constants = mapOf("site" to emptyMap<String, Any>())),
            )
        assertEquals(listOf(ErrorCode.UNKNOWN_NAME to "k"), evaluation.verify().map { it.code to it.path })
    }

    @Test
    fun `a constant's item whose part reads a run is checked at each run`() {
        val source = "\$fx: { n: #int }\n\$site: { xs: [...(1..\$fx.n)] }\nm: \$site.xs[0]"
        val evaluation = loadOne(source, options = LoadOptions(constants = mapOf("site" to mapOf("xs" to listOf(3))))).assertClean()
        val run = { n: Int -> evaluation.runField("m", mapOf("fx" to mapOf("n" to n))) }
        assertEquals(listOf(ErrorCode.OUT_OF_RANGE to "\$site.xs[0]"), run(2).errors.map { it.code to it.path })
        assertEquals(3L, run(5).value.toHost())
        assertEquals(listOf(ErrorCode.OUT_OF_RANGE), run(1).errors.map { it.code })
    }
}
