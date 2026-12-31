package io.github.cs1o.kaiki.data

import android.content.Context
import io.github.cs1o.kaiki.net.BlockList
import io.github.cs1o.kaiki.net.Https
import io.github.cs1o.kaiki.net.Lists
import io.github.cs1o.kaiki.net.Sources
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.zip.GZIPInputStream

/** Lädt Sperrlisten direkt von ihrer Quelle und wandelt sie auf dem Handy um. */
class ListStore(private val c: Context, private val store: Store, private val fetch: (URL, Map<String, String>) -> Https.Reply) {
    private val dir = File(c.filesDir, "listen").apply { mkdirs() }
    private val opened = HashMap<String, Pair<Long, BlockList>>()
    @Volatile var working: Set<String> = emptySet(); private set
    var progress: () -> Unit = {}

    private fun file(id: String) = File(dir, "$id.liste")

    /** Alle eingeschalteten Listen, die schon geladen sind. */
    @Synchronized fun active(): List<BlockList> {
        val on = store.lists.filter { it.on }
        opened.keys.retainAll(on.map { it.id }.toSet())
        return on.mapNotNull { e ->
            val f = file(e.id)
            val stamp = f.lastModified()
            opened[e.id]?.takeIf { it.first == stamp }?.second ?: BlockList.open(f, e.id, e.name)?.also { opened[e.id] = stamp to it }
        }
    }

    private var counted: Pair<String, Int>? = null
    /** Verschiedene Domains auf allen eingeschalteten Listen. Rechnet nur neu, wenn sich eine Liste geändert hat. */
    @Synchronized fun total(): Int {
        val now = store.lists.filter { it.on }.joinToString { "${it.id}/${file(it.id).lastModified()}" }
        counted?.let { if (it.first == now) return it.second }
        return Lists.union(active()).also { counted = now to it }
    }

    fun missing() = store.lists.filter { it.on && !file(it.id).exists() }
    fun delete(id: String) { file(id).delete(); store.removeList(id) }

    /** Lädt eine Liste. Ergebnis: ob sich etwas geändert hat. Nicht im Hauptthread aufrufen. */
    fun load(id: String, force: Boolean = false): Boolean {
        val e = store.lists.firstOrNull { it.id == id } ?: return false
        synchronized(this) { if (id in working) return false; working = working + id }
        progress()
        try {
            var problem: Exception? = null
            // Fällt eine Quelle aus, kommt die nächste dran. Gemeldet wird der Fehler der ersten, sie ist die wichtigste
            for (url in Sources.of(e.url)) try { return load(e, url, force) } catch (x: Exception) { problem = problem ?: x }
            store.setList(e.copy(error = problem!!.message ?: problem.javaClass.simpleName), true)
            return false
        } finally {
            synchronized(this) { working = working - id }
            progress()
        }
    }

    private fun load(e: ListEntry, url: String, force: Boolean): Boolean {
        val headers = HashMap<String, String>()
        headers["Accept-Encoding"] = "gzip"
        // Unverändertes wird gar nicht erst übertragen
        if (!force && e.stamp.isNotEmpty() && file(e.id).exists()) headers["If-None-Match"] = e.stamp
        fetch(URL(url), headers).use { r ->
            if (r.code == 304) { store.setList(e.copy(updated = System.currentTimeMillis(), error = ""), true); return false }
            if (r.code != 200) throw IOException("HTTP ${r.code}")
            // Manche Server schicken statt der Liste eine Hinweisseite
            if ("html" in r["Content-Type"].lowercase()) throw IOException("HTML")
            val raw = if (r["Content-Encoding"] == "gzip") GZIPInputStream(r.body, 65536) else r.body
            val got = Lists.parse(Limited(raw))
            if (got.block.isEmpty()) throw IOException("leer")
            BlockList.save(file(e.id), got.block, got.allow)
            store.setList(e.copy(size = got.block.size, updated = System.currentTimeMillis(), stamp = r["ETag"], error = ""), true)
            return true
        }
    }

    fun loadAll(onlyMissing: Boolean): Boolean {
        var any = false
        for (e in if (onlyMissing) missing() else store.lists.filter { it.on }) if (load(e.id)) any = true
        if (any) store.changed()
        return any
    }

    /** Schützt vor einer Adresse, die endlos Daten liefert. */
    private class Limited(private val s: java.io.InputStream) : java.io.FilterInputStream(s) {
        private var left = 200L * 1024 * 1024
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) throw IOException("zu groß")
            return s.read(b, off, len).also { if (it > 0) left -= it }
        }
    }
}
