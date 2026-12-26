package io.github.cs1o.kaiki.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.cs1o.kaiki.net.Event
import io.github.cs1o.kaiki.net.Reason

class Entry(val time: Long, val uid: Int, val name: String, val ok: Boolean, val reason: Reason, val detail: String, val count: Int)

/**
 * Das Protokoll. Neues sammelt sich im Arbeitsspeicher und wird gebündelt geschrieben, damit nicht jede
 * Verbindung den Speicher weckt.
 */
class Journal(c: Context, private val prefs: Prefs) {
    private class Line(var time: Long, val uid: Int, val name: String, val ok: Boolean, val reason: Reason, val detail: String, var count: Int)
    private val db = object : SQLiteOpenHelper(c, "protokoll.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) {
            d.execSQL("CREATE TABLE log(id INTEGER PRIMARY KEY, t INTEGER, uid INTEGER, name TEXT, ok INTEGER, reason TEXT, detail TEXT, n INTEGER)")
            d.execSQL("CREATE INDEX log_t ON log(t)")
            d.execSQL("CREATE INDEX log_uid ON log(uid, t)")
        }
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) = Unit
    }
    private val fresh = LinkedHashMap<String, Line>()
    private var cleaned = 0L
    /** Zählt seit dem Start des Schutzes. */
    @Volatile var asked = 0L; private set
    @Volatile var stopped = 0L; private set

    fun add(e: Event) {
        asked++
        if (!e.verdict.allow) stopped++
        if (prefs.keepLog == 0) return
        val now = System.currentTimeMillis()
        val full = synchronized(fresh) {
            val k = "${e.uid}/${e.name}/${e.verdict.reason}/${e.verdict.allow}"
            val l = fresh[k]
            // Dieselbe Anfrage kurz hintereinander wird eine Zeile mit Zähler
            if (l != null && now - l.time < 60_000) { l.count++; l.time = now }
            else fresh[if (l == null) k else "$k/$now"] = Line(now, e.uid, e.name, e.verdict.allow, e.verdict.reason, e.verdict.detail, 1)
            fresh.size >= 300
        }
        if (full) flush()
    }

    @Synchronized fun flush() {
        val lines = synchronized(fresh) { fresh.values.toList().also { fresh.clear() } }
        val now = System.currentTimeMillis()
        if (lines.isEmpty() && now - cleaned < DAY) return
        val d = db.writableDatabase
        d.beginTransactionNonExclusive()
        try {
            for (l in lines) d.insert("log", null, ContentValues(7).apply { put("t", l.time); put("uid", l.uid); put("name", l.name); put("ok", l.ok); put("reason", l.reason.name); put("detail", l.detail); put("n", l.count) })
            if (now - cleaned >= DAY) { d.delete("log", "t < ?", arrayOf((now - maxOf(1, prefs.keepLog) * DAY).toString())); cleaned = now }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }

    /** Neueste zuerst, von [from] bis vor [to]. [uid] -2 heißt alle Apps. */
    fun entries(uid: Int = ALL, blockedOnly: Boolean = false, search: String = "", limit: Int = 300, from: Long = 0, to: Long = Long.MAX_VALUE): List<Entry> {
        flush()
        val where = ArrayList<String>()
        val args = ArrayList<String>()
        if (uid != ALL) { where += "uid = ?"; args += "$uid" }
        if (from > 0) { where += "t >= ?"; args += "$from" }
        if (to < Long.MAX_VALUE) { where += "t < ?"; args += "$to" }
        if (blockedOnly) where += "ok = 0"
        if (search.isNotEmpty()) { where += "(name LIKE ? ESCAPE '\\' OR detail LIKE ? ESCAPE '\\')"; val s = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"; args += s; args += s }
        return db.readableDatabase.query("log", arrayOf("t", "uid", "name", "ok", "reason", "detail", "n"), where.joinToString(" AND ").ifEmpty { null }, args.toTypedArray(), null, null, "t DESC", "$limit").use(::read)
    }

    /** Je Domain eine Zeile mit dem letzten Stand, für die Seite einer App. */
    fun domains(uid: Int, limit: Int = 200): List<Entry> {
        flush()
        return db.readableDatabase.rawQuery("SELECT MAX(t), uid, name, ok, reason, detail, SUM(n) FROM log WHERE uid = ? GROUP BY name ORDER BY MAX(t) DESC LIMIT $limit", arrayOf("$uid")).use(::read)
    }

    /** Gesperrtes je App in den letzten 24 Stunden. */
    fun blockedByUid(): Map<Int, Int> {
        flush()
        return db.readableDatabase.rawQuery("SELECT uid, SUM(n) FROM log WHERE ok = 0 AND t > ? GROUP BY uid", arrayOf("${System.currentTimeMillis() - DAY}")).use { c -> buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1)) } }
    }
    /** Alle und gesperrte Anfragen in einem Zeitraum. */
    fun count(from: Long, to: Long = Long.MAX_VALUE): Pair<Int, Int> {
        flush()
        return db.readableDatabase.rawQuery("SELECT SUM(n), SUM(CASE WHEN ok = 0 THEN n ELSE 0 END) FROM log WHERE t >= ? AND t < ?", arrayOf("$from", "$to")).use { c -> if (c.moveToNext()) c.getInt(0) to c.getInt(1) else 0 to 0 }
    }

    /** Wann die älteste Anfrage war, oder null. */
    fun oldest(): Long? {
        flush()
        return db.readableDatabase.rawQuery("SELECT MIN(t) FROM log", null).use { c -> if (c.moveToNext() && !c.isNull(0)) c.getLong(0) else null }
    }

    @Synchronized fun clear(uid: Int = ALL) {
        synchronized(fresh) { if (uid == ALL) fresh.clear() else fresh.values.removeIf { it.uid == uid } }
        db.writableDatabase.delete("log", if (uid == ALL) null else "uid = $uid", null)
    }

    private fun read(c: android.database.Cursor) = buildList {
        while (c.moveToNext()) add(Entry(c.getLong(0), c.getInt(1), c.getString(2), c.getInt(3) != 0, Reason.entries.firstOrNull { it.name == c.getString(4) } ?: Reason.ALLOWED, c.getString(5).orEmpty(), c.getInt(6)))
    }

    companion object { const val ALL = -2; const val DAY = 86_400_000L }
}
