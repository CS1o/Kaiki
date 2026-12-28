package io.github.cs1o.kaiki.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Process

/** Was eine App in einem Zeitraum übertragen hat, in Byte. */
class Traffic(val uid: Int, var down: Long, var up: Long) { val total get() = down + up }

/**
 * Datenverbrauch je App. Android zählt ihn ohnehin mit, auch für Verkehr, der nicht durch Kaiki läuft. Deshalb kostet
 * das keinen Akku. Lesen darf ihn nur, wem der Nutzer in Android den Zugriff auf Nutzungsdaten gibt.
 */
class Usage(private val c: Context) {
    private val stats get() = c.getSystemService(NetworkStatsManager::class.java)

    val allowed: Boolean get() = when (c.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)) {
        AppOpsManager.MODE_ALLOWED -> true
        AppOpsManager.MODE_DEFAULT -> c.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else -> false
    }

    /** Am Netzwerkkabel gibt Android keine Zahlen je App heraus. */
    val cable: Boolean get() = c.getSystemService(ConnectivityManager::class.java).let { m -> m.allNetworks.any { m.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true } }

    /** Alle Apps mit Verkehr von [from] bis [to]. Nicht im Hauptthread aufrufen. */
    fun all(from: Long, to: Long, net: Net): List<Traffic> {
        val sums = HashMap<Int, Traffic>()
        each(net) { read(stats.querySummary(it, null, from, minOf(to, System.currentTimeMillis())), sums) }
        return sums.values.filter { it.total > 0 }
    }

    fun app(uid: Int, from: Long, to: Long = System.currentTimeMillis()): Traffic {
        val sums = HashMap<Int, Traffic>()
        each(Net.ALL) { read(stats.queryDetailsForUid(it, null, from, to, uid), sums) }
        return sums[uid] ?: Traffic(uid, 0, 0)
    }

    private fun each(net: Net, run: (Int) -> Unit) { for (t in net.types) try { run(t) } catch (_: SecurityException) {} catch (_: RuntimeException) {} }

    private fun read(s: NetworkStats?, sums: HashMap<Int, Traffic>) {
        val b = NetworkStats.Bucket()
        s?.use { while (it.hasNextBucket()) { it.getNextBucket(b); sums.getOrPut(b.uid) { Traffic(b.uid, 0, 0) }.let { t -> t.down += b.rxBytes; t.up += b.txBytes } } }
    }
    private inline fun NetworkStats.use(run: (NetworkStats) -> Unit) = try { run(this) } finally { close() }

    @Suppress("DEPRECATION")
    enum class Net(internal val types: List<Int>) {
        ALL(listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)),
        WIFI(listOf(ConnectivityManager.TYPE_WIFI)),
        MOBILE(listOf(ConnectivityManager.TYPE_MOBILE)),
    }

    companion object {
        /** So weit zurück hebt Android die Zahlen je App ungefähr auf. */
        const val DAYS = 90
    }
}
