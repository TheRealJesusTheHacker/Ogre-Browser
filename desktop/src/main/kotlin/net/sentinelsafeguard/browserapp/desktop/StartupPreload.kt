package net.sentinelsafeguard.browserapp.desktop

import java.util.concurrent.atomic.AtomicInteger

// ---------------------------------------------------------------------------
// Reads ahead the classes the first window needs. Showing Home takes
// about 3,000 classes from the application's jars, and Java loads and
// verifies each one at the moment the drawing thread first touches
// it. Background threads go through the same list (startup-classes.txt,
// in the order they are needed) and the drawing thread finds most of
// them ready. Nothing is initialized here, so no application code runs
// early or on another thread; a name that no longer exists is skipped.
//
// To renew the list: run with -Xlog:class+load:file=x.log, close the
// app at Home, and feed x.log to tools/generate_startup_classes.py.
// ---------------------------------------------------------------------------

object StartupPreload {
    private const val THREADS = 3

    fun start() {
        val next = AtomicInteger()
        val names by lazy {
            StartupPreload::class.java.getResourceAsStream("/startup-classes.txt")
                ?.bufferedReader()?.readLines().orEmpty()
        }
        repeat(THREADS) { n ->
            Thread({
                val loader = StartupPreload::class.java.classLoader
                while (true) {
                    val name = names.getOrNull(next.getAndIncrement()) ?: break
                    // Asking for the methods links the class (that is
                    // the verification) without initializing it.
                    try {
                        Class.forName(name, false, loader).declaredMethods
                    } catch (_: Throwable) {
                    }
                }
            }, "ogre-preload-$n").apply { isDaemon = true }.start()
        }
    }
}
