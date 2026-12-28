package io.github.cs1o.kaiki.net

import java.net.InetAddress
import java.util.Base64

class WgPeerConfig(
    val publicKey: ByteArray,
    val presharedKey: ByteArray?,
    val host: String,
    val port: Int,
    val allowed: List<Cidr>,
    val keepalive: Int,
)

/** Ein WireGuard-Profil im üblichen .conf-Format, wie es Router und Server ausgeben. */
class WgConfig(
    val privateKey: ByteArray,
    val addresses: List<Cidr>,
    val dns: List<InetAddress>,
    val domains: List<String>,
    val mtu: Int,
    val peers: List<WgPeerConfig>,
    /** Verschleierung, falls das Profil von AmneziaWG kommt. */
    val amnezia: Amnezia? = null,
) {
    val address4 = addresses.firstOrNull { !it.v6 }?.address?.address
    val address6 = addresses.firstOrNull { it.v6 }?.address?.address

    /** Alles, was laut Profil hinter dem Tunnel liegt und nach Heimnetz aussieht. */
    val homeNets: List<Cidr> = peers.flatMap { it.allowed }.filter { it.isPrivate() && it.prefix > 0 }.map { it.network() }.distinct()
    val allTraffic4 = peers.any { p -> p.allowed.any { !it.v6 && it.prefix == 0 } }

    class Problem(val line: Int, val text: String) : Exception(text)

    companion object {
        fun parse(text: String): WgConfig {
            var section = ""
            var secret: ByteArray? = null
            val addresses = ArrayList<Cidr>()
            val dns = ArrayList<InetAddress>()
            val domains = ArrayList<String>()
            var mtu = 0
            val peers = ArrayList<Map<String, String>>()
            var peer: HashMap<String, String>? = null
            val veil = HashMap<String, String>()
            text.replace("\uFEFF", "").lines().forEachIndexed { n, raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEachIndexed
                if (line.startsWith("[")) {
                    section = line.lowercase()
                    if (section == "[peer]") peer = HashMap<String, String>().also { peers += it }
                    return@forEachIndexed
                }
                val key = line.substringBefore('=').trim().lowercase()
                val value = line.substringAfter('=', "").trim()
                if (section == "[interface]") when (key) {
                    "privatekey" -> secret = key(value) ?: throw Problem(n + 1, "PrivateKey")
                    "address" -> value.split(',').forEach { addresses += Cidr.parse(it) ?: throw Problem(n + 1, "Address") }
                    "dns" -> value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { d ->
                        Cidr.literal(d)?.let { dns += it } ?: run { domains += d.lowercase().trim('.') }
                    }
                    "mtu" -> mtu = value.toIntOrNull()?.takeIf { it in 1280..9000 } ?: 0
                    else -> if (Amnezia.knows(key)) veil[key] = value
                } else if (section == "[peer]") {
                    // AllowedIPs darf mehrmals vorkommen
                    peer!!.merge(key, value) { a, b -> "$a,$b" }
                }
            }
            val done = peers.map { p ->
                val end = p["endpoint"] ?: throw Problem(0, "Endpoint")
                val port = end.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: throw Problem(0, "Endpoint")
                WgPeerConfig(
                    key(p["publickey"].orEmpty()) ?: throw Problem(0, "PublicKey"),
                    p["presharedkey"]?.let { key(it) ?: throw Problem(0, "PresharedKey") },
                    end.substringBeforeLast(':').removePrefix("[").removeSuffix("]"), port,
                    p["allowedips"].orEmpty().split(',').filter { it.isNotBlank() }.map { Cidr.parse(it)?.network() ?: throw Problem(0, "AllowedIPs") },
                    p["persistentkeepalive"]?.toIntOrNull()?.coerceIn(0, 3600) ?: 0,
                )
            }
            if (done.isEmpty()) throw Problem(0, "[Peer]")
            if (addresses.isEmpty()) throw Problem(0, "Address")
            return WgConfig(secret ?: throw Problem(0, "PrivateKey"), addresses, dns, domains, mtu, done, Amnezia.parse(veil))
        }

        private fun key(s: String): ByteArray? = try { Base64.getDecoder().decode(s.trim()).takeIf { it.size == 32 } } catch (_: IllegalArgumentException) { null }
    }
}
