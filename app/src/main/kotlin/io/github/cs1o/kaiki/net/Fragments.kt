package io.github.cs1o.kaiki.net

/**
 * Setzt zerteilte IPv4-Pakete wieder zusammen. Das kommt selten vor, etwa bei sehr großen UDP-Nachrichten,
 * aber nur am ganzen Paket ist zu erkennen, zu welcher Verbindung es gehört.
 */
class Fragments {
    private class Part(val at: Long) { val data = ByteArray(65535); var have = 0; var total = -1; var head: ByteArray? = null }
    private val open = LinkedHashMap<String, Part>()

    /** Liefert das ganze Paket mit [Engine.ROOM] Byte Platz davor und dahinter, sobald alle Teile da sind. */
    fun add(p: Packet, now: Long): ByteArray? {
        val key = "${p.buf.u32(p.srcAt)}/${p.buf.u32(p.dstAt)}/${p.buf.u16(p.off + 4)}/${p.proto}"
        open.values.removeIf { now - it.at > 10_000 }
        if (open.size > 16) open.remove(open.keys.first())
        val part = open.getOrPut(key) { Part(now) }
        val flags = p.buf.u16(p.off + 6)
        val from = (flags and 0x1fff) * 8
        val n = p.end - p.l4
        if (from + n > 65000) { open.remove(key); return null }
        p.buf.copyInto(part.data, from, p.l4, p.end)
        part.have += n
        if (from == 0) part.head = p.buf.copyOfRange(p.off, p.l4)
        if (flags and 0x2000 == 0) part.total = from + n
        val head = part.head
        if (head == null || part.total < 0 || part.have < part.total) return null
        open.remove(key)
        val b = ByteArray(2 * Engine.ROOM + head.size + part.total)
        head.copyInto(b, Engine.ROOM)
        part.data.copyInto(b, Engine.ROOM + head.size, 0, part.total)
        finish(b, Engine.ROOM, head.size, head.size + part.total, 0)
        return b
    }

    companion object {
        private fun finish(b: ByteArray, o: Int, head: Int, len: Int, frag: Int) {
            b.put16(o + 2, len); b.put16(o + 6, frag); b.put16(o + 10, 0)
            b.put16(o + 10, Packet.sum(b, o, head).inv() and 0xffff)
        }

        /** Zerteilt ein Paket, das nicht in den Tunnel passt. */
        fun split(p: Packet, mtu: Int, room: Int): List<ByteArray> {
            val head = p.l4 - p.off
            val step = (mtu - head) and 7.inv()
            val size = p.end - p.l4
            return (0 until size step step).map { at ->
                val n = minOf(step, size - at)
                val b = ByteArray(2 * room + head + n)
                p.buf.copyInto(b, room, p.off, p.l4)
                p.buf.copyInto(b, room + head, p.l4 + at, p.l4 + at + n)
                finish(b, room, head, head + n, (at / 8) or if (at + n < size) 0x2000 else 0)
                b
            }
        }
    }
}
