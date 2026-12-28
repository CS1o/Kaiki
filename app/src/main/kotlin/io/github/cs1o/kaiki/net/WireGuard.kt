package io.github.cs1o.kaiki.net

import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.security.GeneralSecurityException
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Was WireGuard von außen braucht. */
interface WgHost {
    /** Millisekunden seit dem Einschalten, läuft auch im Tiefschlaf weiter. */
    fun now(): Long
    /** Offener, verbundener Kanal am VPN vorbei. Löst den Namen der Gegenstelle neu auf, wenn [fresh] gesetzt ist. */
    fun open(peer: WgPeerConfig, fresh: Boolean): DatagramChannel?
    /** Ein entschlüsseltes Paket von der Gegenstelle. */
    fun received(buf: ByteArray, off: Int, len: Int)
    fun changed() {}
}

/**
 * WireGuard, eigene Umsetzung nach der Protokollbeschreibung (wireguard.com/protocol). Auf Wunsch verschleiert, siehe [Amnezia].
 * Es gibt keinen festen Takt: Zeitgeber laufen nur, solange etwas offen ist. Ein ruhender Tunnel kostet nichts.
 */
class WireGuard(private val config: WgConfig, private val host: WgHost, private val timer: ScheduledExecutorService, private val pool: Executor) {
    private val secret = config.privateKey
    private val publicKey = X25519.publicKey(secret)
    /** Verschleierung nach AmneziaWG, sonst null. */
    private val veil = config.amnezia
    val peers = config.peers.map { Peer(it) }
    @Volatile var keepaliveOn = true
        set(v) { val was = field; field = v; if (v && !was) peers.forEach { it.wake() } }
    /** Größtes Paket im Tunnel. Aufgefüllt wird nie darüber hinaus, sonst würde das Netz es zerteilen. */
    @Volatile var mtu = 1420
    @Volatile private var closed = false

    fun start() = peers.forEach { it.reopen(true) }
    fun close() { closed = true; peers.forEach { it.close() } }
    /** Nach einem Netzwechsel: neuer Kanal, die Schlüssel bleiben gültig. Der Server merkt sich die neue Adresse von selbst. */
    fun networkChanged() = peers.forEach { it.reopen(true); it.probe() }

    fun peerFor(buf: ByteArray, at: Int, size: Int): Peer? {
        var best: Peer? = null
        var width = -1
        for (p in peers) for (c in p.config.allowed) if (c.prefix > width && c.contains(buf, at, size)) { best = p; width = c.prefix }
        return best
    }

    /**
     * Schickt ein IP-Paket los. Hinter dem Paket müssen 16 Byte zum Auffüllen frei sein.
     */
    fun send(peer: Peer, buf: ByteArray, off: Int, len: Int) = peer.send(buf, off, len)

    class Session(val mine: Int, val theirs: Int, sendKey: ByteArray, receiveKey: ByteArray, val initiator: Boolean, val born: Long) {
        val sealer = Aead(sendKey)
        val opener = Aead(receiveKey)
        var counter = 0L
        private val seen = LongArray(WINDOW / 64)
        private var top = -1L

        /** Jede Paketnummer gilt nur einmal, sonst könnte jemand alte Pakete wieder einspielen. */
        fun fresh(n: Long): Boolean {
            if (n < 0) return false
            if (n > top) {
                val from = top / 64
                val to = n / 64
                if (top < 0) seen.fill(0) else for (w in 1..minOf(to - from, seen.size.toLong())) seen[((from + w) % seen.size).toInt()] = 0
                top = n
            } else if (top - n >= WINDOW - 64) return false
            val w = ((n / 64) % seen.size).toInt()
            val bit = 1L shl (n % 64).toInt()
            if (seen[w] and bit != 0L) return false
            seen[w] = seen[w] or bit
            return true
        }
    }

    inner class Peer(val config: WgPeerConfig) {
        private val staticShared = X25519.shared(secret, config.publicKey)
        private val psk = config.presharedKey ?: ByteArray(32)
        private val mac1Key = Blake2s.hash("mac1----".toByteArray(), config.publicKey)
        private val myMac1Key = Blake2s.hash("mac1----".toByteArray(), publicKey)
        private val cookieKey = Blake2s.hash("cookie--".toByteArray(), config.publicKey)

        private val lock = Any()
        @Volatile private var channel: DatagramChannel? = null
        @Volatile private var current: Session? = null
        private var previous: Session? = null
        private var next: Session? = null

        // Laufender Handshake als Anrufer
        private var hsIndex = 0
        private var hsSecret: ByteArray? = null
        private var hsChain = EMPTY
        private var hsHash = EMPTY
        private var hsSince = 0L
        private var hsLast = -60_000L
        private var hsTries = 0
        private var lastMac1 = EMPTY
        private var cookie: ByteArray? = null
        private var cookieAt = 0L
        private var lastStamp = EMPTY
        private val waiting = ArrayDeque<ByteArray>()

        @Volatile var lastHandshake = 0L; private set
        @Volatile var sentBytes = 0L; private set
        @Volatile var receivedBytes = 0L; private set
        /** Seit wann auf ein Lebenszeichen gewartet wird, 0 heißt alles gut. */
        @Volatile var silentSince = 0L; private set
        private var lastSent = 0L
        private var lastReceived = 0L
        private var owesReply = 0L

        private val planned = AtomicBoolean()
        private var plannedAt = Long.MAX_VALUE

        val alive get() = current.let { it != null && host.now() - it.born < REJECT }
        val connecting get() = hsSecret != null

        // --- Kanal ---------------------------------------------------------------------------

        private var opening = false
        private var openAgain = false

        fun reopen(fresh: Boolean) {
            synchronized(lock) {
                if (closed) return
                if (opening) { openAgain = true; return }
                opening = true
            }
            pool.execute {
                do {
                    val c = try { host.open(config, fresh) } catch (_: Exception) { null }
                    val again: Boolean
                    synchronized(lock) {
                        again = openAgain && !closed
                        openAgain = false
                        opening = again
                        if (closed) c?.close()
                        else {
                            val old = channel
                            channel = c
                            old?.close()
                            if (c != null) {
                                Thread({ receive(c) }, "wg-empfang").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
                                if (hsSecret != null || waiting.isNotEmpty()) initiate(true)
                            }
                        }
                    }
                } while (again)
                host.changed()
            }
        }

        /** Prüft nach einem Netzwechsel sofort, ob der Tunnel noch steht, statt auf den ersten Fehler zu warten. */
        fun probe() { synchronized(lock) { if (current != null) timer.execute { keepalive() } } }

        /** Baut die Verbindung sofort auf, etwa für den Knopf „Verbindung testen“. */
        fun connect() { synchronized(lock) { initiate(false) } }

        fun close() = synchronized(lock) { channel?.close(); channel = null; current = null; previous = null; next = null; hsSecret = null; waiting.clear() }

        private fun write(b: ByteArray, off: Int, n: Int) {
            val c = channel ?: return
            try { c.write(ByteBuffer.wrap(b, off, n)) } catch (_: Exception) { /* Netz gerade weg, die Zeitgeber fangen das auf */ }
        }

        // --- Senden --------------------------------------------------------------------------

        fun send(buf: ByteArray, off: Int, len: Int) {
            val now = host.now()
            synchronized(lock) {
                val s = current
                if (s == null || now - s.born >= REJECT || s.counter >= MAX_MESSAGES) {
                    // Noch kein Schlüssel: ein paar Pakete aufheben, bis der Handshake durch ist
                    if (waiting.size >= 256) waiting.removeFirst()
                    waiting += buf.copyOfRange(off, off + len)
                    initiate(false)
                    return
                }
                transmit(s, buf, off, len, now)
                if (s.initiator && now - s.born >= REKEY) initiate(false)
            }
        }

        /** Hier entsteht das fertige Paket für das Netz. */
        private val wire = ByteArray(65536)

        private fun transmit(s: Session, buf: ByteArray, off: Int, len: Int, now: Long) {
            val usual = maxOf(0, minOf((len + 15) and 15.inv(), mtu) - len)
            // Hinter dem Paket ist nur für das übliche Auffüllen Platz
            val pad = veil?.extra(len, mtu)?.takeIf { it >= 0 }?.coerceAtMost(buf.size - off - len - 16) ?: usual
            for (i in 0 until pad) buf[off + len + i] = 0
            val n = s.counter++
            val at = veil?.dataPad ?: 0
            wire.putLe32(at, veil?.head(Amnezia.DATA) ?: 4); wire.putLe32(at + 4, s.theirs); wire.putLe64(at + 8, n)
            val size = s.sealer.seal(n, buf, off, len + pad, null, wire, at + 16)
            veil?.dress(wire)
            write(wire, 0, at + 16 + size)
            sentBytes += at + 16 + size
            lastSent = now
            owesReply = 0
            if (len > 0 && silentSince == 0L) { silentSince = now; wake(now + SILENT) }
            else if (config.keepalive > 0 && keepaliveOn) wake(now + config.keepalive * 1000L)
        }

        private fun keepalive() {
            synchronized(lock) {
                val s = current ?: return
                val now = host.now()
                if (now - s.born < REJECT) transmit(s, ByteArray(48), 16, 0, now)
            }
        }

        // --- Zeitgeber -----------------------------------------------------------------------

        /** Plant die nächste Prüfung. Ein früherer Termin bleibt bestehen. */
        fun wake(at: Long = host.now()) {
            if (closed) return
            synchronized(planned) {
                if (planned.get() && plannedAt <= at) return
                planned.set(true)
                plannedAt = at
            }
            timer.schedule({
                synchronized(planned) { if (plannedAt != at) return@schedule; planned.set(false); plannedAt = Long.MAX_VALUE }
                try { check() } catch (_: Exception) {}
            }, maxOf(0, at - host.now()), TimeUnit.MILLISECONDS)
        }

        private fun check() {
            var again = Long.MAX_VALUE
            synchronized(lock) {
                if (closed) return
                val now = host.now()
                if (hsSecret != null) {
                    if (now - hsLast >= RETRY) {
                        if (now - hsSince >= GIVE_UP) { hsSecret = null; hsTries = 0; silentSince = 0; waiting.clear(); host.changed() }
                        else initiate(true)
                    }
                    if (hsSecret != null) again = hsLast + RETRY + 50
                }
                if (owesReply != 0L) {
                    if (now - owesReply >= PASSIVE) { owesReply = 0; keepalive() } else again = minOf(again, owesReply + PASSIVE)
                }
                if (silentSince != 0L) {
                    if (now - silentSince >= SILENT) { if (hsSecret == null) { initiate(false); again = minOf(again, hsLast + RETRY + 50) } }
                    else again = minOf(again, silentSince + SILENT)
                }
                val s = current
                if (s != null && now - s.born >= REJECT * 3) { current = null; previous = null; next = null }
                if (config.keepalive > 0 && keepaliveOn && channel != null) {
                    val due = maxOf(lastSent, lastReceived) + config.keepalive * 1000L
                    if (now >= due) { if (alive) { keepalive(); again = minOf(again, now + config.keepalive * 1000L) } else if (hsSecret == null) initiate(false) }
                    else again = minOf(again, due)
                }
            }
            if (again != Long.MAX_VALUE) wake(again)
        }

        // --- Handshake -----------------------------------------------------------------------

        private fun initiate(retry: Boolean) {
            val now = host.now()
            if (now - hsLast < RETRY && !(retry && now - hsLast >= 300)) { wake(hsLast + RETRY + 50); return }
            if (channel == null) { hsLast = now; hsSecret = null; reopen(true); return }
            if (hsSecret == null) { hsSince = now; hsTries = 0 }
            hsTries++
            // Keine Antwort: vielleicht hat zu Hause die Internetadresse gewechselt
            if (hsTries == 3 || hsTries % 6 == 0) { hsLast = now; if (hsSecret == null) hsSecret = X25519.newSecret(); reopen(true); wake(now + RETRY + 50); return }
            hsLast = now
            val eph = X25519.newSecret()
            val ephPub = X25519.publicKey(eph)
            var ck = Blake2s.hash(CONSTRUCTION)
            var h = Blake2s.hash(Blake2s.hash(ck, IDENTIFIER), config.publicKey)
            ck = Blake2s.kdf(ck, ephPub, 1)[0]
            h = Blake2s.hash(h, ephPub)
            var k = Blake2s.kdf(ck, X25519.shared(eph, config.publicKey), 2); ck = k[0]
            val sealedStatic = Aead.sealed(k[1], 0, publicKey, h)
            h = Blake2s.hash(h, sealedStatic)
            k = Blake2s.kdf(ck, staticShared, 2); ck = k[0]
            val sealedTime = Aead.sealed(k[1], 0, timestamp(), h)
            h = Blake2s.hash(h, sealedTime)
            val index = randomInt()
            val m = ByteArray(148)
            m.putLe32(0, veil?.head(Amnezia.CALL) ?: 1); m.putLe32(4, index)
            ephPub.copyInto(m, 8); sealedStatic.copyInto(m, 40); sealedTime.copyInto(m, 88)
            macs(m, 116)
            hsIndex = index; hsSecret = eph; hsChain = ck; hsHash = h
            veil?.decoys()?.forEach { write(it, 0, it.size); sentBytes += it.size }
            deliver(Amnezia.CALL, m)
            wake(now + RETRY + 50)
            host.changed()
        }

        private fun deliver(kind: Int, m: ByteArray) {
            val b = veil?.wrap(kind, m) ?: m
            write(b, 0, b.size)
            sentBytes += b.size
        }

        private fun macs(m: ByteArray, at: Int) {
            lastMac1 = Blake2s.hash(m.copyOf(at), key = mac1Key, size = 16)
            lastMac1.copyInto(m, at)
            val c = cookie
            if (c != null && host.now() - cookieAt < 120_000) Blake2s.hash(m.copyOf(at + 16), key = c, size = 16).copyInto(m, at + 16)
        }

        private fun onResponse(b: ByteArray) {
            val eph = hsSecret ?: return
            if (b.le32(8) != hsIndex) return
            val theirs = b.copyOfRange(12, 44)
            var ck = Blake2s.kdf(hsChain, theirs, 1)[0]
            var h = Blake2s.hash(hsHash, theirs)
            ck = Blake2s.kdf(ck, X25519.shared(eph, theirs), 1)[0]
            ck = Blake2s.kdf(ck, X25519.shared(secret, theirs), 1)[0]
            val k = Blake2s.kdf(ck, psk, 3)
            h = Blake2s.hash(h, k[1])
            Aead.opened(k[2], 0, b.copyOfRange(44, 60), h)
            val t = Blake2s.kdf(k[0], EMPTY, 2)
            val now = host.now()
            previous = current
            next = null
            current = Session(hsIndex, b.le32(4), t[0], t[1], true, now)
            hsSecret = null; hsTries = 0
            silentSince = 0
            lastHandshake = now
            val s = current!!
            if (waiting.isEmpty()) transmit(s, ByteArray(48), 16, 0, now)
            while (waiting.isNotEmpty()) {
                val p = waiting.removeFirst()
                val room = ByteArray(p.size + 48)
                p.copyInto(room, 16)
                transmit(s, room, 16, p.size, now)
            }
            host.changed()
        }

        /** Der Server ruft an, etwa weil er Daten hat und sein Schlüssel abgelaufen ist. */
        private fun onInitiation(b: ByteArray) {
            val eph = b.copyOfRange(8, 40)
            var ck = Blake2s.hash(CONSTRUCTION)
            var h = Blake2s.hash(Blake2s.hash(ck, IDENTIFIER), publicKey)
            ck = Blake2s.kdf(ck, eph, 1)[0]
            h = Blake2s.hash(h, eph)
            var k = Blake2s.kdf(ck, X25519.shared(secret, eph), 2); ck = k[0]
            val sealedStatic = b.copyOfRange(40, 88)
            if (!same(Aead.opened(k[1], 0, sealedStatic, h), config.publicKey)) return
            h = Blake2s.hash(h, sealedStatic)
            k = Blake2s.kdf(ck, staticShared, 2); ck = k[0]
            val sealedTime = b.copyOfRange(88, 116)
            val stamp = Aead.opened(k[1], 0, sealedTime, h)
            h = Blake2s.hash(h, sealedTime)
            if (lastStamp.isNotEmpty() && compare(stamp, lastStamp) <= 0) return
            lastStamp = stamp

            val mine = X25519.newSecret()
            val minePub = X25519.publicKey(mine)
            ck = Blake2s.kdf(ck, minePub, 1)[0]
            h = Blake2s.hash(h, minePub)
            ck = Blake2s.kdf(ck, X25519.shared(mine, eph), 1)[0]
            ck = Blake2s.kdf(ck, X25519.shared(mine, config.publicKey), 1)[0]
            val p = Blake2s.kdf(ck, psk, 3)
            h = Blake2s.hash(h, p[1])
            val m = ByteArray(92)
            val index = randomInt()
            m.putLe32(0, veil?.head(Amnezia.ANSWER) ?: 2); m.putLe32(4, index); m.putLe32(8, b.le32(4))
            minePub.copyInto(m, 12)
            Aead.sealed(p[2], 0, EMPTY, h).copyInto(m, 44)
            macs(m, 60)
            val t = Blake2s.kdf(p[0], EMPTY, 2)
            next = Session(index, b.le32(4), t[1], t[0], false, host.now())
            deliver(Amnezia.ANSWER, m)
        }

        private fun compare(a: ByteArray, b: ByteArray): Int { for (i in a.indices) { val d = a.u8(i) - b.u8(i); if (d != 0) return d }; return 0 }

        // --- Empfangen -----------------------------------------------------------------------

        private fun receive(c: DatagramChannel) {
            val buf = ByteArray(65536)
            val out = ByteArray(65536)
            val bb = ByteBuffer.wrap(buf)
            while (c.isOpen && channel === c) {
                val n = try { bb.clear(); c.read(bb) } catch (_: java.net.PortUnreachableException) {
                    try { Thread.sleep(200) } catch (_: InterruptedException) { return }
                    continue
                } catch (_: Exception) { return }
                if (n < 32) continue
                try { handle(buf, n, out) } catch (_: GeneralSecurityException) { /* nicht für uns oder beschädigt */ }
            }
        }

        private fun handle(b: ByteArray, n: Int, out: ByteArray) {
            val found = veil?.unwrap(b, n) ?: (b.le32(0) - 1).let { if (it in 0..3 && (if (it == Amnezia.DATA) n >= 32 else n == Amnezia.SIZES[it])) it shl 16 else -1 }
            if (found < 0) return
            val kind = found ushr 16
            val at = found and 0xffff
            if (kind == Amnezia.DATA) return data(b, at, n, out)
            val m = b.copyOfRange(at, at + Amnezia.SIZES[kind])
            when (kind) {
                Amnezia.CALL, Amnezia.ANSWER -> {
                    if (!same(Blake2s.hash(m.copyOf(m.size - 32), key = myMac1Key, size = 16), m.copyOfRange(m.size - 32, m.size - 16))) return
                    receivedBytes += n
                    synchronized(lock) { if (kind == Amnezia.CALL) onInitiation(m) else onResponse(m) }
                }
                else -> synchronized(lock) {
                    if (m.le32(4) == hsIndex && lastMac1.isNotEmpty()) {
                        cookie = Aead.openedX(cookieKey, m.copyOfRange(8, 32), m.copyOfRange(32, 64), lastMac1)
                        cookieAt = host.now()
                        hsLast = 0
                        wake()
                    }
                }
            }
        }

        private fun data(b: ByteArray, at: Int, n: Int, out: ByteArray) {
            val index = b.le32(at + 4)
            val s = current?.takeIf { it.mine == index } ?: synchronized(lock) { previous?.takeIf { it.mine == index } ?: next?.takeIf { it.mine == index } } ?: return
            val now = host.now()
            if (now - s.born >= REJECT) return
            val counter = b.le64(at + 8)
            val size = synchronized(s.opener) {
                val got = s.opener.open(counter, b, at + 16, n - at - 16, null, out, 16)
                if (!s.fresh(counter)) return
                got
            }
            receivedBytes += n
            lastReceived = now
            silentSince = 0
            if (s === next) synchronized(lock) {
                // Erst jetzt ist sicher, dass die Gegenseite denselben Schlüssel hat
                if (s === next) {
                    previous = current; current = s; next = null; lastHandshake = now
                    while (waiting.isNotEmpty()) { val p = waiting.removeFirst(); val room = ByteArray(p.size + 48); p.copyInto(room, 16); transmit(s, room, 16, p.size, now) }
                    hsSecret = null
                    host.changed()
                }
            }
            if (s.initiator && now - s.born >= REJECT - PASSIVE - RETRY) synchronized(lock) { initiate(false) }
            if (size == 0) return
            if (owesReply == 0L) { owesReply = now; wake(now + PASSIVE) }
            // Nur Absender annehmen, die laut Profil zu dieser Gegenstelle gehören
            val v6 = out.u8(16) shr 4 == 6
            if (size < 20 || (v6 && size < 40)) return
            if (config.allowed.none { it.contains(out, if (v6) 24 else 28, if (v6) 16 else 4) }) return
            host.received(out, 16, size)
        }
    }

    companion object {
        private val CONSTRUCTION = "Noise_IKpsk2_25519_ChaChaPoly_BLAKE2s".toByteArray()
        private val IDENTIFIER = "WireGuard v1 zx2c4 Jason@zx2c4.com".toByteArray()
        const val WINDOW = 8192
        const val REKEY = 120_000L
        const val REJECT = 180_000L
        const val RETRY = 5_000L
        const val GIVE_UP = 90_000L
        const val PASSIVE = 10_000L
        const val SILENT = 15_000L
        const val MAX_MESSAGES = 1L shl 60

        /** Zeitstempel TAI64N, auf 16 ms gerundet, damit er nichts über das Handy verrät. */
        private fun timestamp(): ByteArray {
            val ms = System.currentTimeMillis()
            val b = ByteArray(12)
            val s = 4611686018427387914L + ms / 1000
            b.put32(0, s ushr 32); b.put32(4, s and 0xffffffffL)
            b.put32(8, ((ms % 1000) * 1_000_000) and 0xFF000000L)
            return b
        }
    }
}
