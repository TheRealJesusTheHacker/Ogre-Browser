package net.sentinelsafeguard.browserapp.tor

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// ---------------------------------------------------------------------------
// Runs a block on the process MAIN thread and returns its result
// to the (background) caller, rethrowing the block's own exception
// verbatim. Pure java.util.concurrent — no Android types — so the
// thread discipline is unit-pinnable on the JVM (TorRuntime's
// Android wiring, Looper/Handler, lives in TorRuntime).
//
// Why this exists (1.2.1): GeckoRuntime.create() must run on the
// process main thread. GeckoView enforces it — create() throws
// IllegalThreadStateException ("Expected thread 2 (\"main\"), but
// running on thread N") from any other thread. The :tor setup
// sequence runs on a background executor (it blocks on SOCKS
// probes and prefs latches, which must NOT block the UI), so the
// create call hops through here: posted to the main looper,
// awaited on a bounded latch. The main thread itself is never
// blocked by the wait — it only runs the posted create, which is
// the one step that legally requires it.
//
// Semantics:
//  - Already on the main thread: the block runs inline; the
//    poster is never invoked.
//  - Off the main thread: the block is posted; the caller waits
//    up to timeoutMs. The block's exception is rethrown to the
//    caller unchanged (TorRuntime's RUNTIME capture depends on
//    seeing create's real exception, not a wrapper).
//  - Timeout: IllegalStateException to the caller — fail-closed,
//    never a hang. A block that runs LATE (after a timeout) still
//    executes on the main thread; its result is discarded. For
//    the create call that means an untracked runtime could exist
//    in the process — but TorRuntime only ever hands out the
//    instance its own create call returned, so nothing can build
//    a session on the orphan; and a 30 s timeout against a create
//    that takes seconds, on a main thread this activity never
//    blocks, is not a path the device flow can reach.
// ---------------------------------------------------------------------------

class MainThreadDispatcher(
    private val isMainThread: () -> Boolean,
    private val postToMain: (Runnable) -> Unit,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    fun <T> runOnMain(block: () -> T): T {
        if (isMainThread()) return block()
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<Result<T>?>(null)
        postToMain(
            Runnable {
                outcome.set(runCatching(block))
                latch.countDown()
            },
        )
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException(
                "main thread did not run the posted block within ${timeoutMs}ms",
            )
        }
        return outcome.get()!!.getOrThrow()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
