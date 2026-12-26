package io.github.cs1o.kaiki.net

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Kleiner HTTPS-Abruf. Androids eigener fragt vorher den DNS des Netzes unverschlüsselt nach der Adresse. Hier kommt die
 * Adresse von [resolve], also vom verschlüsselten DNS.
 */
class Https(private val socket: () -> Socket, private val resolve: (String) -> List<InetAddress>) {
    class Reply(val code: Int, private val headers: Map<String, String>, val body: InputStream, private val end: () -> Unit) : AutoCloseable {
        operator fun get(name: String) = headers[name.lowercase()].orEmpty()
        override fun close() = end()
    }

    /** Folgt Weiterleitungen, aber nur zu anderen https-Adressen. */
    fun get(start: URL, headers: Map<String, String> = emptyMap()): Reply {
        var url = start
        repeat(6) {
            val r = send(url, "GET", headers, null)
            if (r.code !in listOf(301, 302, 303, 307, 308)) return r
            r.close()
            url = URL(url, r["Location"].ifEmpty { throw IOException("Weiterleitung ohne Ziel") })
        }
        throw IOException("zu viele Weiterleitungen")
    }

    fun send(url: URL, method: String, headers: Map<String, String>, content: ByteArray?): Reply {
        if (url.protocol != "https") throw IOException("nur https")
        val s = connect(url.host, if (url.port > 0) url.port else 443)
        try {
            val path = url.file.ifEmpty { "/" }
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: ${url.host}${if (url.port > 0 && url.port != 443) ":${url.port}" else ""}\r\nConnection: close\r\nUser-Agent: Kaiki\r\n")
            for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
            if (content != null) head.append("Content-Length: ${content.size}\r\n")
            head.append("\r\n")
            s.outputStream.write(head.toString().toByteArray(Charsets.ISO_8859_1) + (content ?: ByteArray(0)))
            s.outputStream.flush()
            val input = BufferedInputStream(s.inputStream, 32768)
            val code = line(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("keine HTTP-Antwort")
            val got = HashMap<String, String>()
            while (true) { val l = line(input); if (l.isEmpty()) break; if (got.size > 200) throw IOException("zu viele Kopfzeilen"); got[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim() }
            val body = when {
                code == 204 || code == 304 -> Fixed(input, 0)
                got["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> Chunked(input)
                got["content-length"] != null -> Fixed(input, got["content-length"]!!.toLongOrNull() ?: throw IOException("Länge"))
                else -> input
            }
            return Reply(code, got, body) { s.close() }
        } catch (e: Exception) { s.close(); throw e }
    }

    private fun connect(host: String, port: Int): SSLSocket {
        var problem: Exception? = null
        for (a in resolve(host).filter { !it.isAnyLocalAddress }) {
            val raw = socket()
            try {
                raw.connect(InetSocketAddress(a, port), 10_000)
                raw.soTimeout = 30_000
                val tls = FACTORY.createSocket(raw, host, port, true) as SSLSocket
                // Prüft, dass das Zertifikat wirklich zum Namen gehört
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                return tls
            } catch (e: Exception) { raw.close(); problem = e }
        }
        throw problem ?: IOException("$host nicht gefunden")
    }

    private companion object {
        val FACTORY: SSLSocketFactory by lazy { SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory }

        fun line(i: InputStream): String {
            val b = StringBuilder()
            while (true) {
                val c = i.read()
                if (c < 0) throw IOException("Verbindung zu früh beendet")
                if (c == '\n'.code) return b.toString().trimEnd('\r')
                if (b.length > 16384) throw IOException("Zeile zu lang")
                b.append(c.toChar())
            }
        }
    }

    /** Liest genau die angekündigte Menge. Bricht die Verbindung vorher ab, ist das ein Fehler und keine kürzere Datei. */
    private class Fixed(private val i: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = i.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("Verbindung zu früh beendet")
            left -= n
            return n
        }
    }

    private class Chunked(private val i: InputStream) : InputStream() {
        private var left = 0L
        private var done = false
        private var first = true
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) return -1
            if (left == 0L) {
                if (!first) line(i)
                first = false
                left = line(i).substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("Blockgröße")
                if (left == 0L) { done = true; return -1 }
            }
            val n = i.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("Verbindung zu früh beendet")
            left -= n
            return n
        }
    }
}
