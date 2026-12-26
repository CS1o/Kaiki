package io.github.cs1o.kaiki.net

import java.net.InetAddress

const val TCP = 6
const val UDP = 17
const val ICMP = 1
const val ICMP6 = 58

/** Adressbereich, zum Beispiel 192.168.178.0/24. */
class Cidr(val address: InetAddress, val prefix: Int) {
    val bytes: ByteArray = address.address
    val v6 get() = bytes.size == 16

    fun contains(b: ByteArray, off: Int = 0, size: Int = b.size): Boolean {
        if (size != bytes.size) return false
        val full = prefix / 8
        for (i in 0 until full) if (b[off + i] != bytes[i]) return false
        val rest = prefix and 7
        if (rest == 0) return true
        val mask = (0xff shl (8 - rest)) and 0xff
        return (b[off + full].toInt() and mask) == (bytes[full].toInt() and mask)
    }
    fun contains(other: Cidr) = other.prefix >= prefix && contains(other.bytes)
    fun overlaps(other: Cidr) = contains(other) || other.contains(this)

    /** Die Netzadresse, also ohne die Stellen hinter dem Präfix. */
    fun network(): Cidr {
        val b = bytes.copyOf()
        for (i in b.indices) {
            val keep = (prefix - i * 8).coerceIn(0, 8)
            b[i] = (b[i].toInt() and ((0xff shl (8 - keep)) and 0xff)).toByte()
        }
        return Cidr(InetAddress.getByAddress(b), prefix)
    }

    /** Heimnetze liegen in diesen Bereichen. */
    fun isPrivate() = PRIVATE.any { it.contains(this) }

    override fun toString() = "${address.hostAddress!!.substringBefore('%')}/$prefix"
    override fun equals(other: Any?) = other is Cidr && other.prefix == prefix && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode() * 31 + prefix

    companion object {
        /** Nimmt nur Zahlenadressen an, damit nie eine Namensauflösung passiert. */
        fun parse(text: String): Cidr? {
            val t = text.trim()
            val host = t.substringBefore('/')
            val a = literal(host) ?: return null
            val max = a.address.size * 8
            val p = if ('/' in t) t.substringAfter('/').toIntOrNull() ?: return null else max
            return if (p in 0..max) Cidr(a, p) else null
        }
        fun literal(host: String): InetAddress? {
            val h = host.trim().removePrefix("[").removeSuffix("]")
            val v4 = Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(h) && h.split('.').all { it.toInt() < 256 }
            val v6 = ':' in h && h.all { it in "0123456789abcdefABCDEF:." }
            if (!v4 && !v6) return null
            return try { InetAddress.getByName(h) } catch (_: Exception) { null }
        }
        val PRIVATE = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7").map { parse(it)!! }
        /** Was auch im Vollbetrieb nie umgeleitet wird: Heimnetz-Bereiche, Rundrufe und Gruppenadressen. */
        val LOCAL4 = listOf("0.0.0.0/8", "10.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/3").map { parse(it)!! }

        /** Der ganze IPv4-Raum ohne [holes], als möglichst wenige Bereiche. */
        fun allExcept(holes: List<Cidr>): List<Cidr> {
            val out = ArrayList<Cidr>()
            fun walk(c: Cidr) {
                if (holes.any { it.contains(c) }) return
                if (holes.none { c.contains(it) }) { out += c; return }
                val p = c.prefix + 1
                walk(Cidr(c.address, p))
                val b = c.bytes.copyOf()
                b[c.prefix / 8] = (b[c.prefix / 8].toInt() or (0x80 ushr (c.prefix and 7))).toByte()
                walk(Cidr(InetAddress.getByAddress(b), p))
            }
            walk(parse("0.0.0.0/0")!!)
            return out
        }
    }
}

/** Schlüssel einer Verbindung. Für die Suche wird ein Objekt wiederverwendet, damit kein Müll entsteht. */
class FlowKey(var a: Long = 0, var b: Long = 0, var c: Long = 0, var d: Long = 0, var ports: Int = 0, var proto: Int = 0) {
    override fun hashCode(): Int {
        var h = a * -7046029254386353131L + b
        h = h * -7046029254386353131L + c
        h = h * -7046029254386353131L + d
        h = (h xor ports.toLong()) * -7046029254386353131L + proto
        return (h xor (h ushr 32)).toInt()
    }
    override fun equals(other: Any?) = other is FlowKey && other.a == a && other.b == b && other.c == c && other.d == d && other.ports == ports && other.proto == proto
    fun copy() = FlowKey(a, b, c, d, ports, proto)
}

/** Sicht auf ein IP-Paket in einem Puffer. */
class Packet {
    var buf = EMPTY
    var off = 0
    var len = 0
    var v6 = false
    var proto = 0
    /** Beginn von TCP, UDP oder ICMP, absolut im Puffer. */
    var l4 = 0
    var srcPort = 0
    var dstPort = 0
    var fragment = false

    val addrSize get() = if (v6) 16 else 4
    val srcAt get() = off + if (v6) 8 else 12
    val dstAt get() = srcAt + addrSize
    val end get() = off + len
    fun src() = buf.copyOfRange(srcAt, srcAt + addrSize)
    fun dst() = buf.copyOfRange(dstAt, dstAt + addrSize)

    fun parse(b: ByteArray, o: Int, n: Int): Boolean {
        buf = b; off = o; len = n; srcPort = 0; dstPort = 0; fragment = false
        if (n < 20) return false
        when (b.u8(o) shr 4) {
            4 -> {
                v6 = false
                val head = (b.u8(o) and 15) * 4
                val total = b.u16(o + 2)
                if (head < 20 || total < head || total > n) return false
                len = total
                proto = b.u8(o + 9)
                l4 = o + head
                val frag = b.u16(o + 6)
                fragment = frag and 0x3fff != 0
                if (frag and 0x1fff != 0) return true
            }
            6 -> {
                if (n < 40) return false
                v6 = true
                val total = 40 + b.u16(o + 4)
                if (total > n) return false
                len = total
                var next = b.u8(o + 6)
                var at = o + 40
                while (next == 0 || next == 43 || next == 60 || next == 44) {
                    if (at + 8 > end) return false
                    if (next == 44) { fragment = true; if (b.u16(at + 2) and 0xfff8 != 0) { proto = b.u8(at); l4 = at + 8; return true } }
                    val size = if (next == 44) 8 else 8 + b.u8(at + 1) * 8
                    next = b.u8(at)
                    at += size
                }
                proto = next
                l4 = at
            }
            else -> return false
        }
        when (proto) {
            TCP -> { if (l4 + 20 > end) return false; srcPort = b.u16(l4); dstPort = b.u16(l4 + 2) }
            UDP -> { if (l4 + 8 > end) return false; srcPort = b.u16(l4); dstPort = b.u16(l4 + 2) }
            ICMP, ICMP6 -> {
                if (l4 + 8 > end) return false
                // Anfrage und Antwort eines Pings teilen sich die Kennung
                val t = b.u8(l4)
                if (t == 8 || t == 0 || t == 128 || t == 129) { srcPort = b.u16(l4 + 4); dstPort = srcPort }
            }
        }
        return true
    }

    /** [reverse] liefert den Schlüssel der Gegenrichtung. */
    fun key(k: FlowKey, reverse: Boolean = false): FlowKey {
        val s = if (reverse) dstAt else srcAt
        val d = if (reverse) srcAt else dstAt
        if (v6) { k.a = be64(s); k.b = be64(s + 8); k.c = be64(d); k.d = be64(d + 8) }
        else { k.a = buf.u32(s); k.b = 0; k.c = buf.u32(d); k.d = 0 }
        k.ports = if (reverse) (dstPort shl 16) or srcPort else (srcPort shl 16) or dstPort
        k.proto = proto
        return k
    }
    private fun be64(o: Int) = (buf.u32(o) shl 32) or buf.u32(o + 4)

    val tcpFlags get() = buf.u8(l4 + 13)

    /** Tauscht Absender oder Ziel aus und zieht die Prüfsummen nach. */
    fun rewrite(at: Int, addr: ByteArray) {
        var delta = 0
        for (i in addr.indices step 2) {
            val now = addr.u16(i)
            delta += (buf.u16(at + i).inv() and 0xffff) + now
            buf.put16(at + i, now)
        }
        if (!v6) buf.put16(off + 10, adjust(buf.u16(off + 10), delta))
        if (fragment && buf.u8(off) shr 4 == 4 && buf.u16(off + 6) and 0x1fff != 0) return
        when (proto) {
            TCP -> buf.put16(l4 + 16, adjust(buf.u16(l4 + 16), delta))
            UDP -> if (buf.u16(l4 + 6) != 0) buf.put16(l4 + 6, adjust(buf.u16(l4 + 6), delta).let { if (it == 0) 0xffff else it })
            ICMP6 -> buf.put16(l4 + 2, adjust(buf.u16(l4 + 2), delta))
        }
    }

    /**
     * Fehlermeldungen (etwa „Paket zu groß“) tragen den Anfang des auslösenden Pakets in sich.
     * Darin muss die Adresse ebenfalls getauscht werden. Bei IPv4 gleichen sich die Prüfsummen von selbst aus.
     */
    fun rewriteInner(from: ByteArray, to: ByteArray) {
        if (v6 || proto != ICMP || l4 + 28 > end) return
        val t = buf.u8(l4)
        if (t != 3 && t != 11 && t != 12) return
        val at = l4 + 8
        for (i in 0..3) if (buf[at + 12 + i] != from[i]) return
        var delta = 0
        for (i in 0..2 step 2) { val now = to.u16(i); delta += (buf.u16(at + 12 + i).inv() and 0xffff) + now; buf.put16(at + 12 + i, now) }
        buf.put16(at + 10, adjust(buf.u16(at + 10), delta))
    }

    /** Begrenzt die Segmentgröße beim Verbindungsaufbau, damit nichts zerteilt werden muss. */
    fun clampMss(max: Int) {
        if (proto != TCP || tcpFlags and SYN == 0) return
        val stop = minOf(end, l4 + (buf.u8(l4 + 12) shr 4) * 4)
        var o = l4 + 20
        while (o < stop) {
            when (buf.u8(o)) {
                0 -> return
                1 -> o++
                else -> {
                    if (o + 1 >= stop) return
                    val size = buf.u8(o + 1)
                    if (size < 2) return
                    if (buf.u8(o) == 2 && size == 4 && o + 4 <= stop) {
                        val old = buf.u16(o + 2)
                        if (old > max) {
                            // Liegt das Feld auf einer ungeraden Stelle, tauschen in der Summe die Bytes die Plätze
                            val odd = (o + 2 - l4) and 1 == 1
                            fun w(v: Int) = if (odd) ((v and 255) shl 8) or (v shr 8) else v
                            buf.put16(o + 2, max)
                            buf.put16(l4 + 16, adjust(buf.u16(l4 + 16), (w(old).inv() and 0xffff) + w(max)))
                        }
                        return
                    }
                    o += size
                }
            }
        }
    }

    companion object {
        const val FIN = 1
        const val SYN = 2
        const val RST = 4
        const val PSH = 8
        const val ACK = 16

        fun fold(sum: Int): Int { var s = sum; while (s ushr 16 != 0) s = (s and 0xffff) + (s ushr 16); return s }
        private fun adjust(check: Int, delta: Int) = fold((check.inv() and 0xffff) + delta).inv() and 0xffff
        fun sum(b: ByteArray, o: Int, n: Int, start: Int = 0): Int {
            var s = start
            var i = o
            val e = o + (n and 1.inv())
            while (i < e) { s += ((b[i].toInt() and 255) shl 8) or (b[i + 1].toInt() and 255); i += 2 }
            if (n and 1 == 1) s += (b[e].toInt() and 255) shl 8
            return fold(s)
        }

        /** Schreibt einen IP-Kopf vor [size] Byte Inhalt. Ergebnis: Länge des Kopfs. */
        fun header(b: ByteArray, o: Int, src: ByteArray, dst: ByteArray, proto: Int, size: Int): Int {
            if (src.size == 4) {
                b[o] = 0x45; b[o + 1] = 0
                b.put16(o + 2, 20 + size); b.put32(o + 4, 0x00004000L)
                b[o + 8] = 64; b[o + 9] = proto.toByte(); b.put16(o + 10, 0)
                src.copyInto(b, o + 12); dst.copyInto(b, o + 16)
                b.put16(o + 10, sum(b, o, 20).inv() and 0xffff)
                return 20
            }
            b.put32(o, 0x60000000L); b.put16(o + 4, size); b[o + 6] = proto.toByte(); b[o + 7] = 64
            src.copyInto(b, o + 8); dst.copyInto(b, o + 24)
            return 40
        }
        /** Prüfsumme über Inhalt und Adressen, das Feld selbst muss vorher 0 sein. */
        fun checksum(b: ByteArray, l4: Int, size: Int, src: ByteArray, dst: ByteArray, proto: Int): Int {
            val pseudo = sum(src, 0, src.size) + sum(dst, 0, dst.size) + proto + size
            return sum(b, l4, size, pseudo).inv() and 0xffff
        }

        fun udp(src: ByteArray, sport: Int, dst: ByteArray, dport: Int, data: ByteArray, off: Int = 0, n: Int = data.size, room: Int = 0): ByteArray {
            val head = if (src.size == 4) 20 else 40
            val b = ByteArray(room + head + 8 + n)
            header(b, room, src, dst, UDP, 8 + n)
            val l4 = room + head
            b.put16(l4, sport); b.put16(l4 + 2, dport); b.put16(l4 + 4, 8 + n)
            data.copyInto(b, l4 + 8, off, off + n)
            b.put16(l4 + 6, checksum(b, l4, 8 + n, src, dst, UDP).let { if (it == 0) 0xffff else it })
            return b
        }

        /** Sofortige Absage an die App, damit sie nicht auf eine Zeitüberschreitung wartet. */
        fun refuse(p: Packet): ByteArray? {
            if (p.proto == TCP) {
                if (p.tcpFlags and RST != 0) return null
                val head = if (p.v6) 40 else 20
                val b = ByteArray(head + 20)
                val s = p.dst(); val d = p.src()
                header(b, 0, s, d, TCP, 20)
                val data = p.end - p.l4 - (p.buf.u8(p.l4 + 12) shr 4) * 4
                val next = p.buf.u32(p.l4 + 4) + data + (if (p.tcpFlags and SYN != 0) 1 else 0) + (if (p.tcpFlags and FIN != 0) 1 else 0)
                b.put16(head, p.dstPort); b.put16(head + 2, p.srcPort)
                b.put32(head + 4, if (p.tcpFlags and ACK != 0) p.buf.u32(p.l4 + 8) else 0)
                b.put32(head + 8, next and 0xffffffffL)
                b[head + 12] = 0x50; b[head + 13] = (RST or ACK).toByte()
                b.put16(head + 16, checksum(b, head, 20, s, d, TCP))
                return b
            }
            if (p.proto != UDP && p.proto != ICMP && p.proto != ICMP6) return null
            if ((p.proto == ICMP && p.buf.u8(p.l4) != 8) || (p.proto == ICMP6 && p.buf.u8(p.l4) != 128)) return null
            val keep = minOf(p.len, if (p.v6) 1200 else 548)
            val head = if (p.v6) 40 else 20
            val b = ByteArray(head + 8 + keep)
            val s = p.dst(); val d = p.src()
            header(b, 0, s, d, if (p.v6) ICMP6 else ICMP, 8 + keep)
            // Port nicht erreichbar bei UDP, sonst vom Verwalter gesperrt
            if (p.v6) { b[head] = 1; b[head + 1] = if (p.proto == UDP) 4 else 1 } else { b[head] = 3; b[head + 1] = if (p.proto == UDP) 3 else 13 }
            p.buf.copyInto(b, head + 8, p.off, p.off + keep)
            b.put16(head + 2, if (p.v6) checksum(b, head, 8 + keep, s, d, ICMP6) else sum(b, head, 8 + keep).inv() and 0xffff)
            return b
        }
    }
}
