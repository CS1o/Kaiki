package io.github.cs1o.kaiki.net

import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Das virtuelle Netzgerät. Jeder Aufruf überträgt genau ein Paket. */
interface Tun {
    /** Wartet auf das nächste Paket. Ergebnis -1, wenn das Gerät geschlossen wurde. */
    fun read(b: ByteArray, off: Int, max: Int): Int
    fun write(b: ByteArray, off: Int, len: Int)
}

class Event(val uid: Int, val name: String, val verdict: Verdict)

interface EngineHost : NetHost {
    fun now(): Long
    /** Welche App zu dieser Verbindung gehört, -1 wenn Android es nicht weiß. */
    fun owner(proto: Int, src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int): Int
    /** Gehört diese Kennung zu Android selbst oder zur Anmeldeseite für Hotel-WLANs? */
    fun portal(uid: Int): Boolean
    fun tcp(): SocketChannel
    fun udp(): DatagramChannel
    fun openWireGuard(peer: WgPeerConfig, fresh: Boolean): DatagramChannel?
    fun log(e: Event)
    fun tunnelChanged()
}

/** Wie das Gerät gerade eingerichtet ist. Ändert sich nur zusammen mit dem Tunnelgerät. */
class Setup(
    val tun4: ByteArray,
    val tun6: ByteArray?,
    val dns: ByteArray,
    /** Vollbetrieb: Der gesamte Verkehr kommt hier vorbei, nicht nur DNS und Heimnetz. */
    val full: Boolean,
    val home: WgConfig?,
    /** Tunnel nach Hause wird gerade gebraucht: Profil vorhanden, eingeschaltet und nicht im eigenen WLAN. */
    val homeActive: Boolean,
    val homeNets: List<Cidr>,
    val mtu: Int,
)

/** Das Netz, über das das Handy gerade wirklich verbunden ist. */
class Outside(
    val mobile: Boolean = false,
    /** Das Handy hängt im eigenen WLAN, dann bleibt der Tunnel aus. */
    val atHome: Boolean = false,
    /** Anmeldeseite, etwa im Hotel. */
    val captive: Boolean = false,
    val local: List<Cidr> = emptyList(),
    val dns: List<InetAddress> = emptyList(),
)

/** Entscheidet über jedes Paket: DNS beantworten, nach Hause schicken, weiterreichen oder ablehnen. */
class Engine(private val host: EngineHost, private val tun: Tun, val setup: Setup, private val pool: ExecutorService, private val timer: ScheduledExecutorService, plan: DnsPlan) {
    private enum class Path { HOME, RELAY, REFUSE, DROP }
    private class Flow(val path: Path, val uid: Int, val peer: WireGuard.Peer?, var last: Long)

    @Volatile var rules = Rules(); private set
    @Volatile var outside = Outside(); private set
    @Volatile var upstream = Upstream(plan, host, pool, timer); private set
    val cache = DnsCache(host::now)
    private val flows = ConcurrentHashMap<FlowKey, Flow>()
    /** Welche Namen zuletzt zu einer Adresse geführt haben. Nur im Vollbetrieb gebraucht. */
    private val names = object : LinkedHashMap<String, List<String>>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<String>>) = size > 6000
    }
    private val relay by lazy {
        Relay(object : RelayHost {
            override fun now() = host.now()
            override fun tcp() = host.tcp()
            override fun udp() = host.udp()
            override fun toApp(b: ByteArray, off: Int, len: Int) = tun.write(b, off, len)
        }).also { it.mtu = setup.mtu; relayUsed = true }
    }
    @Volatile private var relayUsed = false
    @Volatile private var running = true

    val wireGuard: WireGuard? = setup.home?.takeIf { setup.homeActive }?.let { cfg ->
        WireGuard(cfg, object : WgHost {
            override fun now() = host.now()
            override fun open(peer: WgPeerConfig, fresh: Boolean) = host.openWireGuard(peer, fresh)
            override fun received(buf: ByteArray, off: Int, len: Int) = fromHome(buf, off, len)
            override fun changed() = host.tunnelChanged()
        }, timer, pool).also { it.mtu = setup.mtu }
    }
    private val home4 = setup.home?.address4
    private val home6 = setup.home?.address6

    fun start() {
        wireGuard?.start()
        Thread(::loop, "tunnel").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    fun close() {
        running = false
        wireGuard?.close()
        upstream.reset()
        if (relayUsed) relay.close()
    }

    fun setServer(s: DnsPlan) { val old = upstream; upstream = Upstream(s, host, pool, timer); old.reset(); cache.clear() }

    fun setRules(r: Rules) {
        r.takeTemporary(rules)
        rules = r
        flows.clear()
        if (relayUsed) relay.drop { r.appBlocked(it, outside.mobile) || r.app(it).home == HomeAccess.ALL }
    }

    fun setOutside(o: Outside, changedNetwork: Boolean) {
        outside = o
        flows.clear()
        if (!changedNetwork) return
        upstream.reset()
        wireGuard?.networkChanged()
        if (relayUsed) relay.reset()
    }

    /** Freigabe auf Zeit für einen Namen oder mit „*“ für alles. */
    fun allowFor(uid: Int, domain: String, millis: Long) { rules.allowFor(uid, domain, host.now() + millis); flows.clear() }

    // --- Von den Apps ------------------------------------------------------------------------

    private fun loop() {
        val buf = ByteArray(ROOM + 65535 + ROOM)
        val p = Packet()
        val k = FlowKey()
        var n = 0
        while (true) {
            // Bis zum Ende lesen, damit das Gerät sich selbst schließen kann
            val size = tun.read(buf, ROOM, 65535)
            if (size < 0) return
            if (size == 0 || !running) continue
            try {
                if (!p.parse(buf, ROOM, size)) continue
                if (!p.fragment || p.v6) fromApp(p, k)
                else fragments.add(p, host.now())?.let { whole -> if (p.parse(whole, ROOM, whole.size - 2 * ROOM)) fromApp(p, k) }
            } catch (_: Exception) { }
            if (++n and 0xfff == 0) sweep()
        }
    }

    private val fragments = Fragments()

    private fun sweep() {
        if (flows.size < 512) return
        val now = host.now()
        flows.entries.removeIf { now - it.value.last > if (it.key.proto == TCP) 900_000 else 180_000 }
    }

    private fun fromApp(p: Packet, k: FlowKey) {
        val toDns = !p.v6 && p.buf.u32(p.dstAt) == setup.dns.u32(0)
        // Im Sparbetrieb kommen außer unserer Adresse nur das Heimnetz und bekannte öffentliche DNS-Server hier an
        if (p.proto == UDP && p.dstPort == 53 && (toDns || setup.full || setup.homeNets.none { it.contains(p.buf, p.dstAt, p.addrSize) })) return dns(p)
        if (toDns) return refuse(p)
        p.key(k)
        val now = host.now()
        var f = flows[k]
        if (f == null) {
            f = decide(p, now)
            flows[k.copy()] = f
        }
        f.last = now
        when (f.path) {
            Path.HOME -> toHome(p, f.peer!!)
            Path.RELAY -> relay.packet(p, f.uid)
            Path.REFUSE -> refuse(p)
            Path.DROP -> {}
        }
    }

    private fun refuse(p: Packet) { Packet.refuse(p)?.let { tun.write(it, 0, it.size) } }

    private fun decide(p: Packet, now: Long): Flow {
        val ping = p.proto != TCP && p.proto != UDP
        var uid = -1
        if (!ping) {
            uid = host.owner(p.proto, p.src(), p.srcPort, p.dst(), p.dstPort)
            if (uid < 0) uid = host.owner(p.proto, p.src(), p.srcPort, p.dst(), p.dstPort)
        }
        val app = rules.app(uid)
        val o = outside
        val wg = wireGuard
        val hidden = uid < 0 && !ping && rules.guarded
        val toHome = setup.homeNets.any { it.contains(p.buf, p.dstAt, p.addrSize) }
        fun flow(path: Path, peer: WireGuard.Peer? = null) = Flow(path, uid, peer, now)
        fun no(v: Verdict, name: String? = null): Flow { host.log(Event(uid, name ?: address(p), v)); return flow(Path.REFUSE) }

        // Lieber einmal zu viel sperren: Es könnte eine App sein, die nicht hinaus darf
        if (hidden) return if (p.proto == UDP || p.buf[p.l4 + 13].toInt() and 2 != 0) no(Verdict(false, Reason.UNKNOWN_APP)) else flow(Path.REFUSE)
        if (toHome || app.home == HomeAccess.ALL) {
            // Im Heimnetz selbst geht alles direkt. Dann landet hier nur, was im Vollbetrieb umgeleitet wird
            if (wg != null && !o.atHome) {
                if (ping || app.home != HomeAccess.OFF) {
                    val peer = wg.peerFor(p.buf, p.dstAt, p.addrSize)
                    if (peer == null || (if (p.v6) home6 else home4) == null) return no(Verdict(false, Reason.HOME_DOWN))
                    return flow(Path.HOME, peer)
                }
                // Fremdes WLAN mit demselben Adressbereich: Diese App meint das Gerät nebenan, nicht das zu Hause
                if (o.local.any { it.contains(p.buf, p.dstAt, p.addrSize) } && !rules.appBlocked(uid, o.mobile)) return flow(Path.RELAY)
                return no(Verdict(false, Reason.HOME_DENIED))
            }
            if (!o.atHome && app.home == HomeAccess.ALL) return no(Verdict(false, Reason.HOME_DOWN))
        }
        if (app.only != null) return no(Verdict(false, Reason.HOME_DOWN, app.only))
        if (ping) return flow(Path.DROP)
        if (!setup.full && !toHome) return no(Verdict(false, Reason.BYPASS))
        if (rules.stopBypass && (p.dstPort == 853 || p.dstPort == 53)) return no(Verdict(false, Reason.BYPASS))
        val known = namesOf(p)
        if (known != null) {
            var last: Pair<String, Verdict>? = null
            for (n in known) { val v = rules.check(uid, n, o.mobile, now); if (v.allow) return flow(Path.RELAY); last = n to v }
            return no(last!!.second, last.first)
        }
        if (rules.appBlocked(uid, o.mobile) && !rules.check(uid, "*", o.mobile, now).allow) return no(rules.check(uid, address(p), o.mobile, now))
        val local = Cidr.PRIVATE.any { it.contains(p.buf, p.dstAt, p.addrSize) }
        if (rules.needDns && !local) return no(Verdict(false, Reason.NO_DNS))
        return flow(Path.RELAY)
    }

    private fun address(p: Packet) = InetAddress.getByAddress(p.dst()).hostAddress!! + if (p.dstPort != 0) (if (p.v6) " Port " else ":") + p.dstPort else ""
    private fun namesOf(p: Packet): List<String>? = if (!setup.full) null else synchronized(names) { names[String(p.buf, p.dstAt, p.addrSize, Charsets.ISO_8859_1)] }
    private fun remember(name: String, addresses: List<ByteArray>) {
        if (!setup.full) return
        synchronized(names) {
            for (a in addresses) {
                val key = String(a, Charsets.ISO_8859_1)
                val old = names[key]
                if (old == null || old[0] != name) names[key] = (listOf(name) + (old ?: emptyList()).filter { it != name }).take(6)
            }
        }
    }

    // --- Heimnetz ----------------------------------------------------------------------------

    private fun toHome(p: Packet, peer: WireGuard.Peer) {
        val mine = (if (p.v6) home6 else home4) ?: return
        p.rewrite(p.srcAt, mine)
        p.clampMss(setup.mtu - if (p.v6) 60 else 40)
        if (p.len <= setup.mtu || p.v6) wireGuard!!.send(peer, p.buf, p.off, p.len)
        else for (f in Fragments.split(p, setup.mtu, ROOM)) wireGuard!!.send(peer, f, ROOM, f.size - 2 * ROOM)
    }

    private val inPacket = ThreadLocal.withInitial { Packet() to FlowKey() }

    private fun fromHome(buf: ByteArray, off: Int, len: Int) {
        val (p, k) = inPacket.get()!!
        if (!p.parse(buf, off, len)) return
        val mine = (if (p.v6) home6 else home4) ?: return
        for (i in mine.indices) if (buf[p.dstAt + i] != mine[i]) return
        val local = (if (p.v6) setup.tun6 else setup.tun4) ?: return
        if (p.proto == UDP && p.srcPort == 53) homeAsked.remove(p.dstPort)?.let { w ->
            w.done(buf.copyOfRange(p.l4 + 8, p.end)); return
        }
        if (p.proto == ICMP) p.rewriteInner(mine, local)
        p.rewrite(p.dstAt, local)
        // Verbindungen, die von zu Hause ausgehen (etwa Syncthing), dürfen auch beantwortet werden
        if ((p.proto == UDP && !p.fragment) || (p.proto == TCP && p.tcpFlags and (Packet.SYN or Packet.ACK) == Packet.SYN)) {
            p.key(k, true)
            if (!flows.containsKey(k)) wireGuard?.peerFor(buf, p.srcAt, p.addrSize)?.let { flows[k.copy()] = Flow(Path.HOME, -1, it, host.now()) }
        }
        p.clampMss(setup.mtu - if (p.v6) 60 else 40)
        tun.write(buf, off, p.len)
    }

    // --- DNS ---------------------------------------------------------------------------------

    private class Asked(val done: (ByteArray?) -> Unit)
    private val homeAsked = ConcurrentHashMap<Int, Asked>()
    private class Waiter(val uid: Int, val query: ByteArray, val q: Dns.Question, val send: (ByteArray) -> Unit)
    private val open = HashMap<String, ArrayList<Waiter>>()

    private fun dns(p: Packet) {
        val query = p.buf.copyOfRange(p.l4 + 8, minOf(p.end, p.l4 + p.buf.u16(p.l4 + 4)))
        val src = p.src(); val port = p.srcPort; val dst = p.dst()
        var uid = host.owner(UDP, src, port, dst, 53)
        if (uid < 0) uid = host.owner(UDP, src, port, dst, 53)
        ask(uid, query) { r -> val b = Packet.udp(dst, 53, src, port, r); tun.write(b, 0, b.size) }
    }

    /** Beantwortet eine DNS-Anfrage. [send] wird genau einmal aufgerufen, außer die Anfrage ist unlesbar. */
    fun ask(uid: Int, query: ByteArray, send: (ByteArray) -> Unit) {
        val q = Dns.question(query) ?: return
        val r = rules
        val o = outside
        val now = host.now()
        // Ohne erkennbare App keine Antwort, der Aufrufer fragt dann noch einmal
        if (uid < 0 && r.guarded) return send(Dns.failed(query, q))
        // Im Hotel-WLAN vor der Anmeldung darf nur die Anmeldeseite unverschlüsselt fragen, alle anderen warten
        if (o.captive && host.portal(uid)) return plain(o.dns, query) { send(it ?: Dns.failed(query, q)) }
        // Browser und Apps sollen nicht von selbst auf eigene DNS-Server ausweichen
        if (r.stopBypass && (q.name == "use-application-dns.net" || q.name.endsWith("resolver.arpa"))) return send(Dns.missing(query, q))
        val v = r.check(uid, q.name, o.mobile, now)
        if (!v.allow) { host.log(Event(uid, q.name, v)); return send(Dns.blocked(query, q)) }

        val homeName = v.reason == Reason.HOME || r.isHome(q.name)
        val local = homeName || '.' !in q.name || LOCAL_ENDS.any { q.name.endsWith(it) } || Dns.privateReverse(q.name)
        if (local) host.log(Event(uid, q.name, v))
        if (local) return homeDns(homeName || '.' !in q.name, query, q) { m ->
            if (m == null) send(Dns.failed(query, q)) else { Dns.answer(m)?.let { remember(q.name, it.addresses) }; send(Dns.deliver(m, query.u16(0), 0, 0)) }
        }

        val key = "${q.type}/${q.name}"
        cache.get(key)?.let { return finish(uid, query, q, it, send) }
        synchronized(open) {
            val w = Waiter(uid, query, q, send)
            open[key]?.let { it += w; return }
            open[key] = arrayListOf(w)
        }
        upstream.query(query) { m ->
            val info = m?.let { Dns.answer(it) }
            var e: DnsCache.Entry? = null
            if (m != null && info != null) { e = DnsCache.Entry(m, host.now(), info.ttl, info); cache.put(key, m, info) }
            if (e == null || info!!.rcode == 2) cache.get(key, true)?.let { e = it }
            val all = synchronized(open) { open.remove(key) } ?: return@query
            for (w in all) e.let { if (it == null) { host.log(Event(w.uid, w.q.name, Rules.OK)); w.send(Dns.failed(w.query, w.q)) } else finish(w.uid, w.query, w.q, it, w.send) }
        }
    }

    private fun finish(uid: Int, query: ByteArray, q: Dns.Question, e: DnsCache.Entry, send: (ByteArray) -> Unit) {
        val r = rules
        val own = r.check(uid, q.name, outside.mobile, host.now())
        if (e.info.aliases.isNotEmpty()) {
            // Eine ausdrückliche Freigabe des Namens gilt auch für das, worauf er zeigt
            if (own.reason == Reason.ALLOWED) for (a in e.info.aliases) r.checkAlias(uid, a, outside.mobile)?.let { host.log(Event(uid, q.name, it)); return send(Dns.blocked(query, q)) }
        }
        host.log(Event(uid, q.name, own))
        remember(q.name, e.info.addresses)
        send(Dns.deliver(e.message, query.u16(0), e.age(host.now()), if (r.perApp) 0 else 60))
    }

    /** Fragt den DNS zu Hause: durch den Tunnel, oder direkt, wenn das Handy im Heimnetz ist. */
    private fun homeDns(strict: Boolean, query: ByteArray, q: Dns.Question, done: (ByteArray?) -> Unit) {
        val cfg = setup.home
        // Unterwegs ohne VPN gehen Namen wie nas.fritz.box das fremde WLAN nichts an
        val stranger = !outside.atHome && rules.homeKnown
        if (cfg == null && stranger) return done(null)
        if (cfg == null || outside.atHome) return plain(outside.dns, query, done)
        val server = cfg.dns.firstOrNull { it.address.size == 4 && home4 != null } ?: cfg.dns.firstOrNull()
        if (server == null) return if (strict && '.' in q.name) upstream.query(query, done) else if (stranger) done(null) else plain(outside.dns, query, done)
        tunnelDns(server, query, 2, done)
    }

    private fun tunnelDns(server: InetAddress, query: ByteArray, tries: Int, done: (ByteArray?) -> Unit) {
        val wg = wireGuard ?: return done(null)
        val to = server.address
        val from = (if (to.size == 16) home6 else home4) ?: return done(null)
        val peer = wg.peerFor(to, 0, to.size) ?: return done(null)
        var port: Int
        val a = Asked(done)
        do { port = 20000 + (randomInt() and 0x7fff) } while (homeAsked.putIfAbsent(port, a) != null)
        val b = Packet.udp(from, port, to, 53, query, room = ROOM).copyOf(ROOM + 28 + 20 + query.size + ROOM)
        val size = (if (to.size == 16) 48 else 28) + query.size
        wg.send(peer, b, ROOM, size)
        timer.schedule({ if (homeAsked.remove(port, a)) pool.execute { if (tries > 1) tunnelDns(server, query, tries - 1, done) else done(null) } }, 2500, TimeUnit.MILLISECONDS)
    }

    /** Unverschlüsselt an den DNS des benutzten Netzes. Nur für lokale Namen und Anmeldeseiten. */
    private fun plain(servers: List<InetAddress>, query: ByteArray, done: (ByteArray?) -> Unit) {
        if (servers.isEmpty()) return done(null)
        pool.execute {
            var answer: ByteArray? = null
            for (s in servers.take(2)) try {
                host.udp().use { c ->
                    c.connect(InetSocketAddress(s, 53))
                    c.write(ByteBuffer.wrap(query))
                    val sock = c.socket()
                    sock.soTimeout = 2000
                    val d = DatagramPacket(ByteArray(4096), 4096)
                    sock.receive(d)
                    if (d.length >= 12 && d.data.u16(0) == query.u16(0)) answer = d.data.copyOf(d.length)
                }
                if (answer != null) break
            } catch (_: Exception) { }
            done(answer)
        }
    }

    companion object {
        /** Platz vor und hinter dem Paket, damit WireGuard ohne Umkopieren verschlüsseln kann. */
        const val ROOM = 64
        /** Endungen, die es im Internet nicht gibt. Sie gehören dem Netz, in dem man gerade ist. */
        private val LOCAL_ENDS = listOf(".lan", ".home.arpa", ".internal", ".intranet", ".fritz.box", ".home", ".corp", ".local", ".localdomain")
    }
}
