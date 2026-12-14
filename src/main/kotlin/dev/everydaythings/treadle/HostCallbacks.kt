package dev.everydaythings.treadle

import java.io.IOException

/** A function the host answers (SPEC §10.2), handed over among the constants or a run's answers; called on the calling thread. */
public fun interface HostFunction {
    /** The answer to [arguments], each exported as [toHost] does, an instant as a [java.time.Instant]; a throw is `host-failure`. */
    @Throws(Exception::class)
    public fun call(arguments: List<Any?>): Any?
}

/** Finds a bundle's fragments by its name, for `use` (SPEC §2.8); called once per name, on the thread that called [load]. */
public fun interface ImportResolver {
    /** The fragments of the bundle [bundleName], or null where the host has none of that name; what it throws reaches [load]'s caller. */
    @Throws(IOException::class)
    public fun fragmentsOf(bundleName: String): List<Fragment>?
}

/** Asked, as a load spends its steps, whether to go on; called on the thread that called [load]. */
public fun interface LoadCancellation {
    /** Returns to let the load go on; what it throws cancels the load and reaches [load]'s caller. */
    @Throws(InterruptedException::class)
    public fun check()
}
