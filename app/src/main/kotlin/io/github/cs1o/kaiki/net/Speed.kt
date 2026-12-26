package io.github.cs1o.kaiki.net

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Misst, welcher DNS-Server am schnellsten antwortet. Der Verbindungsaufbau zählt nicht mit, denn im Betrieb bleibt
 * die Verbindung offen. Gezählt wird der mittlere Wert mehrerer Fragen nach bekannten Namen, die jeder Server kennt.
 */
class Speed {
    /** Millisekunden, oder null, wenn der Server nicht antwortet. */
    class Result(val millis: Int?, val via: String)

    @Volatile var results: Map<String, Result> = emptyMap(); private set
    /** Zeitpunkt der letzten vollständigen Messung. */
    @Volatile var at = 0L; private set
    @Volatile var running = false; private set
    @Volatile var total = 0; private set

    /** Die schnellsten Server. Mehrere, wenn sie gleich schnell sind. */
    fun best(): Set<String> {
        val ok = results.filterValues { it.millis != null }
        val min = ok.values.minOfOrNull { it.millis!! } ?: return emptySet()
        return ok.filterValues { it.millis == min }.keys
    }
    fun clear() { if (!running) { results = emptyMap(); at = 0 } }

    /** Kehrt sofort zurück. [changed] kommt nach jedem Server und am Ende, aus einem anderen Faden. */
    fun start(servers: List<DnsServer>, net: NetHost, changed: () -> Unit) {
        synchronized(this) { if (running) return; running = true }
        results = emptyMap()
        total = servers.size
        val pool = Executors.newCachedThreadPool { Thread(it, "messung") }
        val timer = Executors.newScheduledThreadPool(1) { Thread(it, "messung-takt") }
        // Wenige zugleich, sonst bremsen sie sich gegenseitig aus
        val lanes = Executors.newFixedThreadPool(3) { Thread(it, "messung-reihe") }
        val done = ConcurrentHashMap<String, Result>()
        val jobs = servers.map { s ->
            lanes.submit {
                val up = Upstream(DnsPlan(s), net, pool, timer)
                try { done[s.id] = one(up) } catch (_: Exception) { done[s.id] = Result(null, "") } finally { up.reset() }
                results = HashMap(done)
                changed()
            }
        }
        Thread({
            for (j in jobs) try { j.get(60, TimeUnit.SECONDS) } catch (_: Exception) { }
            lanes.shutdownNow(); pool.shutdownNow(); timer.shutdownNow()
            at = System.currentTimeMillis()
            running = false
            changed()
        }, "messung-ende").start()
    }

    private fun one(up: Upstream): Result {
        val times = ArrayList<Int>()
        // Die erste Frage baut nur die Verbindung auf, die zweite macht dem Server die Namen warm
        for ((i, name) in (listOf(NAMES[0]) + NAMES + NAMES + NAMES).withIndex()) {
            val f = CompletableFuture<ByteArray?>()
            up.query(Dns.query(name, Dns.A)) { f.complete(it) }
            f.get(12, TimeUnit.SECONDS) ?: return Result(null, "")
            if (i > NAMES.size) times += up.lastMillis
        }
        return Result(times.sorted()[times.size / 2], up.via)
    }

    companion object { private val NAMES = listOf("www.google.com", "www.wikipedia.org", "www.mozilla.org") }
}
