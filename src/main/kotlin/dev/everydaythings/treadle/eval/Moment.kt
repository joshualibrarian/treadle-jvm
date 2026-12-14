package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.host.CallAnswers
import dev.everydaythings.treadle.host.HostCalls
import dev.everydaythings.treadle.host.HostMoment
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.MeetMemory
import dev.everydaythings.treadle.lattice.Written
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.identitySet
import java.util.IdentityHashMap

/** The load, or one formula at a run: what it spends and says, so no run spends or reports into another (SPEC §3.6, §11). */
internal class Moment(
    val budget: Budget,
    override val errors: Errors,
    /** The oracles a run answers, which `$name` reads; null at load. */
    override val answers: Map<String, Thunk>? = null,
    /** Each formula found on a reference cycle, with its ⊥, so a run reports that cycle once (SPEC §3.5, §12.2). */
    val cycles: MutableMap<FormulaValue, Value> = IdentityHashMap(),
    /** The facets the bundle declares, for what its meets say (SPEC §6.3). */
    facets: () -> List<Axis.Facet> = { emptyList() },
    /** What the run keeps of what it computes; null at load. */
    val memory: RunMemory? = null,
    /** Where this load or run asks its host, once each however often the work is attempted (SPEC §11). */
    override val host: HostCalls = HostCalls(),
    /** What this load or run read of its host's functions, a step for each set of arguments (SPEC §10.2). */
    override val callAnswers: CallAnswers = CallAnswers(),
    /** The patterns this load or run compiled; a run's beside its load's, which it reads but never grows. */
    val patterns: PatternCache = PatternCache(),
    /** What the document writes, as its meets ask it. */
    written: Written = Written.NOTHING,
    /** What its meets charge: the budget of the moment under way when they are made or read (SPEC §11). */
    charged: () -> Budget = { budget },
    /** What its meets learn of values: the load's, or one that reads the load's beside its own. */
    meetMemory: MeetMemory = MeetMemory(charged),
    /** A host's meet, which offers no edit and says what it finds in a value it built at no place (SPEC §12.6). */
    forHost: Boolean = false,
) : HostMoment {
    override val meet: Meet =
        Meet(charged, ::readToCompare, facets, memory = meetMemory, written = written, forHost = forHost)

    /** Each value with no place a read of a host's thunk found ⊥, placed at the first read, so it is said once (SPEC §10.3, §12.6). */
    val firstReads: MutableMap<Thunk, Value> = IdentityHashMap()

    /** Catches recursion through a function value, which the load's [CallGraph] cannot see. */
    val callStack = arrayListOf<FunctionValue>()

    /** So a formula that reads itself at a run is an error, not a stack overflow. */
    val runningFormulas: MutableSet<FormulaValue> = identitySet()

    /** Reads to compare two arms, null rather than closing a cycle on a value already being built (SPEC §3.4). */
    private fun readToCompare(thunk: Thunk): Value? = Thunk.comparing { thunk.force() }
}
