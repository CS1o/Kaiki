package io.github.cs1o.kaiki.net

/** Lesen und Bauen von DNS-Nachrichten, so viel wie Kaiki braucht. */
object Dns {
    /** Rückwärtssuche nach Adressen aus privaten Netzen. Sie verrät sonst dem DNS-Anbieter, wie es zu Hause aussieht. */
    fun privateReverse(name: String): Boolean {
        if (name.endsWith(".ip6.arpa")) return name.removeSuffix(".ip6.arpa").split('.').takeLast(2).reversed().joinToString("").let { it.startsWith("fc") || it.startsWith("fd") || it.startsWith("fe") }
        if (!name.endsWith(".in-addr.arpa")) return false
        val p = name.removeSuffix(".in-addr.arpa").split('.').reversed().map { it.toIntOrNull() ?: return false }
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p.getOrNull(1) == 168) || (p[0] == 172 && p.getOrNull(1) in 16..31) || (p[0] == 169 && p.getOrNull(1) == 254)
    }

    const val A = 1
    const val CNAME = 5
    const val SOA = 6
    const val AAAA = 28
    const val HTTPS = 65
    const val OPT = 41

    class Question(val name: String, val type: Int, val end: Int)

    fun question(m: ByteArray): Question? {
        if (m.size < 17 || m.u8(2) and 0x80 != 0 || m.u16(4) != 1) return null
        val sb = StringBuilder()
        val at = name(m, 12, sb)
        if (at < 0 || at + 4 > m.size) return null
        return Question(sb.toString(), m.u16(at), at + 4)
    }

    /** Liest einen Namen in Kleinbuchstaben ohne Punkt am Ende. Ergebnis: Stelle dahinter oder -1. */
    fun name(m: ByteArray, start: Int, out: StringBuilder?): Int {
        var at = start
        var after = -1
        var jumps = 0
        while (true) {
            if (at >= m.size) return -1
            val n = m.u8(at)
            if (n == 0) return if (after >= 0) after else at + 1
            if (n and 0xc0 == 0xc0) {
                if (at + 1 >= m.size || ++jumps > 20) return -1
                if (after < 0) after = at + 2
                at = ((n and 0x3f) shl 8) or m.u8(at + 1)
                continue
            }
            if (n > 63 || at + n >= m.size) return -1
            if (out != null) {
                if (out.length > 255) return -1
                if (out.isNotEmpty()) out.append('.')
                for (i in 1..n) { val c = m.u8(at + i); out.append(if (c in 65..90) (c + 32).toChar() else c.toChar()) }
            }
            at += n + 1
        }
    }

    class Answer(val rcode: Int, val ttl: Int, val addresses: List<ByteArray>, val aliases: List<String>)

    /** Geht alle Einträge durch: Adressen, Weiterleitungen und wie lange die Antwort gilt. */
    fun answer(m: ByteArray): Answer? {
        if (m.size < 12) return null
        var at = 12
        repeat(m.u16(4)) { at = name(m, at, null); if (at < 0) return null; at += 4 }
        var ttl = Int.MAX_VALUE
        var negative = -1
        val addresses = ArrayList<ByteArray>()
        val aliases = ArrayList<String>()
        val answers = m.u16(6)
        for (i in 0 until answers + m.u16(8)) {
            at = name(m, at, null)
            if (at < 0 || at + 10 > m.size) return null
            val type = m.u16(at)
            val life = m.u32(at + 4).coerceAtMost(86400).toInt()
            val size = m.u16(at + 8)
            val data = at + 10
            if (data + size > m.size) return null
            if (i < answers) {
                ttl = minOf(ttl, life)
                when (type) {
                    A -> if (size == 4) addresses += m.copyOfRange(data, data + 4)
                    AAAA -> if (size == 16) addresses += m.copyOfRange(data, data + 16)
                    CNAME -> { val sb = StringBuilder(); if (name(m, data, sb) >= 0) aliases += sb.toString() }
                    // Neuere Form der Weiterleitung: Priorität, dann Zielname. „.“ meint den Namen selbst
                    HTTPS, 64 -> if (size > 3) { val sb = StringBuilder(); if (name(m, data + 2, sb) >= 0 && sb.isNotEmpty()) aliases += sb.toString() }
                }
            } else if (type == SOA && size >= 20) negative = minOf(life.toLong(), m.u32(data + size - 4)).toInt()
            at = data + size
        }
        val rcode = m.u8(3) and 15
        val valid = if (addresses.isEmpty() && aliases.isEmpty() && (ttl == Int.MAX_VALUE)) (if (negative >= 0) negative.coerceAtMost(300) else if (rcode == 0 || rcode == 3) 30 else 0) else ttl
        return Answer(rcode, valid, addresses, aliases)
    }

    /** Kopie der Antwort mit anderer Kennung. Kein Eintrag gilt danach länger als [cap] Sekunden. */
    fun deliver(m: ByteArray, id: Int, age: Int, cap: Int): ByteArray {
        val b = m.copyOf()
        b.put16(0, id)
        var at = 12
        repeat(b.u16(4)) { at = name(b, at, null); if (at < 0) return b; at += 4 }
        repeat(b.u16(6) + b.u16(8) + b.u16(10)) {
            at = name(b, at, null)
            if (at < 0 || at + 10 > b.size) return b
            if (b.u16(at) != OPT) b.put32(at + 4, (b.u32(at + 4) - age).coerceIn(0, cap.toLong()))
            at += 10 + b.u16(at + 8)
        }
        return b
    }

    private fun reply(query: ByteArray, q: Question, rcode: Int, data: ByteArray?, ttl: Int): ByteArray {
        val extra = if (data == null) 0 else 12 + data.size
        val b = query.copyOf(q.end + extra)
        b[2] = ((query.u8(2) and 0x79) or 0x80).toByte()
        b[3] = (0x80 or rcode).toByte()
        b.put16(4, 1); b.put16(6, if (data == null) 0 else 1); b.put16(8, 0); b.put16(10, 0)
        if (data != null) {
            val o = q.end
            b.put16(o, 0xc00c); b.put16(o + 2, q.type); b.put16(o + 4, 1); b.put32(o + 6, ttl.toLong()); b.put16(o + 10, data.size)
            data.copyInto(b, o + 12)
        }
        return b
    }

    /** Sperrantwort: Die Adresse 0.0.0.0 führt ins Leere, die App gibt sofort auf. */
    fun blocked(query: ByteArray, q: Question): ByteArray = when (q.type) {
        A -> reply(query, q, 0, ByteArray(4), 0)
        AAAA -> reply(query, q, 0, ByteArray(16), 0)
        else -> reply(query, q, 0, null, 0)
    }
    fun missing(query: ByteArray, q: Question) = reply(query, q, 3, null, 0)
    fun failed(query: ByteArray, q: Question) = reply(query, q, 2, null, 0)

    fun query(name: String, type: Int, id: Int = randomInt() and 0xffff): ByteArray {
        val labels = name.trim('.').split('.')
        val b = ByteArray(12 + labels.sumOf { it.length + 1 } + 5)
        b.put16(0, id); b[2] = 1; b.put16(4, 1)
        var at = 12
        for (l in labels) { b[at++] = l.length.toByte(); for (c in l) b[at++] = c.code.toByte() }
        at++
        b.put16(at, type); b.put16(at + 2, 1)
        return b
    }
}

/** Merkt sich Antworten im Arbeitsspeicher. */
class DnsCache(private val now: () -> Long, private val max: Int = 3000) {
    class Entry(val message: ByteArray, val at: Long, val ttl: Int, val info: Dns.Answer) {
        fun age(now: Long) = ((now - at) / 1000).toInt()
    }
    private val map = object : LinkedHashMap<String, Entry>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Entry>) = size > max
    }
    /** [stale] gibt auch Abgelaufenes heraus, falls gerade kein DNS-Server erreichbar ist. */
    @Synchronized fun get(key: String, stale: Boolean = false): Entry? {
        val e = map[key] ?: return null
        val age = e.age(now())
        return if (age < e.ttl || (stale && age < 86400)) e else null
    }
    @Synchronized fun put(key: String, m: ByteArray, info: Dns.Answer) {
        if (info.ttl > 0 && (info.rcode == 0 || info.rcode == 3)) map[key] = Entry(m, now(), info.ttl, info)
    }
    @Synchronized fun clear() = map.clear()
}
