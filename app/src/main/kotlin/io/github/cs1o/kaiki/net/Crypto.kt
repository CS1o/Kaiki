package io.github.cs1o.kaiki.net

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()
fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)
fun randomInt(): Int = random.nextInt()
fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

fun ByteArray.le32(o: Int): Int =
    (this[o].toInt() and 255) or ((this[o + 1].toInt() and 255) shl 8) or ((this[o + 2].toInt() and 255) shl 16) or (this[o + 3].toInt() shl 24)
fun ByteArray.le64(o: Int): Long = (le32(o).toLong() and 0xffffffffL) or (le32(o + 4).toLong() shl 32)
fun ByteArray.putLe32(o: Int, v: Int) { for (i in 0..3) this[o + i] = (v ushr (8 * i)).toByte() }
fun ByteArray.putLe64(o: Int, v: Long) { for (i in 0..7) this[o + i] = (v ushr (8 * i)).toByte() }
fun ByteArray.u8(o: Int): Int = this[o].toInt() and 255
fun ByteArray.u16(o: Int): Int = (u8(o) shl 8) or u8(o + 1)
fun ByteArray.u32(o: Int): Long = (u16(o).toLong() shl 16) or u16(o + 2).toLong()
fun ByteArray.put16(o: Int, v: Int) { this[o] = (v ushr 8).toByte(); this[o + 1] = v.toByte() }
fun ByteArray.put32(o: Int, v: Long) { put16(o, (v ushr 16).toInt() and 0xffff); put16(o + 2, v.toInt() and 0xffff) }

/** BLAKE2s nach RFC 7693. WireGuard braucht es nur beim Handshake, Android bringt es nicht mit. */
object Blake2s {
    private val IV = intArrayOf(0x6A09E667, 0xBB67AE85.toInt(), 0x3C6EF372, 0xA54FF53A.toInt(), 0x510E527F, 0x9B05688C.toInt(), 0x1F83D9AB, 0x5BE0CD19)
    private val SIGMA = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15), intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
        intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4), intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
        intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13), intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
        intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11), intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
        intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5), intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
    )

    fun hash(vararg parts: ByteArray, key: ByteArray = EMPTY, size: Int = 32): ByteArray {
        val h = IV.copyOf()
        h[0] = h[0] xor 0x01010000 xor (key.size shl 8) xor size
        val start = if (key.isEmpty()) 0 else 64
        val data = ByteArray(start + parts.sumOf { it.size })
        key.copyInto(data)
        var at = start
        for (p in parts) { p.copyInto(data, at); at += p.size }
        val block = ByteArray(64)
        val m = IntArray(16)
        val v = IntArray(16)
        val blocks = maxOf(1, (data.size + 63) / 64)
        for (b in 0 until blocks) {
            val end = minOf(data.size, (b + 1) * 64)
            block.fill(0)
            data.copyInto(block, 0, b * 64, end)
            for (i in 0..15) m[i] = block.le32(i * 4)
            for (i in 0..7) { v[i] = h[i]; v[i + 8] = IV[i] }
            v[12] = v[12] xor end
            if (b == blocks - 1) v[14] = v[14].inv()
            for (r in SIGMA) {
                mix(v, 0, 4, 8, 12, m[r[0]], m[r[1]]); mix(v, 1, 5, 9, 13, m[r[2]], m[r[3]])
                mix(v, 2, 6, 10, 14, m[r[4]], m[r[5]]); mix(v, 3, 7, 11, 15, m[r[6]], m[r[7]])
                mix(v, 0, 5, 10, 15, m[r[8]], m[r[9]]); mix(v, 1, 6, 11, 12, m[r[10]], m[r[11]])
                mix(v, 2, 7, 8, 13, m[r[12]], m[r[13]]); mix(v, 3, 4, 9, 14, m[r[14]], m[r[15]])
            }
            for (i in 0..7) h[i] = h[i] xor v[i] xor v[i + 8]
        }
        val out = ByteArray(32)
        for (i in 0..7) out.putLe32(i * 4, h[i])
        return if (size == 32) out else out.copyOf(size)
    }

    private fun mix(v: IntArray, a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        v[a] += v[b] + x; v[d] = (v[d] xor v[a]).rotateRight(16)
        v[c] += v[d]; v[b] = (v[b] xor v[c]).rotateRight(12)
        v[a] += v[b] + y; v[d] = (v[d] xor v[a]).rotateRight(8)
        v[c] += v[d]; v[b] = (v[b] xor v[c]).rotateRight(7)
    }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val k = key.copyOf(64)
        val inner = ByteArray(64) { (k[it].toInt() xor 0x36).toByte() }
        val outer = ByteArray(64) { (k[it].toInt() xor 0x5c).toByte() }
        return hash(outer, hash(inner, *parts))
    }

    /** Schlüsselableitung wie in der WireGuard-Beschreibung (HKDF mit BLAKE2s). */
    fun kdf(chain: ByteArray, input: ByteArray, n: Int): Array<ByteArray> {
        val prk = hmac(chain, input)
        var last = EMPTY
        return Array(n) { last = hmac(prk, last, byteArrayOf((it + 1).toByte())); last }
    }
}

val EMPTY = ByteArray(0)

/**
 * X25519 nach RFC 7748. Android bietet es erst ab Version 13 an, deshalb hier selbst gerechnet.
 * Der Rechenweg folgt TweetNaCl, das gemeinfrei ist (https://tweetnacl.cr.yp.to/).
 */
object X25519 {
    private val BASE = ByteArray(32).also { it[0] = 9 }
    private val A24 = LongArray(16).also { it[0] = 0xDB41; it[1] = 1 }

    fun publicKey(secret: ByteArray) = shared(secret, BASE)
    fun newSecret() = randomBytes(32).also { it[0] = (it[0].toInt() and 248).toByte(); it[31] = (it[31].toInt() and 127 or 64).toByte() }

    private fun carry(o: LongArray) {
        for (i in 0..15) {
            o[i] += 65536L
            val c = o[i] shr 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
            o[i] -= c shl 16
        }
    }
    private fun mul(o: LongArray, a: LongArray, b: LongArray, t: LongArray) {
        t.fill(0)
        for (i in 0..15) { val x = a[i]; for (j in 0..15) t[i + j] += x * b[j] }
        for (i in 0..14) t[i] += 38 * t[i + 16]
        for (i in 0..15) o[i] = t[i]
        carry(o); carry(o)
    }
    private fun add(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] + b[i] }
    private fun sub(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] - b[i] }
    private fun swap(p: LongArray, q: LongArray, bit: Int) {
        val c = -bit.toLong()
        for (i in 0..15) { val t = c and (p[i] xor q[i]); p[i] = p[i] xor t; q[i] = q[i] xor t }
    }

    fun shared(secret: ByteArray, point: ByteArray): ByteArray {
        val z = secret.copyOf()
        z[0] = (z[0].toInt() and 248).toByte()
        z[31] = (z[31].toInt() and 127 or 64).toByte()
        val x = LongArray(16) { point.u8(2 * it).toLong() + (point.u8(2 * it + 1).toLong() shl 8) }
        x[15] = x[15] and 0x7fff
        val t = LongArray(31)
        val a = LongArray(16).also { it[0] = 1 }
        val b = x.copyOf()
        val c = LongArray(16)
        val d = LongArray(16).also { it[0] = 1 }
        val e = LongArray(16)
        val f = LongArray(16)
        for (i in 254 downTo 0) {
            val r = (z[i shr 3].toInt() ushr (i and 7)) and 1
            swap(a, b, r); swap(c, d, r)
            add(e, a, c); sub(a, a, c); add(c, b, d); sub(b, b, d)
            mul(d, e, e, t); mul(f, a, a, t); mul(a, c, a, t); mul(c, b, e, t)
            add(e, a, c); sub(a, a, c); mul(b, a, a, t); sub(c, d, f)
            mul(a, c, A24, t); add(a, a, d); mul(c, c, a, t); mul(a, d, f, t)
            mul(d, b, x, t); mul(b, e, e, t)
            swap(a, b, r); swap(c, d, r)
        }
        val inv = c.copyOf()
        for (i in 253 downTo 0) { mul(inv, inv, inv, t); if (i != 2 && i != 4) mul(inv, inv, c, t) }
        val o = LongArray(16)
        mul(o, a, inv, t)
        carry(o); carry(o); carry(o)
        val m = LongArray(16)
        repeat(2) {
            m[0] = o[0] - 0xffed
            for (i in 1..14) { m[i] = o[i] - 0xffff - ((m[i - 1] shr 16) and 1); m[i - 1] = m[i - 1] and 0xffff }
            m[15] = o[15] - 0x7fff - ((m[14] shr 16) and 1)
            val borrow = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xffff
            swap(o, m, 1 - borrow)
        }
        return ByteArray(32) { (o[it / 2] shr (8 * (it and 1))).toByte() }
    }
}

/** ChaCha20-Poly1305 aus Android selbst (dort in schnellem Maschinencode). Ein Objekt je Richtung und Thread. */
class Aead(key: ByteArray) {
    private val spec = SecretKeySpec(key, "ChaCha20")
    private val cipher: Cipher = try {
        Cipher.getInstance("ChaCha20/Poly1305/NoPadding")
    } catch (_: java.security.GeneralSecurityException) {
        Cipher.getInstance("ChaCha20-Poly1305")
    }

    /**
     * Verschlüsselt, der Prüfwert (16 Byte) kommt dahinter. In einen anderen Puffer geht es am schnellsten:
     * An Ort und Stelle legt Android jedes Mal erst eine Kopie an.
     */
    fun seal(nonce: Long, buf: ByteArray, off: Int, len: Int, aad: ByteArray? = null, out: ByteArray = buf, outOff: Int = off): Int = run(Cipher.ENCRYPT_MODE, nonce, buf, off, len, aad, out, outOff)

    /** Ergebnis: Länge des Klartexts. Wirft eine GeneralSecurityException, wenn etwas verändert wurde. */
    fun open(nonce: Long, buf: ByteArray, off: Int, len: Int, aad: ByteArray? = null, out: ByteArray = buf, outOff: Int = off): Int = run(Cipher.DECRYPT_MODE, nonce, buf, off, len, aad, out, outOff)

    private fun run(mode: Int, nonce: Long, buf: ByteArray, off: Int, len: Int, aad: ByteArray?, out: ByteArray, outOff: Int): Int {
        val iv = ByteArray(12)
        iv.putLe64(4, nonce)
        return runIv(mode, iv, buf, off, len, aad, out, outOff)
    }

    fun runIv(mode: Int, iv: ByteArray, buf: ByteArray, off: Int, len: Int, aad: ByteArray?, out: ByteArray = buf, outOff: Int = off): Int {
        cipher.init(mode, spec, IvParameterSpec(iv))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(buf, off, len, out, outOff)
    }

    companion object {
        fun sealed(key: ByteArray, nonce: Long, plain: ByteArray, aad: ByteArray): ByteArray {
            val b = plain.copyOf(plain.size + 16)
            Aead(key).seal(nonce, b, 0, plain.size, aad)
            return b
        }
        fun opened(key: ByteArray, nonce: Long, sealed: ByteArray, aad: ByteArray): ByteArray {
            val b = sealed.copyOf()
            return b.copyOf(Aead(key).open(nonce, b, 0, b.size, aad))
        }

        /** XChaCha20-Poly1305, nur für die Cookie-Antwort eines überlasteten Servers. */
        fun openedX(key: ByteArray, nonce24: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
            val b = sealed.copyOf()
            val iv = ByteArray(12)
            nonce24.copyInto(iv, 4, 16, 24)
            return b.copyOf(Aead(hchacha(key, nonce24)).runIv(Cipher.DECRYPT_MODE, iv, b, 0, b.size, aad))
        }

        private fun hchacha(key: ByteArray, nonce: ByteArray): ByteArray {
            val s = ChaCha.start(key)
            for (i in 0..3) s[12 + i] = nonce.le32(i * 4)
            ChaCha.stir(s)
            val o = ByteArray(32)
            for (i in 0..3) { o.putLe32(i * 4, s[i]); o.putLe32(16 + i * 4, s[12 + i]) }
            return o
        }
    }
}

/** ChaCha20 nach RFC 8439, nur der reine Zahlenstrom. Android gibt ihn einzeln nicht zuverlässig heraus. */
object ChaCha {
    fun start(key: ByteArray): IntArray {
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0..7) s[4 + i] = key.le32(i * 4)
        return s
    }

    /** Die 20 Runden. */
    fun stir(s: IntArray) {
        fun q(a: Int, b: Int, c: Int, d: Int) {
            s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(16)
            s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(12)
            s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(8)
            s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(7)
        }
        repeat(10) { q(0, 4, 8, 12); q(1, 5, 9, 13); q(2, 6, 10, 14); q(3, 7, 11, 15); q(0, 5, 10, 15); q(1, 6, 11, 12); q(2, 7, 8, 13); q(3, 4, 9, 14) }
    }

    /** Die ersten [n] Byte des Stroms. Startwert sind die ersten 12 Byte von [nonce]. */
    fun stream(key: ByteArray, nonce: ByteArray, n: Int): ByteArray {
        val base = start(key)
        for (i in 0..2) base[13 + i] = nonce.le32(i * 4)
        val o = ByteArray((n + 63) / 64 * 64)
        for (block in 0 until o.size / 64) {
            base[12] = block
            val s = base.copyOf()
            stir(s)
            for (i in 0..15) o.putLe32(block * 64 + i * 4, s[i] + base[i])
        }
        return o.copyOf(n)
    }
}
