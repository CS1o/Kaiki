package io.github.cs1o.kaiki.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import io.github.cs1o.kaiki.data.HomePrint
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.Outside
import java.net.Inet4Address
import java.net.Inet6Address

/** Beobachtet, worüber das Handy wirklich verbunden ist. Es wird nichts abgefragt, Android meldet sich von selbst. */
class Net(context: Context, private val handler: Handler, private val changed: (Boolean) -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    @Volatile var network: Network? = null; private set
    @Volatile private var caps: NetworkCapabilities? = null
    @Volatile private var links: LinkProperties? = null
    private var shown = ""

    private val callback = object : ConnectivityManager.NetworkCallback() {
        // Beim Wechsel nicht warten: Bis dahin gälten noch die Regeln des alten Netzes. Android meldet alle drei Teile direkt nacheinander
        override fun onAvailable(n: Network) { if (n != network) { network = n; caps = null; links = null; hurry = true } }
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { network = n; caps = c; settle() }
        override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) { network = n; links = l; settle() }
        override fun onLost(n: Network) { if (n == network) { network = null; caps = null; links = null; hurry = true; now() } }
    }

    /** Netzwechsel kommen in mehreren kleinen Meldungen. Kurz sammeln, dann einmal reagieren. */
    private val report = Runnable {
        val now = "$network|${addresses()}|${isMobile()}|${captive()}|$usable|$metered|${links?.dnsServers}|${links?.privateDnsServerName}"
        if (now != shown) {
            val moved = now.substringBefore("|false|").substringBefore("|true|") != shown.substringBefore("|false|").substringBefore("|true|")
            shown = now
            changed(moved)
        }
    }
    private var hurry = false
    private fun settle() {
        // Ein neues Netz ist gerade vollständig bekannt: sofort, danach wieder gesammelt
        if (hurry && caps != null && links != null) { hurry = false; return now() }
        handler.removeCallbacks(report); handler.postDelayed(report, 250)
    }
    private fun now() { handler.removeCallbacks(report); report.run() }

    /**
     * Bewusst nicht das Standardnetz: Dem Betreiber eines VPNs meldet Android dort das eigene VPN.
     * Eine Anfrage schließt VPNs von sich aus aus und liefert so das echte Netz darunter.
     */
    fun start() = cm.registerBestMatchingNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback, handler)
    fun stop() { try { cm.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {}; handler.removeCallbacks(report) }

    private fun addresses() = links?.linkAddresses?.filter { !it.address.isLinkLocalAddress }?.map { it.address.hostAddress to it.prefixLength }?.sortedBy { it.first }.toString()
    /** Solange ein neues Netz noch unbekannt ist, gilt es als Mobilfunk. */
    fun isMobile() = if (caps == null) network != null else caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    private fun captive() = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
    /** Kostet dieses Netz Datenvolumen? Unbekannt zählt als ja. */
    val metered get() = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
    /** Geprüftes Netz mit Internet, also keine Anmeldeseite im Hotel. */
    val usable get() = network != null && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    fun isLocal() = caps?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true
    val hasV6 get() = links?.linkAddresses?.any { val a = it.address; a is Inet6Address && !a.isLinkLocalAddress && a.address[0].toInt() and 0xe0 == 0x20 } == true
    val hasV4 get() = links?.linkAddresses?.any { it.address is Inet4Address } == true || links?.linkAddresses.isNullOrEmpty()
    val linkMtu get() = links?.mtu?.takeIf { it > 0 } ?: 1500
    /** Fest eingetragenes „Privates DNS“ in Android umgeht jeden DNS-Filter. */
    val privateDns: String? get() = links?.privateDnsServerName

    /** Merkmale des jetzigen WLANs, null im Mobilfunk. */
    fun print(): HomePrint? {
        val l = links ?: return null
        if (!isLocal()) return null
        val ways = l.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }
        return HomePrint(
            ways.firstOrNull { it is Inet4Address }?.hostAddress.orEmpty(),
            ways.firstOrNull { it is Inet6Address }?.hostAddress?.substringBefore('%').orEmpty(),
            l.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }.sorted().joinToString(","),
            l.domains.orEmpty(),
            nets().firstOrNull { !it.v6 }?.toString().orEmpty(),
        )
    }

    fun nets(): List<Cidr> = links?.linkAddresses.orEmpty().filter { !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress }.map { Cidr(it.address, it.prefixLength).network() }

    fun outside(homes: List<HomePrint>): Outside {
        val p = print()
        return Outside(isMobile(), p != null && homes.any { it.matches(p) }, captive(), if (isLocal()) nets() else emptyList(), links?.dnsServers.orEmpty())
    }
}
