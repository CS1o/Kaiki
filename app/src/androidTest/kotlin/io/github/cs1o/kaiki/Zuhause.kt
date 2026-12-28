package io.github.cs1o.kaiki

import android.os.SystemClock
import io.github.cs1o.kaiki.net.Packet
import io.github.cs1o.kaiki.net.Relay
import io.github.cs1o.kaiki.net.RelayHost
import io.github.cs1o.kaiki.net.WgConfig
import io.github.cs1o.kaiki.net.WgHost
import io.github.cs1o.kaiki.net.WgPeerConfig
import io.github.cs1o.kaiki.net.WireGuard
import io.github.cs1o.kaiki.net.X25519
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketAddress
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Ein nachgestelltes Zuhause: WireGuard-Server, DNS und ein kleiner Medienserver unter 192.168.178.20.
 * Läuft im Testprogramm selbst und braucht kein Netz.
 */
class Zuhause(
    /** Zusätzliche Zeilen für beide Seiten, etwa die Verschleierung von AmneziaWG. */
    private val extra: String = "",
    port: Int = WEB,
) : AutoCloseable {
    private val timer = Executors.newScheduledThreadPool(1)
    private val pool = Executors.newCachedThreadPool()
    private val mine = X25519.newSecret()
    private val phone = X25519.newSecret()
    private val front = DatagramSocket(InetSocketAddress(HERE, 0))
    private fun fresh(): DatagramChannel = DatagramChannel.open().apply { bind(InetSocketAddress(HERE, 0)); connect(front.localSocketAddress) }
    @Volatile private var inside = fresh()
    @Volatile private var guest: SocketAddress? = null
    @Volatile private var open = true
    private val web = ServerSocket(port, 50, HERE)
    @Volatile var asked = 0
    @Volatile var wechsel = 0
    private var used = false
    /** Welche Adresse das Handy gemeint hat, je Absenderport. */
    private val wanted = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    /** Das Profil, wie es der Router ausgeben würde. */
    val profile = """
        [Interface]
        PrivateKey = ${b64(phone)}
        Address = 10.66.66.2/32
        DNS = 192.168.178.1, fritz.box
        $extra
        [Peer]
        PublicKey = ${b64(X25519.publicKey(mine))}
        AllowedIPs = 10.66.66.0/24, 192.168.178.0/24
        Endpoint = 127.0.0.1:${front.localPort}
        PersistentKeepalive = 25
    """.trimIndent()

    private val config = WgConfig.parse("""
        [Interface]
        PrivateKey = ${b64(mine)}
        Address = 10.66.66.1/24
        $extra
        [Peer]
        PublicKey = ${b64(X25519.publicKey(phone))}
        AllowedIPs = 10.66.66.2/32
        Endpoint = 127.0.0.1:${front.localPort}
    """.trimIndent())

    private val relay = Relay(object : RelayHost {
        override fun now() = SystemClock.elapsedRealtime()
        override fun tcp(): SocketChannel = SocketChannel.open()
        override fun udp(): DatagramChannel = DatagramChannel.open()
        override fun toApp(b: ByteArray, off: Int, len: Int) {
            val p = Packet()
            if (!p.parse(b, off, len)) return
            p.rewrite(p.srcAt, wanted[p.dstPort] ?: NAS)
            send(b, off, len)
        }
    }).apply { mtu = 1400 }

    private val server: WireGuard = WireGuard(config, object : WgHost {
        override fun now() = SystemClock.elapsedRealtime()
        override fun open(peer: WgPeerConfig, again: Boolean): DatagramChannel {
            // Ist das Handy länger weg, möchte der Server einen neuen Kanal und schließt dann den alten
            if (used) { inside = fresh(); wechsel++ }
            used = true
            return inside
        }
        override fun received(buf: ByteArray, off: Int, len: Int) = answer(buf, off, len)
    }, timer, pool)

    init {
        // Kleine Weiche, damit der Server das Handy unter jeder Adresse findet
        thread(isDaemon = true) {
            val p = DatagramPacket(ByteArray(4096), 4096)
            while (open) try {
                p.length = 4096
                front.receive(p)
                if (p.port == inside.socket().localPort) { val g = guest ?: continue; p.socketAddress = g; front.send(p) }
                else { guest = p.socketAddress; p.socketAddress = inside.localAddress; front.send(p) }
            } catch (_: Exception) { if (!open) break }
        }
        thread(isDaemon = true) { while (open) try { val s = web.accept(); pool.execute { serve(s) } } catch (_: Exception) { break } }
        server.start()
    }

    private fun serve(s: java.net.Socket) = s.use {
        val line = it.getInputStream().bufferedReader().readLine() ?: return@use
        val size = if ("/film" in line) 60_000_000 else HELLO.length
        val o = it.getOutputStream()
        o.write("HTTP/1.0 200 OK\r\nContent-Length: $size\r\n\r\n".toByteArray())
        if (size == HELLO.length) o.write(HELLO.toByteArray())
        else { val b = ByteArray(50_000); repeat(size / b.size) { o.write(b) } }
        o.flush()
    }

    private fun send(b: ByteArray, off: Int, len: Int) {
        val room = ByteArray(len + 64)
        b.copyInto(room, 16, off, off + len)
        server.send(server.peers[0], room, 16, len)
    }

    private fun answer(b: ByteArray, off: Int, len: Int) {
        val p = Packet()
        if (!p.parse(b, off, len) || p.v6) return
        val src = p.src()
        val dst = p.dst()
        when {
            p.proto == 1 && b[p.l4].toInt() == 8 -> {
                val r = b.copyOfRange(p.off, p.end)
                val q = p.l4 - p.off
                dst.copyInto(r, 12); src.copyInto(r, 16)
                r[q] = 0
                r[q + 2] = 0; r[q + 3] = 0
                val c = Packet.sum(r, q, r.size - q).inv()
                r[q + 2] = (c shr 8).toByte(); r[q + 3] = c.toByte()
                send(r, 0, r.size)
            }
            p.proto == 17 && p.dstPort == 53 -> {
                asked++
                val m = dns(b.copyOfRange(p.l4 + 8, p.end))
                val r = Packet.udp(dst, 53, src, p.srcPort, m)
                send(r, 0, r.size)
            }
            p.proto == 6 && (dst.contentEquals(NAS) || dst.contentEquals(FAR)) -> {
                wanted[p.srcPort] = dst 
                p.rewrite(p.dstAt, HERE.address); relay.packet(p, 0)
            }
        }
    }

    /** Kennt nur nas.fritz.box. */
    private fun dns(q: ByteArray): ByteArray {
        val known = String(q, Charsets.ISO_8859_1).contains("nas\u0005fritz\u0003box")
        val end = String(q, Charsets.ISO_8859_1).indexOf("\u0003box").let { if (it < 0) return q.copyOf(12).also { h -> h[2] = 0x81.toByte(); h[3] = 0x83.toByte(); h.fill(0, 4, 12) } else it + 9 }
        val h = q.copyOf(end)
        h[2] = 0x81.toByte(); h[3] = (if (known) 0x80 else 0x83).toByte()
        val type = q[end - 3].toInt()
        h.fill(0, 6, 12)
        if (!known || type != 1) return h
        h[7] = 1
        return h + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4) + NAS
    }

    override fun close() { open = false; server.close(); relay.close(); front.close(); web.close(); timer.shutdownNow(); pool.shutdownNow() }

    companion object {
        val HERE: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val NAS = byteArrayOf(192.toByte(), 168.toByte(), 178.toByte(), 20)
        /** Eine Adresse aus dem Übungsbereich, die es im echten Internet nicht gibt. Erreichbar ist sie nur durch den Tunnel. */
        val FAR = byteArrayOf(198.toByte(), 51, 100, 20)
        const val WEB = 8096
        const val HELLO = "Hallo von zu Hause"
    }
}
