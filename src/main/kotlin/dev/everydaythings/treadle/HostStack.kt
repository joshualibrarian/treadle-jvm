package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Walk
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue

/** [attempt], retried on a wide stack where this thread's overflows or cuts it short; [overflowed] where none holds it (SPEC §11). */
internal fun <T> withinHostStack(attempt: () -> T, isPartial: (T) -> Boolean = { false }, overflowed: () -> T): T {
    val first = attempted(attempt)
    if (first is Attempt.Finished && !isPartial(first.value)) return first.value
    val retried = if (waitingHost.get() != null) Attempt.Unavailable else attemptOnWideStack(attempt)
    return when {
        retried is Attempt.Finished -> retried.value
        first is Attempt.Finished -> first.value
        else -> overflowed()
    }
}

/** [attempt], or [overflowed] where it overflows the wide stack; elsewhere the overflow goes on, so the whole is tried there (SPEC §11). */
internal fun <T> onWideStackOr(attempt: () -> T, overflowed: () -> T): T = unlessOverflowing(attempt) { overflow ->
    if (waitingHost.get() == null) throw overflow
    overflowed()
}

/** [attempt], or where it overflows this thread's stack, [overflowed], the thread's walk as the attempt found it (SPEC §11). */
private inline fun <T> unlessOverflowing(attempt: () -> T, overflowed: (StackOverflowError) -> T): T {
    val walk = Walk.here()
    val mark = walk.mark()
    return try {
        attempt()
    } catch (overflow: StackOverflowError) {
        // What an overflow cuts short, its own unwinding may fail to take back: the frames that would are near the stack's end too.
        walk.rewind(mark)
        overflowed(overflow)
    }
}

/** `budget-depth` for [what], which nests within its budgets but deeper than this host's stack allows (SPEC §11). */
internal fun nestedTooDeep(what: String, span: Span = Span.SYNTHETIC): TreadleError =
    TreadleError(ErrorCode.BUDGET_DEPTH, "$what nests deeper than this host's stack allows", span)

/** [call], the host's code, on the thread that called treadle: this one, or, from the wide stack, the one waiting for it. */
internal fun <T> onHostThread(call: () -> T): T {
    val host = waitingHost.get() ?: return call()
    return host.run(call)
}

private sealed interface Attempt<out T> {
    class Finished<T>(val value: T) : Attempt<T>
    data object Overflowed : Attempt<Nothing>
    data object Unavailable : Attempt<Nothing>
}

private fun <T> attempted(attempt: () -> T): Attempt<T> = unlessOverflowing({ Attempt.Finished(attempt()) }) { Attempt.Overflowed }

/** On the wide stack, the thread that called treadle, which runs the host's code while it waits. */
private val waitingHost: ThreadLocal<HostThread?> = ThreadLocal()

/** [attempt] on a new thread with a wide stack; anything it throws but a stack overflow is thrown here, and so is the host's interruption. */
private fun <T> attemptOnWideStack(attempt: () -> T): Attempt<T> {
    var outcome: Result<Attempt<T>>? = null
    val host = HostThread()
    val thread = Thread(null, {
        waitingHost.set(host)
        try {
            outcome = runCatching { attempted(attempt) }
        } finally {
            host.finish()
        }
    }, "treadle-wide-stack", WIDE_STACK)
    thread.isDaemon = true
    try {
        thread.start()
    } catch (_: OutOfMemoryError) {
        return Attempt.Unavailable
    }
    try {
        host.serve()
        thread.join()
    } catch (interruption: InterruptedException) {
        // The host's calls go unanswered from now on, and the attempt, bounded by its budgets, ends before anything reads what it touched.
        host.stop()
        joinUninterruptibly(thread)
        Thread.currentThread().interrupt()
        throw interruption
    }
    return outcome?.getOrThrow() ?: Attempt.Unavailable
}

private fun joinUninterruptibly(thread: Thread) {
    var interrupted = false
    while (true) {
        try {
            thread.join()
            break
        } catch (_: InterruptedException) {
            interrupted = true
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
}

/** The calls the wide stack hands to the thread that called treadle, run in order until the attempt finishes. */
private class HostThread {
    private val calls = LinkedBlockingQueue<Runnable>()
    private var serving = true

    /** On the wide stack: [call] run by the waiting thread, what it throws thrown here. */
    fun <T> run(call: () -> T): T {
        val task = FutureTask(call)
        synchronized(this) {
            if (!serving) throw CancellationException("the host stopped waiting for treadle")
            calls.put(task)
        }
        try {
            return task.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }

    fun finish() = calls.put(FINISHED)

    /** On the waiting thread: each call, until the attempt finishes. */
    fun serve() {
        while (true) {
            val call = calls.take()
            if (call === FINISHED) return
            call.run()
        }
    }

    /** The waiting thread is interrupted: no call is run from now on. */
    fun stop() = synchronized(this) {
        serving = false
        calls.forEach { (it as? FutureTask<*>)?.cancel(false) }
    }

    private companion object {
        val FINISHED = Runnable {}
    }
}

private const val WIDE_STACK: Long = 64L shl 20
