package io.github.cs1o.kaiki

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.data.Apps
import io.github.cs1o.kaiki.data.Journal
import io.github.cs1o.kaiki.data.Mode
import io.github.cs1o.kaiki.data.ListStore
import io.github.cs1o.kaiki.data.Updates
import io.github.cs1o.kaiki.data.Prefs
import io.github.cs1o.kaiki.data.Store
import io.github.cs1o.kaiki.data.Vpns
import io.github.cs1o.kaiki.net.AppRule
import io.github.cs1o.kaiki.net.Dns
import io.github.cs1o.kaiki.net.DnsPlan
import io.github.cs1o.kaiki.net.DnsServer
import io.github.cs1o.kaiki.net.DomainRules
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.Rules
import io.github.cs1o.kaiki.net.Servers
import io.github.cs1o.kaiki.net.Https
import io.github.cs1o.kaiki.net.Speed
import io.github.cs1o.kaiki.net.Upstream
import io.github.cs1o.kaiki.vpn.Waechter
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class KaikiApp : Application() {
    lateinit var core: Core
    override fun onCreate() {
        super.onCreate()
        core = Core(this)
        core.start()
    }
    /** Bei anderer Sprache heißen auch die Apps anders. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); core.apps.forget() }
}

val Context.core: Core get() = (applicationContext as KaikiApp).core

/** Alles, was Dienst und Oberfläche gemeinsam brauchen. */
class Core(val context: Context) {
    val prefs = Prefs(context)
    val store = Store(context)
    val vpns = Vpns(context, prefs, store)
    val apps = Apps(context)
    val journal = Journal(context, prefs)
    val usage = io.github.cs1o.kaiki.data.Usage(context)
    val lists = ListStore(context, store) { u, h -> https.get(u, h) }
    val background = Executors.newFixedThreadPool(2) { Thread(it, "hintergrund").apply { priority = Thread.MIN_PRIORITY + 1 } }
    val main = Handler(Looper.getMainLooper())

    /** Wird im Hauptthread gerufen, wenn sich etwas Sichtbares geändert hat. */
    private val watchers = LinkedHashSet<() -> Unit>()
    private val tell = Runnable { watchers.toList().forEach { it() } }
    fun watch(w: () -> Unit) { watchers += w }
    fun unwatch(w: () -> Unit) { watchers -= w }
    fun notifyUi() { main.removeCallbacks(tell); main.postDelayed(tell, 60) }

    fun start() {
        store.changed = { Waechter.refresh(); notifyUi() }
        vpns.changed = { Waechter.refresh(); Waechter.tellTiles(context); notifyUi() }
        lists.progress = { notifyUi() }
        background.execute {
            if (!prefs.seeded) seed()
            Updates.schedule(context)
        }
    }

    /** Beim ersten Start: Apps, die Geräte in der Nähe suchen, gehen gleich am VPN vorbei. */
    private fun seed() {
        val found = apps.all.filter { it.pkg in Apps.DIRECT && store.apps[it.pkg] == null }
        if (found.isNotEmpty()) store.setApps(found.associate { it.pkg to AppSetting(direct = true) })
        prefs.seeded = true
    }

    fun applyTheme() = context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
        when (prefs.theme) { 1 -> UiModeManager.MODE_NIGHT_NO; 2 -> UiModeManager.MODE_NIGHT_YES; else -> UiModeManager.MODE_NIGHT_AUTO }
    )

    // --- Verbindungen ------------------------------------------------------------------------

    /** Name der eingeschalteten VPN-Verbindung, für die Anzeige. */
    fun vpnName(): String? = vpns.active?.name

    private fun server(id: String): DnsServer? = when (id) {
        Servers.OWN -> Servers.custom(prefs.dnsOwn)
        Servers.NEXT -> Servers.next(prefs.nextId)
        else -> Servers.PRESETS.firstOrNull { it.id == id }
    }
    fun server(): DnsServer = server(prefs.dnsId) ?: Servers.DEFAULT
    fun backup(): DnsServer? = prefs.backupId.takeIf { it.isNotEmpty() }?.let { server(it) }?.takeIf { it.id != server().id }
    /** Alle wählbaren Server, auch die selbst eingetragenen. */
    fun servers(): List<DnsServer> = Servers.PRESETS + listOfNotNull(server(Servers.NEXT), server(Servers.OWN))
    val speed = Speed()
    /**
     * Sucht eine Adresse für Kaiki selbst, immer verschlüsselt über den gewählten DNS-Server. Das benutzte Netz
     * erfährt so weder den Namen des Heimanschlusses noch, woher die Listen kommen. Nicht im Hauptthread aufrufen.
     */
    fun lookup(name: String, up: Upstream? = Waechter.engine?.upstream): List<InetAddress> {
        val own = if (up != null) null else Executors.newCachedThreadPool() to Executors.newScheduledThreadPool(1)
        try {
            val u = up ?: Upstream(dnsPlan(), Waechter.outsideNet, own!!.first, own.second)
            val found = LinkedBlockingQueue<List<InetAddress>>()
            for (type in intArrayOf(Dns.A, Dns.AAAA)) u.query(Dns.query(name, type)) { m -> found += m?.let { Dns.answer(it) }?.addresses.orEmpty().map { InetAddress.getByAddress(it) } }
            val out = ArrayList<InetAddress>()
            repeat(2) { found.poll(8, TimeUnit.SECONDS)?.let { out += it } }
            if (own != null) u.reset()
            return out.filter { !it.isAnyLocalAddress }.sortedBy { it.address.size }
        } finally { own?.first?.shutdownNow(); own?.second?.shutdownNow() }
    }
    val https = Https({ Waechter.outsideNet.socket() }) { lookup(it) }
    fun dnsPlan() = DnsPlan(server(), prefs.dnsWay, backup(), prefs.backupWay)

    // --- Regeln ------------------------------------------------------------------------------

    /**
     * Übersetzt die Einstellungen je Paket in Regeln je Kennung. Teilen sich Apps eine Kennung, gilt das Strengere.
     * [at]: Verbindungen, in deren gemerktem WLAN das Handy gerade steckt. Dort ruht das VPN, und „Nur über …“ gilt je nach
     * Einstellung als erfüllt, weil es derselbe Internetanschluss ist.
     */
    fun rules(at: Set<String> = emptySet()): Rules {
        val byUid = HashMap<Int, AppRule>()
        val active = vpns.active
        for (a in apps.all) {
            val s = store.app(a.pkg)
            if (s.direct) continue
            var home = active?.access(a.pkg) ?: HomeAccess.OFF
            val bound = vpns.only(a.pkg)
            var only: String? = null
            if (bound.any { it.id in at && it.homeDirect }) { if (home == HomeAccess.ALL) home = HomeAccess.HOME }
            else if (bound.isNotEmpty() && (home != HomeAccess.ALL || prefs.mode == Mode.SAVE || active?.id in at)) {
                // Die festgelegte Verbindung ist aus oder ruht. Oder der Sparbetrieb ist erzwungen, dann käme der Verkehr gar nicht durch den Tunnel
                only = bound.joinToString { it.name }
                if (home == HomeAccess.ALL) home = HomeAccess.HOME
            }
            if (s == AppSetting.DEFAULT && home == HomeAccess.OFF && only == null) continue
            val old = byUid[a.uid]
            byUid[a.uid] = AppRule(
                a.label, s.blockWifi || old?.blockWifi == true, s.blockMobile || old?.blockMobile == true, s.lists && old?.lists != false,
                maxOf(home, old?.home ?: HomeAccess.OFF), s.strict || old?.strict == true, DomainRules(s.domains), only ?: old?.only,
            )
        }
        // Heimnamen gelten auch bei ausgeschaltetem VPN, dann beantwortet sie das jetzige WLAN
        return Rules(byUid, DomainRules(store.global), lists.active(), vpns.chosen?.names.orEmpty(), prefs.needDns, prefs.stopBypass, vpns.chosen?.homes?.isNotEmpty() == true)
    }

    /** Regeln, die der erzwungene Sparbetrieb nur über DNS durchsetzen kann. */
    fun weakened() = prefs.mode == Mode.SAVE && (store.apps.values.any { it.strict && !it.direct } || vpns.all.any { HomeAccess.ALL in it.apps.values })

    fun direct(): Set<String> = store.apps.filterValues { it.direct }.keys
}
