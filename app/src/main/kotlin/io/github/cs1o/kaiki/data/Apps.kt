package io.github.cs1o.kaiki.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Process
import android.util.LruCache

/** Ob eine App ins Netz darf. REVOKED gibt es zum Beispiel bei GrapheneOS, dort lässt sich das Recht entziehen. */
enum class NetRight { YES, REVOKED, NEVER }

/** [net] sagt, ob Android der App das Netz erlaubt, unabhängig von den Regeln hier. */
class AppInfo(val pkg: String, val uid: Int, val system: Boolean, val launchable: Boolean, val net: NetRight, name: () -> String) {
    /** Namen zu lesen dauert bei hunderten Apps, deshalb erst bei Bedarf. */
    val label: String by lazy(name)
    /** Teile von Android ohne eigenes Symbol. */
    val hidden get() = system && !launchable
}

/** Alle installierten Apps. */
class Apps(private val c: Context) {
    private class Loaded(val list: List<AppInfo>) { val sorted by lazy { list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }) } }
    @Volatile private var loaded: Loaded? = null
    private val icons = LruCache<String, Drawable>(200)

    val all: List<AppInfo> get() = (loaded ?: load()).list
    /** Nach Namen sortiert. Nicht im Hauptthread aufrufen. */
    val sorted: List<AppInfo> get() = (loaded ?: load()).sorted

    @Synchronized private fun load(): Loaded = loaded ?: read().also { loaded = it }

    /**
     * Liest neu ein und meldet, ob sich etwas geändert hat. Android sagt nämlich nicht Bescheid, wenn jemand einer App
     * die Netzwerk-Berechtigung nimmt. Deshalb beim Öffnen der Bildschirme aufrufen, aber nicht im Hauptthread.
     */
    fun refresh(): Boolean {
        // Schon gelesene Namen übernehmen, sonst dauert der Aufbau der Liste jedes Mal Sekunden
        val now = read(loaded?.list?.associateBy { it.pkg }.orEmpty())
        fun marks(l: Loaded) = l.list.map { "${it.pkg}/${it.uid}/${it.net}/${it.launchable}" }.toSet()
        synchronized(this) {
            val old = loaded
            if (old != null && marks(old) == marks(now)) return false
            loaded = now
        }
        return true
    }

    /** Nur der Testlauf stellt das um: Im Emulator lässt sich das Netzrecht selbst nicht entziehen. */
    internal var permission = Manifest.permission.INTERNET

    private fun read(known: Map<String, AppInfo> = emptyMap()): Loaded {
        val pm = c.packageManager
        // Auf Fernsehern stehen Apps in einer eigenen Liste
        val launch = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER).flatMapTo(HashSet()) { k -> pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(k), 0).map { it.activityInfo.packageName } }
        val list = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS).mapNotNull { info ->
            val a = info.applicationInfo ?: return@mapNotNull null
            if (a.packageName == c.packageName) return@mapNotNull null
            val at = info.requestedPermissions?.indexOf(permission) ?: -1
            val net = when {
                at < 0 -> NetRight.NEVER
                info.requestedPermissionsFlags!![at] and PackageInfo.REQUESTED_PERMISSION_GRANTED == 0 -> NetRight.REVOKED
                // Zweite Quelle zur Sicherheit, falls ein System die Angabe oben beschönigt
                pm.checkPermission(permission, a.packageName) != PackageManager.PERMISSION_GRANTED -> NetRight.REVOKED
                else -> NetRight.YES
            }
            // Reine Aussehens-Pakete ohne eigenen Code sind keine Apps und füllen nur die Liste
            if (net == NetRight.NEVER && a.flags and ApplicationInfo.FLAG_HAS_CODE == 0) return@mapNotNull null
            Triple(info, a, net)
        }
        // Teilen sich Apps eine Kennung, teilen sie sich auch das Netzrecht
        val online = list.filter { it.third == NetRight.YES }.mapTo(HashSet()) { it.second.uid }
        return Loaded(list.map { (_, a, net) ->
            AppInfo(a.packageName, a.uid, a.flags and ApplicationInfo.FLAG_SYSTEM != 0, a.packageName in launch, if (a.uid in online) NetRight.YES else net) { known[a.packageName]?.label ?: a.loadLabel(pm).toString() }
        })
    }
    fun forget() { loaded = null }

    fun find(pkg: String) = all.firstOrNull { it.pkg == pkg }
    /** Mehrere Apps können sich eine Kennung teilen. Dann zählt für den Namen die mit Startsymbol. */
    fun byUid(uid: Int) = all.filter { it.uid == uid }.let { l -> l.firstOrNull { it.launchable } ?: l.firstOrNull() }
    fun name(uid: Int): String = byUid(uid)?.label ?: when (uid) {
        -1 -> "?"
        Process.myUid() -> c.getString(io.github.cs1o.kaiki.R.string.app_name)
        android.app.usage.NetworkStats.Bucket.UID_REMOVED -> io.github.cs1o.kaiki.Languages.of(c).getString(io.github.cs1o.kaiki.R.string.data_removed)
        android.app.usage.NetworkStats.Bucket.UID_TETHERING -> io.github.cs1o.kaiki.Languages.of(c).getString(io.github.cs1o.kaiki.R.string.data_tether)
        else -> if (uid in 0 until Process.FIRST_APPLICATION_UID) "Android" else c.packageManager.getNameForUid(uid) ?: "UID $uid"
    }
    fun icon(pkg: String): Drawable = icons[pkg] ?: (try { c.packageManager.getApplicationIcon(pkg) } catch (_: PackageManager.NameNotFoundException) { c.packageManager.defaultActivityIcon }).also { icons.put(pkg, it) }

    companion object {
        /**
         * Apps, die Geräte in der Nähe suchen und dafür das WLAN pur brauchen. Sie gehen ab Werk am VPN vorbei,
         * zu Hause wie unterwegs.
         */
        val DIRECT = listOf(
            "org.localsend.localsend_app", "org.kde.kdeconnect_tp", "com.warpinator", "slowscript.warpinator", "com.genymobile.scrcpy",
            "com.google.android.projection.gearhead", "eu.siacs.warp",
            // Fernseher: Empfang von Google Cast und die Fernbedienung im Handy
            "com.google.android.apps.mediashell", "com.google.android.tv.remote.service",
        )
    }
}
