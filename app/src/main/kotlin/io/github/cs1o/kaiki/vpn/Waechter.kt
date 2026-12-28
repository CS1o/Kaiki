package io.github.cs1o.kaiki.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.data.Mode
import io.github.cs1o.kaiki.data.Vpn
import io.github.cs1o.kaiki.data.Updates
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.Dns
import io.github.cs1o.kaiki.net.Engine
import io.github.cs1o.kaiki.net.EngineHost
import io.github.cs1o.kaiki.net.Event
import io.github.cs1o.kaiki.net.NetHost
import io.github.cs1o.kaiki.net.Outside
import io.github.cs1o.kaiki.net.Reason
import io.github.cs1o.kaiki.net.Servers
import io.github.cs1o.kaiki.net.Setup
import io.github.cs1o.kaiki.net.Tun
import io.github.cs1o.kaiki.net.WgPeerConfig
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.StandardSocketOptions
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Der VPN-Dienst. Er richtet das Tunnelgerät ein und tauscht es aus, sobald Regeln oder Netz es verlangen. */
class Waechter : VpnService() {
    private lateinit var thread: HandlerThread
    private lateinit var work: Handler
    private lateinit var net: Net
    private lateinit var notes: Notes
    private val timer = ScheduledThreadPoolExecutor(1) { Thread(it, "takt") }.apply {
        removeOnCancelPolicy = true
        // Was beim Ausschalten noch unterwegs ist, verfällt still
        rejectedExecutionHandler = ThreadPoolExecutor.DiscardPolicy()
    }
    private val pool = ThreadPoolExecutor(0, 24, 20, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { Thread(it, "netz") }.apply {
        setRejectedExecutionHandler { r, _ -> timer.execute(r) }
    }
    private var tun: FdTun? = null
    private var shape = ""
    private var alive = false

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("waechter").apply { start() }
        work = Handler(thread.looper)
        notes = Notes(this)
        net = Net(this, work) { moved -> apply(moved); updateLists() }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            STOP -> { core.prefs.on = false; core.prefs.pausedUntil = 0; shutdown(); return START_NOT_STICKY }
            PAUSE -> { pause(i.getLongExtra("ms", PAUSE_MS)); return START_NOT_STICKY }
        }
        // Auch wenn Android den Dienst selbst startet (dauerhaftes VPN), gilt der Schutz als eingeschaltet
        core.prefs.on = true
        core.prefs.pausedUntil = 0
        cancelWake(this)
        val n = notes.running(null)
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(Notes.RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) else startForeground(Notes.RUNNING, n)
        } catch (_: SecurityException) { core.prefs.on = false; notes.ended(); stopSelf(); return START_NOT_STICKY }
        if (!alive) {
            alive = true
            current = this
            net.start()
            registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
            registerReceiver(packages, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package") })
            timer.scheduleWithFixedDelay({ try { core.journal.flush() } catch (_: Exception) {} }, 10, 10, TimeUnit.MINUTES)
            work.post { apply(true) }
            if (core.lists.missing().isNotEmpty()) core.background.execute { core.lists.loadAll(true) }
        }
        tellTiles()
        return START_STICKY
    }

    /** Ein anderes VPN wurde gestartet oder das Recht entzogen. */
    override fun onRevoke() { core.prefs.on = false; shutdown(); notes.ended() }
    override fun onDestroy() { stopWork(); super.onDestroy() }

    private fun pause(ms: Long) {
        val until = System.currentTimeMillis() + ms
        core.prefs.on = false
        core.prefs.pausedUntil = until
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, wake(this))
        shutdown()
        notes.paused(until)
    }

    private fun shutdown() { stopWork(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }

    private fun stopWork() {
        if (!alive) return
        alive = false
        current = null
        engine = null
        try { unregisterReceiver(screen); unregisterReceiver(packages) } catch (_: IllegalArgumentException) {}
        net.stop()
        val done = CountDownLatch(1)
        work.post { running?.close(); running = null; tun?.close(); tun = null; shape = ""; thread.quitSafely(); done.countDown() }
        done.await(2, TimeUnit.SECONDS)
        timer.shutdownNow(); pool.shutdownNow()
        core.background.execute { try { core.journal.flush() } catch (_: Exception) {} }
        tellTiles()
        core.notifyUi()
    }

    // --- Listen ------------------------------------------------------------------------------

    private val updating = AtomicBoolean()

    /** Lädt fällige Listen, sobald das passende Netz da ist. Wird beim Wecker und bei jedem Netzwechsel gefragt. */
    fun updateLists() {
        if (!Updates.due(this) || !net.usable || (core.prefs.updateWifi && net.metered) || !updating.compareAndSet(false, true)) return
        // Nachts schläft das Handy sonst mitten im Laden wieder ein
        val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kaiki:listen").apply { setReferenceCounted(false); acquire(3 * 60_000L) }
        core.background.execute {
            try { if (!Updates.load(this)) Updates.later(this) } finally { updating.set(false); awake.release() }
        }
    }

    // --- Aufbau ------------------------------------------------------------------------------

    private var running: Engine? = null
    /** Zählt, wie oft offene Verbindungen getrennt werden mussten. */
    private var cuts = 0
    private var kernel = ""
    private var shutBefore: Set<Int> = emptySet()
    private var sawV6 = false
    private var failed = 0

    /** Vergleicht, was gebraucht wird, mit dem, was läuft. Nur bei echten Unterschieden entsteht ein neues Tunnelgerät. */
    private fun apply(moved: Boolean) {
        if (!alive) return
        val c = core
        val vpn = c.vpns.active
        // Zu Hause bleibt man auch dann, wenn das VPN gerade ausgeschaltet ist
        val outside = net.outside(c.vpns.chosen?.homes.orEmpty())
        val place = net.print()
        val rules = c.rules(if (place == null) emptySet() else c.vpns.all.filter { v -> v.homes.any { it.matches(place) } }.mapTo(HashSet()) { it.id })
        val locked = isLockdownEnabled
        val profile = vpn?.config
        val active = profile != null && !outside.atHome
        val nets = if (active) vpn!!.nets else emptyList()
        val full = when (c.prefs.mode) { Mode.FULL -> true; Mode.SAVE -> false; Mode.AUTO -> rules.needsFull || locked }
        // Dürfen Apps nur über ein VPN hinaus, bleibt das Tunnelgerät beim Umschalten dasselbe und nur der Kern dahinter wechselt. Denn
        // tauscht man es aus, fehlt in Android für Sekundenbruchteile jeder Weg hindurch, und solange ginge alles direkt hinaus.
        // Dafür bekommt es gleich, was irgendeine der Verbindungen braucht
        val steady = full && rules.tied
        val ways = if (!steady) nets else if (outside.atHome) emptyList() else c.vpns.all.flatMap { it.nets }.distinct().sortedBy { it.toString() }
        val names = if (steady) c.vpns.all.flatMap { it.names }.distinct().sorted() else if (active) vpn!!.names else emptyList()
        // 1400 passt auch durch DSL-Anschlüsse und IPv6. Manche Mobilfunknetze brauchen noch kleinere Pakete
        fun size(v: Vpn) = v.config?.mtu?.takeIf { it > 0 } ?: (minOf(1400, net.linkMtu - 80) - (v.config?.amnezia?.dataPad ?: 0)).coerceAtLeast(1280)
        val mtu = if (steady) c.vpns.all.minOfOrNull(::size) ?: 1400 else if (active) size(vpn!!) else 1500
        val direct = c.direct() + packageName
        // Wird eine App gesperrt, leben ihre offenen Verbindungen sonst weiter. Eine neue VPN-Verbindung lässt Android sie trennen.
        // Im Vollbetrieb laufen sie durch den Kern, dort trennt er sie selbst
        val shut = rules.shut(outside.mobile)
        if (running?.setup?.full == false && !full && !moved && !shutBefore.containsAll(shut)) cuts++
        shutBefore = shut
        // Ohne Netz bleibt es beim alten Stand, sonst entstünde bei jedem Wechsel ein Tunnelgerät zu viel
        if (net.network != null) sawV6 = net.hasV6
        val catch6 = !full && c.prefs.stopBypass && sawV6
        val outer = "$full|$ways|$mtu|${direct.sorted()}|$locked|${!full && c.prefs.stopBypass}|$catch6|$cuts|$names"
        val inner = "$active|$nets|${if (active) "${vpn!!.id}/${vpn.profile.hashCode()}" else ""}"
        state = State(full, active, outside, locked, net.privateDns, c.lists.missing().size)

        if (outer != shape || inner != kernel || running == null) {
            val fresh = if (outer == shape && tun != null) tun!!.again() else try { build(full, ways, mtu, direct, locked, !full && c.prefs.stopBypass, catch6, names) } catch (_: Exception) { null }
            if (fresh == null) {
                // Der alte Schutz läuft so lange weiter. Erst nach mehreren Versuchen endet er, und dann nicht heimlich
                if (++failed <= 3) { work.postDelayed({ apply(moved) }, 500L * failed); return }
                core.prefs.on = false
                core.main.post { shutdown(); notes.ended() }
                return
            }
            failed = 0
            val oldEngine = running
            val oldTun = tun
            val setup = Setup(TUN4, TUN6, DNS, full, profile, active, nets, mtu)
            val e = Engine(host, fresh, setup, pool, timer, c.dnsPlan())
            running = e
            e.setRules(rules)
            e.setOutside(outside, false)
            e.wireGuard?.keepaliveOn = keepalive()
            // Eine andere Verbindung fängt bei der Suche nach der richtigen Adresse von vorn an
            if (inner != kernel) { turn = 0; lastFamily = null }
            tun = fresh
            shape = outer
            kernel = inner
            e.start()
            engine = e
            oldEngine?.close()
            if (oldTun != null && fresh.shares(oldTun)) oldTun.release()
            // Das alte Gerät schluckt noch einen Moment, was Android bis zur Umstellung hineinschickt
            else if (oldTun != null) timer.schedule({ oldTun.close() }, 1500, TimeUnit.MILLISECONDS)
        } else running!!.let {
            it.wireGuard?.keepaliveOn = keepalive()
            it.setRules(rules)
            it.setOutside(outside, moved)
        }
        getSystemService(android.app.NotificationManager::class.java).notify(Notes.RUNNING, notes.running(state))
        c.notifyUi()
    }

    private fun build(full: Boolean, nets: List<Cidr>, mtu: Int, direct: Set<String>, locked: Boolean, catch: Boolean, catch6: Boolean, names: List<String>): FdTun? {
        val b = Builder().setSession(getString(R.string.app_name)).setMtu(mtu).setMetered(false).setBlocking(false)
            .addAddress(InetAddress.getByAddress(TUN4), 32)
            .addDnsServer(InetAddress.getByAddress(DNS)).addRoute(InetAddress.getByAddress(DNS), 32)
            .setConfigureIntent(notes.open())
        if (full) {
            // Bewusst keine Standardroute: Mit ihr sperrt Android Antworten aus dem WLAN, und Apps wie LocalSend
            // finden dann keine Geräte mehr. Ist die Android-Sperre an, muss dagegen alles durch den Tunnel
            val holes = if (locked) listOf("0.0.0.0/8", "127.0.0.0/8", "224.0.0.0/3").map { Cidr.parse(it)!! } else Cidr.LOCAL4
            for (r in Cidr.allExcept(holes)) b.addRoute(r.address, r.prefix)
            b.addAddress(InetAddress.getByAddress(TUN6), 128).addRoute("2000::", 3)
            // Übersetzte IPv4-Adressen in reinen IPv6-Netzen liegen außerhalb davon
            b.addRoute("64:ff9b::", 96).addRoute("64:ff9b:1::", 48)
        } else {
            // Bekannte öffentliche DNS-Server: Wer sie direkt fragt, landet trotzdem beim Filter
            if (catch) Servers.PUBLIC4.forEach { b.addRoute(it, 32) }
            if (catch6) Servers.PUBLIC6.forEach { b.addRoute(it, 128) }
            if (catch6 || nets.any { it.v6 }) b.addAddress(InetAddress.getByAddress(TUN6), 128)
            // Alles andere darf den Tunnel links liegen lassen
            b.allowFamily(OsConstants.AF_INET).allowFamily(OsConstants.AF_INET6)
        }
        for (n in nets) if (!(full && locked)) b.addRoute(n.address, n.prefix)
        names.take(3).forEach { b.addSearchDomain(it) }
        for (p in direct) try { b.addDisallowedApplication(p) } catch (_: PackageManager.NameNotFoundException) {}
        // Ein Gerät mit gleicher App-Liste tauscht Android nur still aus. Steht der eigene Name mal ein- und mal zweimal darin, ändert
        // das an der Wirkung nichts, aber Android baut die Verbindung neu auf und trennt dabei alles Offene. Der alte Schutz gilt bis zuletzt
        if (cuts % 2 == 1) b.addDisallowedApplication(packageName)
        return b.establish()?.let { FdTun(it) }
    }

    // --- Was der Kern von Android braucht ------------------------------------------------------

    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }

    private val host = object : EngineHost {
        override fun now() = SystemClock.elapsedRealtime()
        override fun owner(proto: Int, src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int): Int = try {
            cm.getConnectionOwnerUid(proto, InetSocketAddress(InetAddress.getByAddress(src), srcPort), InetSocketAddress(InetAddress.getByAddress(dst), dstPort))
        } catch (_: Exception) { -1 }

        override fun tcp(): SocketChannel = SocketChannel.open().also { protect(it.socket()) }
        override fun udp(): DatagramChannel = DatagramChannel.open().also { protect(it.socket()) }
        override fun socket() = Socket().also { protect(it) }
        private val portals = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        override fun portal(uid: Int) = uid in 0 until 10_000 || portals.getOrPut(uid) { packageManager.getPackagesForUid(uid).orEmpty().any { "captiveportal" in it } }
        override fun resolve(name: String): List<InetAddress> = net.network?.getAllByName(name)?.toList() ?: emptyList()

        override fun openWireGuard(peer: WgPeerConfig, fresh: Boolean): DatagramChannel? {
            if (net.network == null) return null
            val to = endpoint(peer) ?: return null
            val c = DatagramChannel.open()
            protect(c.socket())
            // Große Puffer, damit beim Streamen auch kurze Hänger des Handys nichts verlieren
            c.setOption(StandardSocketOptions.SO_RCVBUF, 4 shl 20)
            c.setOption(StandardSocketOptions.SO_SNDBUF, 2 shl 20)
            c.connect(InetSocketAddress(to, peer.port))
            return c
        }

        override fun log(e: Event) {
            core.journal.add(e)
            // Schaltet jemand in Android „Verbindungen ohne VPN blockieren“ um, sagt Android dem laufenden Dienst nichts davon
            val now = SystemClock.elapsedRealtime()
            if (now - looked > 5000) { looked = now; work.post { if (alive && state?.locked != isLockdownEnabled) apply(false) } }
            if (!e.verdict.allow && e.verdict.reason in APP_REASONS) core.apps.byUid(e.uid)?.let { a -> if (core.store.app(a.pkg).notify) notes.blocked(a, e.name) }
        }

        override fun tunnelChanged() {
            engine?.wireGuard?.peers?.firstOrNull()?.let { if (it.alive) lastFamily?.let { v6 -> if (core.prefs.home6 != v6) core.prefs.home6 = v6 } }
            core.notifyUi()
        }
    }

    @Volatile private var looked = 0L
    private var turn = 0
    private var lastFamily: Boolean? = null

    /** Adresse des Routers zu Hause, bei jedem Fehlversuch die nächste. Manche Anschlüsse sind nur über IPv6 erreichbar. */
    private fun endpoint(peer: WgPeerConfig): InetAddress? {
        val all = (Cidr.literal(peer.host)?.let { listOf(it) } ?: core.lookup(peer.host, running?.upstream)).filter { if (it is Inet6Address) net.hasV6 else net.hasV4 }
        if (all.isEmpty()) return null
        val sorted = all.sortedBy { (it is Inet6Address) != core.prefs.home6 }
        val alive = engine?.wireGuard?.peers?.any { it.alive } == true
        if (!alive) turn++ else turn = 1
        return sorted[(turn - 1) % sorted.size].also { lastFamily = it is Inet6Address }
    }

    private fun keepalive() = core.vpns.active?.keepalive == true || getSystemService(PowerManager::class.java).isInteractive

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { val on = keepalive(); work.post { running?.wireGuard?.keepaliveOn = on } }
    }

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            val pkg = i.data?.schemeSpecificPart ?: return
            core.background.execute {
                core.apps.forget()
                val a = core.apps.find(pkg)
                if (i.action == Intent.ACTION_PACKAGE_ADDED && a != null && a.net != io.github.cs1o.kaiki.data.NetRight.NEVER && core.store.apps[pkg] == null) {
                    if (pkg in io.github.cs1o.kaiki.data.Apps.DIRECT) core.store.setApp(pkg, AppSetting(direct = true))
                    else if (core.prefs.blockNew) { core.store.setApp(pkg, AppSetting(blockWifi = true, blockMobile = true)); notes.newApp(a) }
                }
                refresh()
            }
        }
    }

    private fun tellTiles() = tellTiles(this)

    /** Zustand für die Anzeige. */
    class State(val full: Boolean, val home: Boolean, val outside: Outside, val locked: Boolean, val privateDns: String?, val missingLists: Int)

    companion object {
        const val STOP = "io.github.cs1o.kaiki.STOP"
        const val PAUSE = "io.github.cs1o.kaiki.PAUSE"
        const val PAUSE_MS = 15 * 60_000L
        /** Prüfadressen-Bereich nach RFC 2544. Sieht für keine App wie ein Heimnetz aus. */
        val TUN4 = byteArrayOf(198.toByte(), 18, 53, 1)
        val DNS = byteArrayOf(198.toByte(), 18, 53, 53)
        val TUN6: ByteArray = InetAddress.getByName("fd53:7066:6f65:7274::1").address
        private val APP_REASONS = setOf(Reason.APP_BLOCKED, Reason.APP_WIFI, Reason.APP_MOBILE)

        @Volatile var engine: Engine? = null; private set
        @Volatile var state: State? = null; private set
        @Volatile private var current: Waechter? = null
        val on get() = current != null

        /** Ohne die Erlaubnis für VPNs lässt Android den Dienst nicht starten. Dann hilft nur der Weg über die App. */
        fun start(c: Context) {
            if (VpnService.prepare(c) != null) { c.core.prefs.on = false; Notes(c).ended(); return }
            c.startForegroundService(Intent(c, Waechter::class.java))
        }
        fun stop(c: Context) { cancelWake(c); if (on) c.startService(Intent(c, Waechter::class.java).setAction(STOP)) else { c.core.prefs.on = false; c.core.prefs.pausedUntil = 0; Notes(c).clearPause() } }
        fun pause(c: Context) { if (on) c.startService(Intent(c, Waechter::class.java).setAction(PAUSE)) }
        /** Regeln oder Einstellungen haben sich geändert. */
        fun refresh() { current?.let { s -> s.work.removeCallbacksAndMessages(TOKEN); s.work.postDelayed({ s.apply(false) }, TOKEN, 120) } }
        fun serverChanged() { current?.let { s -> s.work.post { s.running?.setServer(s.core.dnsPlan()) } } }
        /** Verbindungen am VPN vorbei, für Messungen aus der Oberfläche. */
        val outsideNet: NetHost get() = current?.host ?: object : NetHost {
            override fun socket() = Socket()
            override fun resolve(name: String) = InetAddress.getAllByName(name).toList()
        }
        /** Lädt fällige Listen. Ergebnis false: Der Schutz ist aus und kann es nicht übernehmen. */
        fun updateLists() = current?.updateLists() != null
        fun print() = current?.net?.print()
        private val TOKEN = Any()

        private fun wake(c: Context) = PendingIntent.getBroadcast(c, 7, Intent(c, Actions::class.java).setAction(Actions.RESUME), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun cancelWake(c: Context) { c.getSystemService(AlarmManager::class.java).cancel(wake(c)); Notes(c).clearPause() }
        fun tellTiles(c: Context) = listOf(ProtectTile::class.java, HomeTile::class.java).forEach { TileService.requestListeningState(c, android.content.ComponentName(c, it)) }
    }
}

/** Das Tunnelgerät von Android. Gelesen wird, bis nichts mehr da ist, erst dann wird gewartet. Das spart Aufrufe. */
private class FdTun(private val device: ParcelFileDescriptor) : Tun {
    @Volatile private var released = false
    private val fd = device.fileDescriptor
    private val bell = Os.pipe()
    private val polls = arrayOf(poll(fd), poll(bell[0]))
    @Volatile private var closed = false
    private fun poll(f: java.io.FileDescriptor) = StructPollfd().apply { this.fd = f; events = OsConstants.POLLIN.toShort() }

    override fun read(b: ByteArray, off: Int, max: Int): Int {
        while (!closed) {
            try {
                val n = Os.read(fd, b, off, max)
                if (n > 0) return n
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) { if (closed) return -1; Thread.sleep(50) }
            }
            try { Os.poll(polls, -1) } catch (_: ErrnoException) {}
        }
        try { Os.close(bell[0]); Os.close(bell[1]) } catch (_: ErrnoException) {}
        if (!released) try { device.close() } catch (_: java.io.IOException) {}
        return -1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        // Nach einer Übergabe darf der alte Kern noch melden, dass seine Verbindungen beendet sind
        if (closed && !released) return
        try { Os.write(fd, b, off, len) } catch (_: Exception) { }
    }

    /** Dasselbe Gerät für den nächsten Kern. Danach muss der alte es mit [release] loslassen. */
    fun again() = FdTun(device)
    fun shares(o: FdTun) = o.device === device
    fun release() { released = true; close() }

    /** Weckt den Lesethread. Er schließt das Gerät dann selbst, damit nie auf eine fremde Datei geschrieben wird. */
    fun close() { closed = true; try { Os.write(bell[1], byteArrayOf(1), 0, 1) } catch (_: Exception) {} }
}
