package io.github.cs1o.kaiki.net

import java.net.URL

/** Was ein Server von sich aus sperrt, von wenig nach viel. Danach ist die Auswahl sortiert. */
enum class Filters { NONE, MALWARE, ADS, STRICT, FAMILY, FAMILY_ADS }

/** DoT: DNS über TLS, Port 853. DoH: DNS über HTTPS, Port 443. AUTO nimmt DoT und weicht auf DoH aus. */
enum class Way { AUTO, DOT, DOH }

/** Ein verschlüsselter DNS-Server. [addresses] erspart die Namensauflösung, sonst wird [host] über das Netz aufgelöst. */
class DnsServer(val id: String, val name: String, val host: String, val addresses: List<String>, val dot: Boolean, val doh: String?, val port: Int = 853, val filters: Filters = Filters.NONE, val place: String = "") {
    /** Flagge des Landes, in dem die Server stehen, oder eine Weltkugel. Leer, wenn unbekannt. */
    val flag: String get() = when (place) { "" -> ""; Servers.WORLD -> "\uD83C\uDF0D"; else -> place.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("") }
    /** Wege, die es bei diesem Server wirklich gibt. */
    val ways: List<Way> get() = if (dot && doh != null) Way.entries else listOf(if (dot) Way.DOT else Way.DOH)
    fun way(wish: Way) = if (wish in ways) wish else ways[0]
}

/** Wen fragen: der Hauptserver und, falls gewünscht, einer zur Sicherheit. */
class DnsPlan(val main: DnsServer, val way: Way = Way.AUTO, val backup: DnsServer? = null, val backupWay: Way = Way.AUTO)

object Servers {
    const val OWN = "own"
    const val NEXT = "nextdns-id"
    /** Server in vielen Ländern unter einer Adresse, meist antwortet der nächste. */
    const val WORLD = "world"

    private fun both(id: String, name: String, host: String, filters: Filters, vararg addresses: String, place: String = WORLD) =
        DnsServer(id, name, host, addresses.toList(), true, "https://$host/dns-query", filters = filters, place = place)

    val PRESETS = listOf(
        both("cloudflare", "Cloudflare", "cloudflare-dns.com", Filters.NONE, "1.1.1.1", "1.0.0.1"),
        both("dns4eu", "DNS4EU Unfiltered", "unfiltered.joindns4.eu", Filters.NONE, "86.54.11.100", "86.54.11.200", place = "EU"),
        both("adguard-open", "AdGuard Unfiltered", "unfiltered.adguard-dns.com", Filters.NONE, "94.140.14.140", "94.140.14.141"),
        both("dnsforge-blank", "dnsforge Blank", "blank.dnsforge.de", Filters.NONE, "138.199.149.249", "78.47.71.194", place = "DE"),
        both("nextdns", "NextDNS", "dns.nextdns.io", Filters.NONE),
        both("nextdns-anycast", "NextDNS Anycast", "anycast.dns.nextdns.io", Filters.NONE),

        both("quad9", "Quad9", "dns.quad9.net", Filters.MALWARE, "9.9.9.9", "149.112.112.112"),
        both("dns4eu-protective", "DNS4EU Protective", "protective.joindns4.eu", Filters.MALWARE, "86.54.11.1", "86.54.11.201", place = "EU"),

        both("adguard", "AdGuard", "dns.adguard-dns.com", Filters.ADS, "94.140.14.14", "94.140.15.15"),
        both("dns4eu-noads", "DNS4EU NoAds", "noads.joindns4.eu", Filters.ADS, "86.54.11.13", "86.54.11.213", place = "EU"),
        both("hagezi-root", "HaGeZi root (Falkenstein)", "root.hagezi.org", Filters.ADS, "188.34.161.210", place = "DE"),
        both("hagezi-wurzn", "HaGeZi wurzn (Nürnberg)", "wurzn.hagezi.org", Filters.ADS, "159.69.155.94", place = "DE"),
        both("hagezi-juuri", "HaGeZi juuri (Helsinki)", "juuri.hagezi.org", Filters.ADS, "95.217.163.17", place = "FI"),
        both("dnsforge", "dnsforge", "dnsforge.de", Filters.ADS, "49.12.67.122", "91.99.154.175", place = "DE"),
        DnsServer("blahdns-de", "BlahDNS (DE)", "dot-de.blahdns.com", listOf("78.46.244.143"), true, "https://doh-de.blahdns.com/dns-query", filters = Filters.ADS, place = "DE"),
        DnsServer("blahdns-sg", "BlahDNS (SG)", "dot-sg.blahdns.com", listOf("46.250.226.242"), true, "https://doh-sg.blahdns.com/dns-query", filters = Filters.ADS, place = "SG"),

        both("dnsforge-hard", "dnsforge Hard", "hard.dnsforge.de", Filters.STRICT, "49.12.222.213", "88.198.122.154", place = "DE"),

        both("dns4eu-child", "DNS4EU Child", "child.joindns4.eu", Filters.FAMILY, "86.54.11.12", "86.54.11.212", place = "EU"),
        both("dns4eu-child-noads", "DNS4EU Child + NoAds", "child-noads.joindns4.eu", Filters.FAMILY_ADS, "86.54.11.11", "86.54.11.211", place = "EU"),
        both("dnsforge-clean", "dnsforge Clean", "clean.dnsforge.de", Filters.FAMILY_ADS, "49.12.223.2", "49.12.43.208", place = "DE"),
    )
    /**
     * Bekannte öffentliche DNS-Server. Manche Apps fragen sie direkt und unverschlüsselt, am Filter vorbei. Auch im
     * Sparbetrieb laufen diese Adressen deshalb durch Kaiki.
     */
    val PUBLIC4 = listOf(
        "8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.0.0.2", "1.1.1.3", "1.0.0.3", "9.9.9.9", "9.9.9.10", "9.9.9.11", "149.112.112.112", "149.112.112.10", "149.112.112.11",
        "94.140.14.14", "94.140.15.15", "94.140.14.140", "94.140.14.141", "94.140.14.15", "94.140.15.16", "208.67.222.222", "208.67.220.220", "208.67.222.123", "208.67.220.123",
        "76.76.2.0", "76.76.10.0", "185.228.168.9", "185.228.169.9", "8.26.56.26", "8.20.247.20", "4.2.2.1", "4.2.2.2", "4.2.2.3", "4.2.2.4", "64.6.64.6", "64.6.65.6", "84.200.69.80", "84.200.70.40",
        "77.88.8.8", "77.88.8.1", "114.114.114.114", "223.5.5.5", "223.6.6.6", "119.29.29.29", "180.76.76.76",
    )
    val PUBLIC6 = listOf(
        "2001:4860:4860::8888", "2001:4860:4860::8844", "2001:4860:4860::64", "2001:4860:4860::6464", "2606:4700:4700::1111", "2606:4700:4700::1001", "2606:4700:4700::64", "2606:4700:4700::6400",
        "2620:fe::fe", "2620:fe::9", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff", "2620:119:35::35", "2620:119:53::53",
    )

    val DEFAULT = PRESETS.first { it.id == "quad9" }

    /** Eigener Server: „https://…“ für DoH oder ein Name wie dns.beispiel.de (auch mit :Port) für DoT. */
    fun custom(text: String): DnsServer? {
        val t = text.trim()
        if (t.startsWith("https://")) {
            val host = try { URL(t).host } catch (_: Exception) { return null }
            return if (host.isNullOrEmpty()) null else DnsServer(OWN, host, host, emptyList(), false, t)
        }
        val name = t.removePrefix("tls://").trimEnd('/').lowercase()
        val host = name.substringBefore(':')
        val port = if (':' in name) name.substringAfter(':').toIntOrNull() ?: return null else 853
        if (Lists.clean(host) != host || '.' !in host || port !in 1..65535) return null
        return DnsServer(OWN, host, host, emptyList(), true, null, port)
    }

    /** NextDNS mit den eigenen Einstellungen. Die Kennung steht im Konto unter „Setup“. */
    fun next(id: String): DnsServer? {
        val i = id.trim().lowercase()
        if (i.length !in 4..12 || i.any { it !in '0'..'9' && it !in 'a'..'z' }) return null
        return DnsServer(NEXT, "NextDNS ($i)", "$i.dns.nextdns.io", emptyList(), true, "https://dns.nextdns.io/$i", place = WORLD)
    }
}
