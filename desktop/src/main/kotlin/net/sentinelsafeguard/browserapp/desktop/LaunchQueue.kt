package net.sentinelsafeguard.browserapp.desktop

// ---------------------------------------------------------------------------
// Hand-offs that arrive before there is a window. The instance
// socket opens as soon as this process owns the profile, so a
// second click on the icon (or a link clicked in another app)
// during startup is accepted at once and kept here; the window
// takes everything over, in order, the moment it exists. A
// hand-off with no links is kept too: it means "come forward".
// ---------------------------------------------------------------------------

class LaunchQueue {
    private val waiting = ArrayDeque<List<String>>()
    private var window: ((List<String>) -> Unit)? = null

    @Synchronized
    fun offer(links: List<String>) {
        val target = window
        if (target != null) target(links) else waiting.addLast(links)
    }

    /** The window is there: it gets what waited, then every later
     *  hand-off directly. [target] must not block. */
    @Synchronized
    fun attach(target: (List<String>) -> Unit) {
        window = target
        while (waiting.isNotEmpty()) target(waiting.removeFirst())
    }
}
