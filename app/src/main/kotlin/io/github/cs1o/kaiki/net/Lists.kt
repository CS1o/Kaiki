package io.github.cs1o.kaiki.net

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel

/**
 * Eine Sperrliste als sortierte 64-Bit-Kurzwerte in einer Datei. Die Datei wird nur eingeblendet,
 * nicht geladen: Android hält davon im Speicher, was wirklich gebraucht wird.
 */
class BlockList(val id: String, val name: String, private val block: LongBuffer, private val allow: LongArray) {
    val size get() = block.limit()

    fun at(i: Int) = block.get(i)

    private fun has(x: Long): Boolean {
        var l = 0
        var r = block.limit() - 1
        // Die Werte sind gleichmäßig verteilt, deshalb trifft eine Schätzung der Stelle schneller als stures Halbieren
        var lo = Long.MIN_VALUE
        var hi = Long.MAX_VALUE
        var guess = true
        while (l <= r) {
            val m = if (guess && r - l > 16) {
                val span = hi.toDouble() - lo.toDouble()
                (l + ((x.toDouble() - lo.toDouble()) / span * (r - l)).toInt()).coerceIn(l, r)
            } else (l + r) ushr 1
            guess = !guess || r - l > 4096
            val v = block.get(m)
            if (v < x) { l = m + 1; lo = v } else if (v > x) { r = m - 1; hi = v } else return true
        }
        return false
    }

    /** Prüft den Namen und alle Bereiche darüber: a.b.c, b.c, c. */
    fun blocks(domain: String): Boolean {
        var at = 0
        var hit = false
        while (true) {
            val h = Lists.hash(domain, at)
            if (allow.isNotEmpty() && allow.binarySearch(h) >= 0) return false
            if (!hit && has(h)) hit = true
            at = domain.indexOf('.', at) + 1
            if (at == 0) return hit
        }
    }

    companion object {
        private const val MAGIC = 0x5046_4c53_3031L
        fun open(file: File, id: String, name: String): BlockList? = try {
            RandomAccessFile(file, "r").use { f ->
                val m = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())
                val all = m.asLongBuffer()
                val n = all.get(1).toInt()
                val a = all.get(2).toInt()
                if (all.get(0) != MAGIC || all.limit() != 3 + n + a) null
                else {
                    val allow = LongArray(a) { all.get(3 + n + it) }
                    all.position(3).limit(3 + n)
                    BlockList(id, name, all.slice(), allow)
                }
            }
        } catch (_: Exception) { null }

        fun save(file: File, block: LongArray, allow: LongArray) {
            val tmp = File(file.path + ".neu")
            RandomAccessFile(tmp, "rw").use { f ->
                f.setLength(0)
                val bb = ByteBuffer.allocate(65536)
                fun put(v: Long) { if (!bb.hasRemaining()) { bb.flip(); f.channel.write(bb); bb.clear() }; bb.putLong(v) }
                put(MAGIC); put(block.size.toLong()); put(allow.size.toLong())
                block.forEach { put(it) }
                allow.forEach { put(it) }
                bb.flip(); f.channel.write(bb)
            }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}

object Lists {
    /** Kurzwert des Namens ab [from]. Kollisionen sind bei 64 Bit praktisch ausgeschlossen. */
    fun hash(s: String, from: Int = 0): Long {
        var x = -3750763034362895579L
        for (i in s.length - 1 downTo from) x = (x xor s[i].code.toLong()) * 1099511628211L
        x = (x xor (x ushr 32)) * -7046029254386353131L
        return x xor (x ushr 29)
    }

    /** Wie viele verschiedene Namen die Listen zusammen enthalten. Was auf mehreren steht, zählt einmal. */
    fun union(lists: List<BlockList>): Int {
        if (lists.size < 2) return lists.sumOf { it.size }
        val at = IntArray(lists.size)
        var n = 0
        while (true) {
            var min = Long.MAX_VALUE
            var any = false
            for (i in lists.indices) if (at[i] < lists[i].size) { any = true; val v = lists[i].at(at[i]); if (v < min) min = v }
            if (!any) return n
            for (i in lists.indices) if (at[i] < lists[i].size && lists[i].at(at[i]) == min) at[i]++
            n++
        }
    }

    class Parsed(val block: LongArray, val allow: LongArray, val skipped: Int)

    /** Versteht Domain-Listen, Hosts-Dateien und einfache AdBlock-Regeln. */
    fun parse(input: InputStream): Parsed {
        var block = LongArray(65536)
        var n = 0
        val allow = HashSet<Long>()
        var skipped = 0
        input.bufferedReader().forEachLine { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line[0] == '#' || line[0] == '!' || line[0] == '[') return@forEachLine
            val exception = line.startsWith("@@")
            for (d in domains(if (exception) line.substring(2) else line) ?: run { skipped++; return@forEachLine }) {
                if (exception) allow += hash(d)
                else {
                    if (n == block.size) block = block.copyOf(n * 2)
                    block[n++] = hash(d)
                }
            }
        }
        block.sort(0, n)
        var k = 0
        for (i in 0 until n) if (i == 0 || block[i] != block[i - 1]) block[k++] = block[i]
        return Parsed(block.copyOf(k), allow.toLongArray().also { it.sort() }, skipped)
    }

    private fun domains(line: String): List<String>? {
        if (line.startsWith("||")) {
            val end = line.indexOf('^')
            if (end < 0) return null
            // Regeln mit Pfad oder Zusätzen kann ein DNS-Filter nicht umsetzen, „important“ und Ähnliches schon
            val rest = line.substring(end + 1)
            if (rest.isNotEmpty() && rest != "\$important" && rest != "\$all" && rest != "\$third-party") return null
            return clean(line.substring(2, end))?.let { listOf(it) }
        }
        if (line[0] == '/' || line.contains("##") || line.contains("\$")) return null
        val parts = line.substringBefore('#').trim().split(' ', '\t').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts.size == 1) return clean(parts[0])?.let { listOf(it) }
        // Hosts-Datei: vorne eine Adresse, dahinter Namen
        if (Cidr.literal(parts[0]) == null) return null
        return parts.drop(1).mapNotNull { clean(it) }.filter { it != "localhost" && it != "localhost.localdomain" && it != "broadcasthost" && it != "local" && !it.startsWith("ip6-") }
    }

    fun clean(raw: String): String? {
        val d = raw.lowercase().removePrefix("*.").trim('.')
        if (d.isEmpty() || d.length > 253 || Cidr.literal(d) != null) return null
        for (c in d) if (c !in 'a'..'z' && c !in '0'..'9' && c != '.' && c != '-' && c != '_') return null
        return d
    }
}
