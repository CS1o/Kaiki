package io.github.cs1o.kaiki.net

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

/**
 * Eine offene, verschlüsselte Verbindung zu einem DNS-Server für viele Anfragen gleichzeitig.
 * Ohne Anfragen schließt sie sich nach kurzer Zeit von selbst.
 */
abstract class Line(protected val s: SSLSocket, private val timer: ScheduledExecutorService) {
    protected class Wait(val id: Int, val done: (ByteArray?) -> Unit) { val body = ByteArrayOutputStream(512); @Volatile var sent = false }
    /** Offene Anfragen nach der Nummer, die sie auf dieser Verbindung haben. */
    protected val waiting = ConcurrentHashMap<Int, Wait>()
    protected val out = s.outputStream
    protected val input = DataInputStream(s.inputStream.buffered(8192))
    @Volatile var open = true; protected set

    protected fun start(name: String) = Thread(::read, name).apply { isDaemon = true; start() }

    /** Verschickt die Anfrage und liefert ihre Nummer. Läuft unter der Sperre von [out]. */
    protected abstract fun send(m: ByteArray, w: Wait): Int
    /** Liest eine Einheit. Wartet höchstens [IDLE]. */
    protected abstract fun next()

    fun ask(m: ByteArray, done: (ByteArray?) -> Unit) {
        val w = Wait(m.u16(0), done)
        val mine = try { synchronized(out) { if (!open) throw IOException("zu"); send(m, w) } } catch (_: Exception) {
            // Steht die Anfrage schon in der Liste, beantwortet sie genau der, der sie dort herausnimmt
            if (waiting.values.remove(w) || !w.sent) done(null)
            return close()
        }
        if (!open) { waiting.remove(mine)?.done?.invoke(null); return }
        timer.schedule({ waiting.remove(mine)?.let { it.done(null); close() } }, 4, TimeUnit.SECONDS)
    }

    /** Gibt eine Antwort mit der ursprünglichen Kennung zurück. */
    protected fun answer(w: Wait, m: ByteArray?) {
        if (m == null || m.size < 12 || m[2].toInt() and 0x80 == 0) return w.done(null)
        m.put16(0, w.id)
        w.done(m)
    }

    private fun read() {
        try {
            s.soTimeout = IDLE
            while (open) next()
        } catch (_: Exception) {}
        close()
    }

    fun close() {
        open = false
        try { s.close() } catch (_: Exception) {}
        for (k in waiting.keys) waiting.remove(k)?.done?.invoke(null)
    }

    companion object {
        /** So lange bleibt die Verbindung ohne Anfragen offen. Länger lohnt nicht, der Funk ist dann schon eingeschlafen. */
        const val IDLE = 15_000
    }
}

/** DNS über TLS: vor jeder Nachricht steht nur ihre Länge. */
class DotLine(s: SSLSocket, timer: ScheduledExecutorService) : Line(s, timer) {
    private var id = randomInt() and 0xffff
    init { start("dot-empfang") }

    override fun send(m: ByteArray, w: Wait): Int {
        do { id = (id + 1) and 0xffff } while (waiting.containsKey(id))
        val mine = id
        w.sent = true
        waiting[mine] = w
        val b = ByteArray(m.size + 2)
        b.put16(0, m.size)
        m.copyInto(b, 2)
        b.put16(2, mine)
        out.write(b); out.flush()
        return mine
    }

    override fun next() {
        val n = try { input.readUnsignedShort() } catch (e: java.net.SocketTimeoutException) { if (waiting.isEmpty()) throw e else return }
        val m = ByteArray(n)
        input.readFully(m)
        if (n >= 12) waiting.remove(m.u16(0))?.let { answer(it, m) }
    }
}

/**
 * DNS über HTTPS mit HTTP/2 (RFC 9113). Androids eigene HTTP-Klasse kann nur HTTP/1.1, und das nehmen Quad9 und andere
 * nicht mehr an. Hier steckt nur, was DNS braucht: kurze Anfragen, kurze Antworten, keine Kopfzeilen-Tabelle.
 */
class H2Line(s: SSLSocket, timer: ScheduledExecutorService, private val host: String, private val path: String) : Line(s, timer) {
    private var stream = -1
    /** Wie viel der Server noch annimmt, bevor er sich meldet. */
    private var window = 65535L
    private var eaten = 0

    init {
        val b = ByteArrayOutputStream()
        b.write("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray())
        // Keine Kopfzeilen-Tabelle, nichts unaufgefordert schicken
        frame(b, SETTINGS, 0, 0, byteArrayOf(0, 1, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0))
        out.write(b.toByteArray()); out.flush()
        start("doh-empfang")
    }

    override fun send(m: ByteArray, w: Wait): Int {
        stream += 2
        // Kennung 0, damit Zwischenspeicher beim Anbieter greifen
        val body = m.copyOf().also { it.put16(0, 0) }
        if (stream > 1_000_000 || window < body.size) throw IOException("verbraucht")
        window -= body.size
        w.sent = true
        waiting[stream] = w
        val h = ByteArrayOutputStream()
        h.write(0x83) // :method POST
        h.write(0x87) // :scheme https
        text(h, 1, host)
        text(h, 4, path)
        text(h, 19, TYPE) // accept
        text(h, 31, TYPE) // content-type
        text(h, 28, "${body.size}") // content-length
        val b = ByteArrayOutputStream()
        frame(b, HEADERS, END_HEADERS, stream, h.toByteArray())
        frame(b, DATA, END_STREAM, stream, body)
        out.write(b.toByteArray()); out.flush()
        return stream
    }

    /** Kopfzeile, deren Name in der festen Tabelle von HPACK steht, mit unkomprimiertem Wert. */
    private fun text(o: ByteArrayOutputStream, name: Int, value: String) {
        number(o, 0, 15, name)
        val v = value.toByteArray()
        number(o, 0, 127, v.size)
        o.write(v)
    }
    private fun number(o: ByteArrayOutputStream, bits: Int, max: Int, n: Int) {
        if (n < max) { o.write(bits or n); return }
        o.write(bits or max)
        var r = n - max
        while (r >= 128) { o.write(r % 128 + 128); r /= 128 }
        o.write(r)
    }

    private fun frame(o: ByteArrayOutputStream, type: Int, flags: Int, stream: Int, data: ByteArray) {
        val h = ByteArray(9)
        h[0] = (data.size shr 16).toByte(); h.put16(1, data.size); h[3] = type.toByte(); h[4] = flags.toByte(); h.put32(5, stream.toLong())
        o.write(h); o.write(data)
    }
    private fun reply(type: Int, flags: Int, data: ByteArray) = synchronized(out) { val b = ByteArrayOutputStream(); frame(b, type, flags, 0, data); out.write(b.toByteArray()); out.flush() }

    override fun next() {
        val a = try { input.readUnsignedByte() } catch (e: java.net.SocketTimeoutException) { if (waiting.isEmpty()) throw e else return }
        val size = (a shl 16) or input.readUnsignedShort()
        val type = input.readUnsignedByte()
        val flags = input.readUnsignedByte()
        val id = input.readInt() and 0x7fffffff
        if (size > 16384) throw IOException("zu groß")
        val d = ByteArray(size)
        input.readFully(d)
        val pad = if (flags and PADDED != 0 && (type == DATA || type == HEADERS)) d[0].toInt() and 0xff else -1
        val from = if (pad >= 0) 1 else 0
        val to = size - maxOf(pad, 0)
        if (to < from) throw IOException("kaputt")
        when (type) {
            DATA -> {
                waiting[id]?.body?.let { if (it.size() + to - from > 65535) throw IOException("zu groß") else it.write(d, from, to - from) }
                eaten += size
                if (eaten > 30_000) { reply(WINDOW_UPDATE, 0, ByteArray(4).also { it.put32(0, eaten.toLong()) }); eaten = 0 }
                if (flags and END_STREAM != 0) waiting.remove(id)?.let { answer(it, it.body.toByteArray()) }
            }
            HEADERS -> {
                val at = from + if (flags and PRIORITY != 0) 5 else 0
                // Die festen Nummern 9 bis 14 sind alle Statuswerte außer 200
                if ((at < to && (d[at].toInt() and 0xff) in 0x89..0x8e) || flags and END_STREAM != 0) waiting.remove(id)?.done?.invoke(null)
            }
            RST_STREAM -> waiting.remove(id)?.done?.invoke(null)
            SETTINGS -> if (flags and ACK == 0) reply(SETTINGS, ACK, ByteArray(0))
            PING -> if (flags and ACK == 0) reply(PING, ACK, d)
            WINDOW_UPDATE -> if (id == 0 && size == 4) synchronized(out) { window += d.u32(0) and 0x7fffffffL }
            GOAWAY -> {
                // Alles über der genannten Nummer hat der Server nicht mehr angenommen, darunter kommen noch Antworten
                open = false
                val last = d.u32(0) and 0x7fffffffL
                for (k in waiting.keys) if (k > last) waiting.remove(k)?.done?.invoke(null)
                while (waiting.isNotEmpty()) next()
            }
        }
    }

    private companion object {
        const val TYPE = "application/dns-message"
        const val DATA = 0; const val HEADERS = 1; const val RST_STREAM = 3; const val SETTINGS = 4; const val PING = 6; const val GOAWAY = 7; const val WINDOW_UPDATE = 8
        const val END_STREAM = 1; const val ACK = 1; const val END_HEADERS = 4; const val PADDED = 8; const val PRIORITY = 32
    }
}
