package io.github.cs1o.kaiki.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

interface NetHost {
    /** Noch nicht verbundener Socket am VPN vorbei. */
    fun socket(): Socket
    /**
     * Auflösung über den DNS des gerade benutzten Netzes, unverschlüsselt. Nur für den Namen des DNS-Servers selbst, wenn
     * von ihm keine Adresse bekannt ist: Irgendwo muss es anfangen.
     */
    fun resolve(name: String): List<InetAddress>
}

/**
 * Fragt den eingestellten Server verschlüsselt, nie im Klartext. Gibt es einen Ersatz, springt der ein, sobald der
 * Hauptserver scheitert oder zu lange schweigt. Fällt der Hauptserver ganz aus, geht es eine Minute lang gleich zum Ersatz.
 */
class Upstream(plan: DnsPlan, private val net: NetHost, private val pool: ExecutorService, private val timer: ScheduledExecutorService) {
    private val main = Asker(plan.main, plan.main.way(plan.way), net, pool, timer)
    private val backup = plan.backup?.let { Asker(it, it.way(plan.backupWay), net, pool, timer) }
    @Volatile private var fails = 0
    @Volatile private var badUntil = 0L
    /** Zuletzt hat der Ersatzserver geantwortet. */
    @Volatile var onBackup = false; private set
    private val last get() = if (onBackup && backup != null) backup else main
    /** Für die Anzeige: worüber zuletzt eine Antwort kam. */
    val via get() = last.via
    val lastMillis get() = last.lastMillis

    fun query(message: ByteArray, done: (ByteArray?) -> Unit) = pool.execute {
        val b = backup
        if (b == null) main.ask(message, done)
        else if (millis() < badUntil) b.ask(message) { r -> if (r != null) { onBackup = true; done(r) } else pool.execute { main.ask(message) { if (it != null) onBackup = false; done(it) } } }
        else race(b, message, done)
    }

    private fun race(b: Asker, message: ByteArray, done: (ByteArray?) -> Unit) {
        val answered = AtomicBoolean()
        val started = AtomicBoolean()
        val left = AtomicInteger(2)
        fun end(r: ByteArray?, second: Boolean) {
            if (r != null) { if (answered.compareAndSet(false, true)) { onBackup = second; done(r) } }
            else if (left.decrementAndGet() == 0 && answered.compareAndSet(false, true)) done(null)
        }
        fun second() {
            if (answered.get() || !started.compareAndSet(false, true)) return
            if (++fails >= 3) badUntil = millis() + 60_000
            pool.execute { b.ask(message) { end(it, true) } }
        }
        val wait = timer.schedule(::second, PATIENCE, TimeUnit.MILLISECONDS)
        main.ask(message) { r ->
            wait.cancel(false)
            if (r != null) { fails = 0; badUntil = 0 } else second()
            end(r, false)
        }
    }

    /** Nach einem Netzwechsel sind alte Verbindungen tot. */
    fun reset() { fails = 0; badUntil = 0; main.reset(); backup?.reset() }

    private fun millis() = System.nanoTime() / 1_000_000

    companion object {
        /** So lange darf der Hauptserver überlegen, bis der Ersatz mitgefragt wird. */
        private const val PATIENCE = 2000L
    }
}

/**
 * Spricht mit einem Server. Eine offene Verbindung wird für alle Anfragen benutzt und nach kurzer Ruhe geschlossen.
 * Klappt bei [Way.AUTO] der Weg über Port 853 nicht, etwa im Hotel, geht es über HTTPS weiter.
 */
private class Asker(private val server: DnsServer, private val way: Way, private val net: NetHost, private val pool: ExecutorService, private val timer: ScheduledExecutorService) {
    private val factory: SSLSocketFactory = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory
    private val url = server.doh?.let { URL(it) }
    private val dot = Spot(server.host, server.port, server.addresses)
    private val doh = url?.let { Spot(it.host, if (it.port > 0) it.port else 443, if (it.host == server.host) server.addresses else emptyList()) }
    @Volatile private var dotBadUntil = 0L
    /** Der Server spricht kein HTTP/2. */
    @Volatile private var old = false
    @Volatile var via = ""; private set
    @Volatile var lastMillis = 0; private set

    /** Ein Ziel und die gerade offene Verbindung dorthin. */
    private class Spot(val host: String, val port: Int, @Volatile var order: List<String>) { var line: Line? = null }

    fun ask(message: ByteArray, done: (ByteArray?) -> Unit) =
        ask(message, if (way == Way.DOT || (way == Way.AUTO && System.nanoTime() / 1_000_000 >= dotBadUntil)) 0 else 2, done)

    /** Schritt 0: DoT, 1: DoT mit frischer Verbindung, 2: DoH, 3: DoH mit frischer Verbindung. */
    private fun ask(message: ByteArray, step: Int, done: (ByteArray?) -> Unit) {
        val start = System.nanoTime()
        fun good(name: String, r: ByteArray) { via = name; lastMillis = ((System.nanoTime() - start) / 1_000_000).toInt(); done(r) }
        if (step > 3 || (step == 2 && (doh == null || way == Way.DOT))) return done(null)
        if (step >= 2 && old) return (try { http1(message) } catch (_: Exception) { null }).let { if (it == null) done(null) else good("DoH", it) }
        val spot = if (step < 2) dot else doh!!
        val fresh = step % 2 == 1
        val l = try { line(spot, fresh) } catch (_: Exception) { null }
        if (l != null) return l.ask(message) { r -> if (r != null) good(if (step < 2) "DoT" else "DoH", r) else pool.execute { ask(message, step + 1, done) } }
        if (step >= 2 && old) return ask(message, step, done)
        if (step < 2 && way == Way.AUTO) dotBadUntil = System.nanoTime() / 1_000_000 + 60_000
        ask(message, if (step < 2) 2 else 4, done)
    }

    /** Für Server, die nur HTTP/1.1 können. */
    private fun http1(message: ByteArray): ByteArray? {
        val spot = doh!!
        val https = Https(net::socket) { spot.order.map { InetAddress.getByName(it) }.ifEmpty { net.resolve(spot.host) } }
        return https.send(url!!, "POST", mapOf("Content-Type" to "application/dns-message", "Accept" to "application/dns-message"), message).use { r ->
            if (r.code != 200) null else r.body.readBytes().takeIf { it.size >= 12 }?.also { it.put16(0, message.u16(0)) }
        }
    }

    /** Nach einem Netzwechsel sind alte Verbindungen tot. */
    fun reset() {
        dotBadUntil = 0
        for (s in listOfNotNull(dot, doh)) synchronized(s) { s.line.also { s.line = null } }?.close()
    }

    /** Die offene Verbindung oder eine neue. Bei mehreren Adressen der Reihe nach, die erste gute steht künftig vorn. */
    private fun line(spot: Spot, fresh: Boolean): Line = synchronized(spot) {
        spot.line?.takeIf { !fresh && it.open }?.let { return it }
        spot.line?.close()
        spot.line = null
        val order = spot.order
        val targets = order.map { InetAddress.getByName(it) }.ifEmpty { net.resolve(spot.host) }
        var problem: Exception? = null
        for ((i, t) in targets.withIndex()) {
            try {
                val l = connect(spot, t)
                if (i > 0 && order.isNotEmpty()) spot.order = order.drop(i) + order.take(i)
                spot.line = l
                return l
            } catch (e: Exception) { problem = e; if (old) break }
        }
        throw problem ?: java.io.IOException("kein Server")
    }

    private fun connect(spot: Spot, to: InetAddress): Line {
        val raw = net.socket()
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(to, spot.port), 2500)
            raw.soTimeout = 4000
            val tls = factory.createSocket(raw, spot.host, spot.port, true) as SSLSocket
            tls.sslParameters = tls.sslParameters.apply {
                // Prüft, dass das Zertifikat wirklich zum Namen des Servers gehört
                endpointIdentificationAlgorithm = "HTTPS"
                if (spot === doh) applicationProtocols = arrayOf("h2", "http/1.1")
            }
            tls.startHandshake()
            if (spot !== doh) return DotLine(tls, timer)
            if (tls.applicationProtocol != "h2") { old = true; throw java.io.IOException("nur HTTP/1.1") }
            return H2Line(tls, timer, if (spot.port == 443) spot.host else "${spot.host}:${spot.port}", url!!.file.ifEmpty { "/" })
        } catch (e: Exception) { raw.close(); throw e }
    }
}
