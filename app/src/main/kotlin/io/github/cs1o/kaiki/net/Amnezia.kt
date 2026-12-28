package io.github.cs1o.kaiki.net

import java.util.Base64

/**
 * AmneziaWG: WireGuard mit verändertem Aussehen, für Netze, die WireGuard an festen Merkmalen erkennen und sperren.
 * Eigene Umsetzung nach der öffentlichen Beschreibung (github.com/amnezia-vpn/amneziawg-go), Stand 3.1.
 * Die Verschlüsselung selbst bleibt gleich. Verändert werden Kennzahlen, Längen und was vor dem Handshake kommt.
 */
class Amnezia private constructor(
    private val junk: Int, private val junkSize: IntRange,
    /** Zufallsbytes vor Anruf, Antwort, Cookie und Daten. */
    private val pad: IntArray,
    /** Kennzahlen dafür. Ohne Verschleierung wären es 1, 2, 3 und 4. */
    private val heads: Array<LongRange>,
    private val signature: List<Template>,
    /** Damit wird auch der Kopf jedes Pakets unkenntlich. */
    private val key: ByteArray?,
    private val trailers: Boolean,
    private val fill: IntRange,
) {
    private class Template(val parts: List<Pair<Char, ByteArray>>)

    val dataPad get() = pad[DATA]

    /** Was vor jedem Anruf hinausgeht: nachgemachte Pakete anderer Dienste und reiner Müll. */
    fun decoys(): List<ByteArray> = signature.map(::print) + List(junk) { randomBytes(pick(junkSize)) }

    private fun print(t: Template): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for ((kind, b) in t.parts) out.write(when (kind) {
            'b' -> b
            'r' -> randomBytes(b.size)
            'c' -> ByteArray(b.size) { LETTERS[randomInt().mod(LETTERS.length)].code.toByte() }
            'd' -> ByteArray(b.size) { ('0'.code + randomInt().mod(10)).toByte() }
            else -> ByteArray(4).also { it.put32(0, System.currentTimeMillis() / 1000) }
        })
        return out.toByteArray()
    }

    fun head(kind: Int): Int = heads[kind].let { r -> (r.first + (randomInt().toLong() and 0xffffffffL) % (r.last - r.first + 1)).toInt() }

    /** Verpackt einen fertigen Anruf oder eine Antwort. */
    fun wrap(kind: Int, m: ByteArray): ByteArray {
        val at = pad[kind]
        val tail = if (trailers) randomInt().mod(maxOf(1, WINDOW - at - m.size)) else 0
        val b = randomBytes(at + m.size + tail)
        m.copyInto(b, at)
        key?.let { mask(ChaCha.stream(it, b, m.size), b, at) }
        return b
    }

    /** Dasselbe für ein Datenpaket, das ab [dataPad] in [b] liegt. Verschlüsselt ist es schon, es fehlen nur Vorspann und Kopf. */
    fun dress(b: ByteArray) {
        val at = pad[DATA]
        if (at == 0) return
        randomBytes(at).copyInto(b)
        key?.let { mask(ChaCha.stream(it, b, 16), b, at) }
    }

    /** So viele Nullen kommen zusätzlich in ein Datenpaket mit [len] Byte Inhalt, -1 heißt wie bei WireGuard üblich. */
    fun extra(len: Int, mtu: Int): Int {
        val most = if (fill.last > 0) pick(fill) else if (trailers) randomInt().mod(maxOf(1, WINDOW - 32 - pad[DATA] - len)) else return -1
        return most.coerceAtMost(mtu - len).coerceAtLeast(0)
    }

    /**
     * Erkennt, was in [b] steckt, und macht den Kopf wieder lesbar. Ergebnis: Art und Beginn der Nachricht als Art * 65536 + Beginn,
     * oder -1, wenn es nichts für uns ist.
     */
    fun unwrap(b: ByteArray, n: Int): Int {
        val stream = key?.let { if (n < 12) return -1 else ChaCha.stream(it, b, 64) }
        for (kind in CALL..DATA) {
            val at = pad[kind]
            val need = at + SIZES[kind]
            if (if (kind == DATA || trailers) n < need else n != need) continue
            var h = b.le32(at)
            if (stream != null) h = h xor stream.le32(0)
            if ((h.toLong() and 0xffffffffL) !in heads[kind]) continue
            if (stream != null) if (kind == DATA) mask(stream, b, at, 16) else mask(ChaCha.stream(key!!, b, SIZES[kind]), b, at)
            return kind * 65536 + at
        }
        return -1
    }

    private fun mask(stream: ByteArray, b: ByteArray, at: Int, n: Int = stream.size) { for (i in 0 until n) b[at + i] = (b[at + i].toInt() xor stream[i].toInt()).toByte() }

    companion object {
        const val CALL = 0
        const val ANSWER = 1
        const val COOKIE = 2
        const val DATA = 3
        /** Längen der Nachrichten, bei Daten die kleinste. */
        val SIZES = intArrayOf(148, 92, 64, 32)
        /** Mit angehängtem Müll werden Pakete höchstens so groß. */
        private const val WINDOW = 500
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        private val NAMES = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "headerprotectionkey", "randomtrailers", "contentpaddingaddition")

        private fun pick(r: IntRange) = r.first + randomInt().mod(r.last - r.first + 1)

        /** Gehört diese Zeile des Profils zu AmneziaWG? */
        fun knows(name: String) = name in NAMES

        /** Liest die Angaben aus [v]. Ohne Verschleierung kommt null zurück, dann ist es ein gewöhnliches WireGuard-Profil. */
        fun parse(v: Map<String, String>): Amnezia? {
            fun bad(name: String): Nothing = throw WgConfig.Problem(0, name.replaceFirstChar { it.uppercase() })
            fun number(name: String, max: Int): Int = v[name]?.takeIf { it.isNotEmpty() }?.let { s -> s.toIntOrNull()?.takeIf { it in 0..max } ?: bad(name) } ?: 0
            fun range(name: String, normal: LongRange): LongRange {
                val s = v[name]?.takeIf { it.isNotEmpty() && it != "0" && it != "(off)" } ?: return normal
                val a = s.substringBefore('-').trim().toLongOrNull() ?: bad(name)
                val b = s.substringAfter('-', s).trim().toLongOrNull() ?: bad(name)
                if (a < 0 || b < a || b > 0xffffffffL) bad(name)
                return a..b
            }
            val heads = Array(4) { range("h${it + 1}", (it + 1L)..(it + 1L)) }
            for (i in 0..3) for (j in 0 until i) if (heads[i].first <= heads[j].last && heads[j].first <= heads[i].last) bad("h${i + 1}")
            val pad = IntArray(4) { number("s${it + 1}", 1100) }
            val key = v["headerprotectionkey"]?.takeIf { it.isNotEmpty() }?.let { s ->
                try { Base64.getDecoder().decode(s) } catch (_: IllegalArgumentException) { null }?.takeIf { it.size == 32 } ?: bad("headerProtectionKey")
            }?.takeIf { k -> k.any { it != 0.toByte() } }
            // Der Vorspann ist zugleich der Startwert für den Schutz des Kopfes, er muss also reichen
            if (key != null) pad.indexOfFirst { it < 12 }.let { if (it >= 0) bad("s${it + 1}") }
            val junk = number("jc", 128)
            val least = number("jmin", 1280)
            val most = number("jmax", 1280)
            if (junk > 0 && most < least) bad("jmax")
            val trailers = v["randomtrailers"].orEmpty().lowercase() in listOf("true", "on", "yes", "1")
            val signature = (1..5).mapNotNull { i -> v["i$i"]?.takeIf { it.isNotEmpty() }?.let { template(it) ?: bad("i$i") } }
            val fill = range("contentpaddingaddition", 0L..0L).let { it.first.coerceAtMost(1280).toInt()..it.last.coerceAtMost(1280).toInt() }
            val plain = junk == 0 && pad.all { it == 0 } && heads.withIndex().all { (i, r) -> r == (i + 1L)..(i + 1L) } && signature.isEmpty() && !trailers && fill.last == 0
            return if (plain) null else Amnezia(junk, least..maxOf(least, most), pad, heads, signature, key, trailers, fill)
        }

        /** Baupläne wie `<b 0xc0ff><r 16><t>`. */
        private fun template(s: String): Template? {
            val parts = ArrayList<Pair<Char, ByteArray>>()
            var at = 0
            while (true) {
                val from = s.indexOf('<', at).takeIf { it >= 0 } ?: break
                val to = s.indexOf('>', from).takeIf { it >= 0 } ?: return null
                val w = s.substring(from + 1, to).trim().split(Regex("\\s+"))
                val arg = w.getOrElse(1) { "" }
                fun room() = arg.toIntOrNull()?.takeIf { it in 0..1500 }?.let { ByteArray(it) }
                parts += when (w[0]) {
                    "b" -> 'b' to (hex(arg.removePrefix("0x")) ?: return null)
                    "r" -> 'r' to (room() ?: return null)
                    "rc" -> 'c' to (room() ?: return null)
                    "rd" -> 'd' to (room() ?: return null)
                    "t", "c" -> 't' to ByteArray(4)
                    else -> return null
                }
                at = to + 1
            }
            return if (parts.isEmpty() || parts.sumOf { it.second.size } > 1500) null else Template(parts)
        }

        private fun hex(s: String): ByteArray? = if (s.isEmpty() || s.length % 2 != 0 || s.any { it.digitToIntOrNull(16) == null }) null else ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
