package net.sentinelsafeguard.browserapp.tor

import java.io.File

// ---------------------------------------------------------------------------
// The Tor session directory wipe (Desktop 1.1.1, audit D-04).
//
// The session directory carries Tor tab URLs and titles in
// PLAINTEXT (tor-session.json, tor-session-live.json,
// tor-commands.json) plus the child's status, its logs and its
// engine profile. Through 1.1.0 only the engine profile (cef/)
// was wiped when a session ended; the sync files sat on disk
// until the next spawn. The privacy posture from 1.1.1: when a
// Tor session ends, NOTHING of it is left in the directory.
//
// Sequencing (the one subtlety): the child writes its final
// status to tor-child-status.json and the PARENT reads that
// file in watchExit before reporting the exit — so the wipe is
// split in two:
//
//   - The CHILD, on its own exit, wipes everything EXCEPT the
//     status file it just wrote and tor-child.log (the parent's
//     own redirect target for the child's output; the child
//     cannot retire the parent's file handle, and on some
//     platforms could not delete it while it is held open).
//   - The PARENT, in watchExit AFTER reading the status, wipes
//     the whole directory contents — status, log and anything
//     the child was too dead to remove included.
//   - clearSessionFiles (parent, always called after the child
//     is dead) is the same full wipe.
//
// Spawn and app startup already wiped/recreated the whole
// directory; with these, the directory is also empty BETWEEN
// sessions, not just at the start of the next one.
// ---------------------------------------------------------------------------

object TorSessionWipe {

    /** What the child's own exit leaves standing for the parent:
     *  its final status (the parent's exit observation reads it)
     *  and the parent-owned child log. Everything else goes. */
    val CHILD_KEEP: Set<String> = setOf(
        TorProcessHost.STATUS_FILE,
        TorProcessHost.CHILD_LOG,
    )

    /** Deletes every entry inside [dir] whose name is not in
     *  [keep] (recursively for directories). The directory itself
     *  stays — the next spawn recreates it anyway, and callers
     *  hold paths into it. Never throws. */
    fun wipeContents(dir: File, keep: Set<String> = emptySet()) {
        val entries = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (entry in entries) {
            if (entry.name in keep) continue
            runCatching { entry.deleteRecursively() }
        }
    }

    /** The child's exit wipe: everything but [CHILD_KEEP]. */
    fun wipeChildSide(dir: File) = wipeContents(dir, CHILD_KEEP)

    /** The parent's wipe: the whole directory contents. Only
     *  ever called once the child is dead (after its status has
     *  been read, or after an ordered exit completed).
     *
     *  A child that crashed or had to be killed leaves engine
     *  helpers behind for a moment, and Windows refuses to
     *  delete what they still hold open. One pass then left the
     *  Tor engine profile on disk until the next start, so this
     *  keeps trying while anything remains, up to [WAIT_MS]. */
    fun wipeAll(dir: File) {
        val deadline = System.nanoTime() + WAIT_MS * 1_000_000
        while (true) {
            wipeContents(dir)
            val left = runCatching { dir.list() }.getOrNull()
            if (left.isNullOrEmpty() || System.nanoTime() > deadline) return
            Thread.sleep(100)
        }
    }

    private const val WAIT_MS = 5_000L
}
