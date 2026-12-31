package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// A set of host names kept as bytes. The bundled lists name about
// 120,000 hosts; as Java strings in a HashSet each one costs four
// objects, here it costs its own letters and eight bytes. Every
// entry keeps the position of its host in [blob] and the number it
// was added with, which is what the rule engine looks rules up by.
// ---------------------------------------------------------------------------

internal class HostTable(private val blob: ByteArray, expected: Int) {
    private var starts = IntArray(expected.coerceAtLeast(16))
    private var ends = IntArray(starts.size)

    // Open addressing, at most half full; a slot holds entry + 1.
    private var slots = IntArray(slotsFor(starts.size))

    var size = 0
        private set

    /** Adds the host at blob[from, to). The same host may be added
     *  again; [forEach] then visits every entry. */
    fun add(from: Int, to: Int): Int {
        if (size == starts.size) grow()
        starts[size] = from
        ends[size] = to
        insert(size)
        return size++
    }

    fun contains(host: ByteArray, from: Int): Boolean {
        forEach(host, from) { return true }
        return false
    }

    /** Visits every entry equal to host[from, end). */
    inline fun forEach(host: ByteArray, from: Int, visit: (Int) -> Unit) {
        var s = slotOf(hash(host, from, host.size))
        while (true) {
            val entry = entryAt(s)
            if (entry < 0) return
            if (isHost(entry, host, from)) visit(entry)
            s = nextSlot(s)
        }
    }

    fun slotOf(hash: Int): Int = (hash xor (hash ushr 15)) and (slots.size - 1)
    fun nextSlot(slot: Int): Int = (slot + 1) and (slots.size - 1)
    fun entryAt(slot: Int): Int = slots[slot] - 1

    fun isHost(entry: Int, host: ByteArray, from: Int): Boolean =
        java.util.Arrays.equals(blob, starts[entry], ends[entry], host, from, host.size)

    fun hash(bytes: ByteArray, from: Int, to: Int): Int {
        var h = 0
        for (i in from until to) h = h * 31 + bytes[i]
        return h
    }

    private fun insert(entry: Int) {
        var s = slotOf(hash(blob, starts[entry], ends[entry]))
        while (slots[s] != 0) s = nextSlot(s)
        slots[s] = entry + 1
    }

    private fun grow() {
        starts = starts.copyOf(size * 2)
        ends = ends.copyOf(size * 2)
        slots = IntArray(slotsFor(starts.size))
        for (entry in 0 until size) insert(entry)
    }

    companion object {
        private fun slotsFor(entries: Int): Int =
            Integer.highestOneBit(entries.coerceAtLeast(8) * 2 - 1) * 2

        /** A bundled resource as bytes, read straight into an array
         *  of its own size: no text, no second copy. */
        fun resource(path: String): ByteArray {
            val url = HostTable::class.java.getResource(path) ?: return ByteArray(0)
            val connection = url.openConnection()
            val size = connection.contentLengthLong
            return connection.getInputStream().use { stream ->
                if (size !in 0..Int.MAX_VALUE.toLong()) return stream.readAllBytes()
                val bytes = ByteArray(size.toInt())
                check(stream.readNBytes(bytes, 0, bytes.size) == bytes.size) { "short read: $path" }
                bytes
            }
        }

        /** Calls [line] with the bounds of every line of [bytes],
         *  line ends (LF or CRLF) excluded. */
        inline fun forEachLine(bytes: ByteArray, line: (Int, Int) -> Unit) {
            val lf = '\n'.code.toByte()
            val cr = '\r'.code.toByte()
            var from = 0
            while (from < bytes.size) {
                var next = from
                while (next < bytes.size && bytes[next] != lf) next++
                line(from, if (next > from && bytes[next - 1] == cr) next - 1 else next)
                from = next + 1
            }
        }

        /** Start of each label of [host]: the host itself, then
         *  every parent domain, longest first. */
        inline fun forEachParent(host: ByteArray, visit: (Int) -> Unit) {
            var from = 0
            while (true) {
                visit(from)
                while (from < host.size && host[from] != '.'.code.toByte()) from++
                if (from == host.size) return
                from++
            }
        }
    }
}
