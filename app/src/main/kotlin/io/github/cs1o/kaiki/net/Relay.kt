package io.github.cs1o.kaiki.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentLinkedQueue

interface RelayHost {
    fun now(): Long
    fun tcp(): SocketChannel
    fun udp(): DatagramChannel
    /** Fertiges IP-Paket an die App. */
    fun toApp(b: ByteArray, off: Int, len: Int)
}

/**
 * Reicht Verbindungen von Apps über gewöhnliche Sockets weiter. Gebraucht wird das im Vollbetrieb und wenn das
 * fremde WLAN denselben Adressbereich hat wie das Heimnetz.
 *
 * Zur App hin wird TCP selbst gesprochen. Der Weg dorthin ist der eigene Arbeitsspeicher, deshalb genügt eine
 * schlanke Umsetzung: Pakete kommen in Reihenfolge an, verloren geht praktisch nichts.
 */
class Relay(private val host: RelayHost) {
    private val selector = Selector.open()
    private val tcp = HashMap<FlowKey, Tcp>()
    private val udp = HashMap<FlowKey, Udp>()
    private val jobs = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var running = true
    @Volatile var mtu = 1500
    private val io = ByteBuffer.allocateDirect(65536)
    private val thread = Thread(::loop, "umleitung").apply { isDaemon = true; start() }

    val count get() = tcp.size + udp.size

    fun close() { running = false; selector.wakeup() }
    /** Netzwechsel: alles trennen, die Apps verbinden sich sofort neu. */
    fun reset() = post { tcp.values.toList().forEach { it.abort() }; udp.values.toList().forEach { it.close() } }
    /** Trennt Verbindungen, für die sich die Regeln geändert haben. */
    fun drop(which: (Int) -> Boolean) = post { tcp.values.filter { which(it.uid) }.forEach { it.abort() }; udp.values.filter { which(it.uid) }.forEach { it.close() } }

    private fun post(job: () -> Unit) { jobs += job; selector.wakeup() }

    /** Nimmt ein Paket der App entgegen. Der Inhalt wird kopiert, der Puffer gehört danach wieder dem Aufrufer. */
    fun packet(p: Packet, uid: Int) {
        val copy = p.buf.copyOfRange(p.off, p.end)
        post {
            val q = Packet()
            if (q.parse(copy, 0, copy.size)) if (q.proto == TCP) onTcp(q, uid) else if (q.proto == UDP) onUdp(q, uid)
        }
    }

    private fun loop() {
        var sweep = host.now() + SWEEP
        while (running) {
            try {
                val busy = tcp.isNotEmpty() || udp.isNotEmpty()
                val retry = tcp.values.any { it.pendingAck }
                if (jobs.isEmpty()) selector.select(if (retry) RESEND else if (busy) SWEEP else 0L) else selector.selectNow()
                while (true) (jobs.poll() ?: break)()
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val k = it.next()
                    it.remove()
                    if (!k.isValid) continue
                    when (val c = k.attachment()) { is Tcp -> c.ready(k); is Udp -> c.ready() }
                }
                val now = host.now()
                if (retry) tcp.values.toList().forEach { it.resend(now) }
                if (now >= sweep) {
                    sweep = now + SWEEP
                    tcp.values.filter { now - it.last > it.patience }.forEach { it.abort() }
                    udp.values.filter { now - it.last > it.patience }.forEach { it.close() }
                }
            } catch (_: Exception) { }
        }
        tcp.values.toList().forEach { it.abort() }
        udp.values.toList().forEach { it.close() }
        selector.close()
    }

    // --- UDP ---------------------------------------------------------------------------------

    private inner class Udp(val key: FlowKey, val uid: Int, val app: ByteArray, val appPort: Int, val dst: ByteArray, val dstPort: Int, val channel: DatagramChannel) {
        var last = host.now()
        var answers = 0
        val patience get() = if (answers > 1) 120_000L else 30_000L
        fun ready() {
            repeat(64) {
                io.clear()
                val n = try { channel.read(io) } catch (_: Exception) { close(); return }
                if (n <= 0) return
                last = host.now(); answers++
                io.flip()
                val data = ByteArray(n)
                io.get(data)
                val b = Packet.udp(dst, dstPort, app, appPort, data)
                host.toApp(b, 0, b.size)
            }
        }
        fun close() { udp.remove(key); try { channel.close() } catch (_: Exception) {} }
    }

    private fun onUdp(p: Packet, uid: Int) {
        val k = p.key(FlowKey())
        val u = udp[k] ?: run {
            if (udp.size >= 600) udp.values.minByOrNull { it.last }?.close()
            val c = try { host.udp() } catch (_: Exception) { return }
            try {
                c.configureBlocking(false)
                c.connect(InetSocketAddress(InetAddress.getByAddress(p.dst()), p.dstPort))
                val n = Udp(k, uid, p.src(), p.srcPort, p.dst(), p.dstPort, c)
                c.register(selector, SelectionKey.OP_READ, n)
                udp[k] = n
                n
            } catch (_: Exception) { c.close(); Packet.refuse(p)?.let { host.toApp(it, 0, it.size) }; return }
        }
        u.last = host.now()
        val size = minOf(p.end - p.l4, p.buf.u16(p.l4 + 4)) - 8
        if (size < 0) return
        try { u.channel.write(ByteBuffer.wrap(p.buf, p.l4 + 8, size)) } catch (_: Exception) { u.close() }
    }

    // --- TCP ---------------------------------------------------------------------------------

    private class Segment(val seq: Int, val packet: ByteArray, val size: Int, var at: Long)

    private inner class Tcp(val key: FlowKey, val uid: Int, val app: ByteArray, val appPort: Int, val dst: ByteArray, val dstPort: Int, val channel: SocketChannel) {
        var last = host.now()
        lateinit var sk: SelectionKey
        private var open = false
        private var gone = false
        // Richtung App -> Server
        private var rcvNext = 0
        private val out = ArrayDeque<ByteBuffer>()
        private var queued = 0
        private var appDone = false
        private var closedOut = false
        private var shut = 0
        // Richtung Server -> App
        private var sndNext = randomInt()
        private var sndAcked = sndNext
        private var window = 0
        private var scale = 0
        private var mss = 1200
        private var useScale = false
        private var serverDone = false
        private var finSent = false
        private val unacked = ArrayDeque<Segment>()
        private var dupes = 0
        /** Es ging etwas verloren, etwa weil der Empfangspuffer der App voll war. Bis hierhin wird der Reihe nach wiederholt. */
        private var repairing = false
        private var repairTo = 0
        private var wait = RESEND

        val pendingAck get() = unacked.isNotEmpty()
        val patience get() = if (!open) 30_000L else if (serverDone || appDone) 60_000L else 3_600_000L * 2
        private val head = if (app.size == 4) 40 else 60

        fun begin(p: Packet) {
            rcvNext = (p.buf.u32(p.l4 + 4) + 1).toInt()
            window = p.buf.u16(p.l4 + 14)
            val stop = minOf(p.end, p.l4 + (p.buf.u8(p.l4 + 12) shr 4) * 4)
            var o = p.l4 + 20
            while (o < stop) when (val t = p.buf.u8(o)) {
                0 -> break
                1 -> o++
                else -> {
                    if (o + 1 >= stop) break
                    val n = p.buf.u8(o + 1)
                    if (n < 2) break
                    if (t == 2 && n == 4) mss = p.buf.u16(o + 2)
                    if (t == 3 && n == 3) { scale = minOf(p.buf.u8(o + 2), 14); useScale = true }
                    o += n
                }
            }
            mss = minOf(mss, mtu - head).coerceAtLeast(500)
        }

        fun ready(k: SelectionKey) {
            try {
                if (k.isConnectable && channel.finishConnect()) connected()
                if (k.isValid && k.isReadable) pull()
                if (k.isValid && k.isWritable) push()
            } catch (_: Exception) { abort() }
        }

        fun connected() {
            open = true
            // Verbindungsannahme geht erst jetzt an die App, damit sie einen echten Fehlschlag auch als solchen sieht
            val opt = if (useScale) 8 else 4
            val b = ByteArray(head + opt)
            write(b, SYN or ACK, sndNext, opt)
            b.put16(head - 20 + 20, 0x0204); b.put16(head + 2, mtu - head)
            if (useScale) { b[head + 4] = 1; b[head + 5] = 3; b[head + 6] = 3; b[head + 7] = SCALE.toByte() }
            b[head - 20 + 12] = ((20 + opt) / 4 shl 4).toByte()
            seal(b)
            sndNext++
            unacked += Segment(sndNext - 1, b, 1, host.now())
            host.toApp(b, 0, b.size)
            interest()
        }

        private val room get() = (LIMIT - queued).coerceAtLeast(0)

        /** Kopf eines Pakets an die App. Prüfsumme kommt zum Schluss in [seal]. */
        private fun write(b: ByteArray, flags: Int, seq: Int, body: Int) {
            Packet.header(b, 0, dst, app, TCP, 20 + body)
            val t = head - 20
            b.put16(t, dstPort); b.put16(t + 2, appPort)
            b.put32(t + 4, seq.toLong() and 0xffffffffL); b.put32(t + 8, rcvNext.toLong() and 0xffffffffL)
            b[t + 12] = 0x50; b[t + 13] = flags.toByte()
            b.put16(t + 14, if (flags and SYN != 0) minOf(room, 65535) else if (useScale) minOf(room shr SCALE, 65535) else minOf(room, 65535))
        }
        private fun seal(b: ByteArray) { val t = head - 20; b.put16(t + 16, 0); b.put16(t + 16, Packet.checksum(b, t, b.size - t, dst, app, TCP)) }
        private fun control(flags: Int, seq: Int = sndNext) { val b = ByteArray(head); write(b, flags, seq, 0); seal(b); host.toApp(b, 0, b.size) }

        fun packet(p: Packet) {
            last = host.now()
            val f = p.tcpFlags
            val t = p.l4
            val seq = p.buf.u32(t + 4).toInt()
            if (f and RST != 0) { if (seq - rcvNext in 0..LIMIT) finish(); return }
            if (f and SYN != 0) { if (open) unacked.firstOrNull()?.let { host.toApp(it.packet, 0, it.packet.size) }; return }
            if (!open) return
            if (f and ACK != 0) {
                val ack = p.buf.u32(t + 8).toInt()
                val win = p.buf.u16(t + 14) shl scale
                val body = p.end - t - (p.buf.u8(t + 12) shr 4) * 4
                if (ack - sndAcked > 0 && ack - sndNext <= 0) {
                    sndAcked = ack; dupes = 0
                    while (unacked.isNotEmpty() && unacked.first().let { it.seq + it.size - ack <= 0 }) unacked.removeFirst()
                    shut = 0; wait = RESEND
                    if (repairing) if (ack - repairTo >= 0) repairing = false else again()
                } else if (ack == sndAcked && body == 0 && win == window && unacked.isNotEmpty() && f and FIN == 0 && ++dupes == 3) {
                    if (!repairing) { repairing = true; repairTo = sndNext; again() }
                }
                window = win
            }
            val start = t + (p.buf.u8(t + 12) shr 4) * 4
            var n = p.end - start
            var from = start
            val late = rcvNext - seq
            if (late > 0) { val skip = minOf(late, n); from += skip; n -= skip }
            var answer = false
            if (n > 0) {
                answer = true
                if (late >= 0 && !appDone && n <= room) {
                    rcvNext += n
                    val bb = ByteBuffer.wrap(p.buf, from, n)
                    if (out.isEmpty()) { try { channel.write(bb) } catch (_: Exception) { return abort() } }
                    if (bb.hasRemaining()) { out += bb; queued += bb.remaining() }
                }
            }
            if (f and FIN != 0 && !appDone && seq + (p.end - start) == rcvNext) { rcvNext++; appDone = true; answer = true }
            if (answer) control(ACK)
            if (appDone && out.isEmpty()) endOut()
            if (finSent && sndAcked == sndNext && appDone && closedOut) return finish()
            pull()
            interest()
        }

        private fun endOut() { if (!closedOut) { closedOut = true; try { channel.shutdownOutput() } catch (_: Exception) {} } }

        private fun push() {
            val was = room
            while (out.isNotEmpty()) {
                val b = out.first()
                val n = channel.write(b)
                queued -= n
                if (b.hasRemaining()) break
                out.removeFirst()
            }
            if (was < LIMIT / 4 && room >= LIMIT / 2) control(ACK)
            if (appDone && out.isEmpty()) endOut()
            interest()
        }

        private fun free() = window - (sndNext - sndAcked)

        /** Holt Daten vom Server, aber nur so viele, wie die App gerade annehmen kann. */
        private fun pull() {
            if (!open || serverDone) return
            var rounds = 0
            while (rounds++ < 4) {
                val space = free()
                if (space <= 0 || (space < minOf(mss, 1000) && unacked.isNotEmpty())) break
                io.clear()
                io.limit(minOf(io.capacity(), space))
                val n = channel.read(io)
                if (n < 0) { serverDone = true; finSent = true; val seq = sndNext++; val b = ByteArray(head); write(b, FIN or ACK, seq, 0); seal(b); unacked += Segment(seq, b, 1, host.now()); host.toApp(b, 0, b.size); break }
                if (n == 0) break
                last = host.now()
                io.flip()
                while (io.hasRemaining()) {
                    val size = minOf(io.remaining(), mss)
                    val b = ByteArray(head + size)
                    write(b, if (io.remaining() == size) ACK or PSH else ACK, sndNext, size)
                    io.get(b, head, size)
                    seal(b)
                    unacked += Segment(sndNext, b, size, last)
                    sndNext += size
                    host.toApp(b, 0, b.size)
                }
            }
            interest()
        }

        private fun again() { unacked.firstOrNull()?.let { it.at = host.now(); host.toApp(it.packet, 0, it.packet.size) } }

        fun resend(now: Long) {
            val s = unacked.firstOrNull() ?: return
            if (now - s.at < wait) return
            if (++shut > 12) return abort()
            wait = minOf(wait * 2, 5000L)
            repairing = true
            repairTo = sndNext
            again()
        }

        fun interest() {
            if (gone || !sk.isValid) return
            var ops = 0
            if (!open) ops = SelectionKey.OP_CONNECT
            else {
                if (!serverDone && free().let { it >= minOf(mss, 1000) || (it > 0 && unacked.isEmpty()) }) ops = ops or SelectionKey.OP_READ
                if (out.isNotEmpty()) ops = ops or SelectionKey.OP_WRITE
            }
            if (sk.interestOps() != ops) sk.interestOps(ops)
        }

        fun abort() { if (!gone) control(RST or ACK); finish() }
        private fun finish() { gone = true; tcp.remove(key); try { channel.close() } catch (_: Exception) {} }
    }

    private fun onTcp(p: Packet, uid: Int) {
        val k = p.key(FlowKey())
        val f = p.tcpFlags
        val c = tcp[k]
        if (c != null) return c.packet(p)
        if (f and SYN == 0 || f and ACK != 0) { Packet.refuse(p)?.let { host.toApp(it, 0, it.size) }; return }
        val ch = try { host.tcp() } catch (_: Exception) { return }
        val n = Tcp(k, uid, p.src(), p.srcPort, p.dst(), p.dstPort, ch)
        n.begin(p)
        try {
            ch.configureBlocking(false)
            ch.socket().tcpNoDelay = true
            tcp[k] = n
            val now = ch.connect(InetSocketAddress(InetAddress.getByAddress(p.dst()), p.dstPort))
            n.sk = ch.register(selector, if (now) 0 else SelectionKey.OP_CONNECT, n)
            if (now) n.connected()
        } catch (_: Exception) { n.abort() }
    }

    companion object {
        private const val SWEEP = 30_000L
        private const val RESEND = 250L
        private const val LIMIT = 512 * 1024
        private const val SCALE = 5
        private const val FIN = Packet.FIN
        private const val SYN = Packet.SYN
        private const val RST = Packet.RST
        private const val PSH = Packet.PSH
        private const val ACK = Packet.ACK
    }
}
