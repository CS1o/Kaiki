package io.github.cs1o.kaiki.net

/** Was ein Anbieter nach eigenen Angaben aufhebt. */
enum class Logs { NONE, HOURS, MONTHS }

/**
 * Wer hinter einem DNS-Server steht. Alle Angaben stammen aus den Datenschutzerklärungen der Anbieter unter [policy],
 * Stand Dezember 2026. [seat] ist ein Ländercode, „EU“ ohne genaueres Land oder leer, wenn der Anbieter nichts sagt.
 */
class Maker(val id: String, val name: String, val seat: String, val logs: Logs, val policy: String)

object Makers {
    private val ALL = listOf(
        Maker("quad9", "Quad9 Foundation, Zürich", "CH", Logs.NONE, "https://quad9.net/privacy/policy/"),
        Maker("cloudflare", "Cloudflare, Inc., San Francisco", "US", Logs.HOURS, "https://developers.cloudflare.com/1.1.1.1/privacy/public-dns-resolver/"),
        Maker("adguard", "AdGuard Software Ltd, Limassol", "CY", Logs.NONE, "https://adguard-dns.io/en/privacy.html"),
        Maker("nextdns", "NextDNS, Inc., Delaware", "US", Logs.NONE, "https://nextdns.io/privacy"),
        Maker("dns4eu", "Whalebone, s.r.o., Brno", "CZ", Logs.MONTHS, "https://joindns4.eu/legal-information-and-compliance"),
        Maker("hagezi", "HaGeZi", "EU", Logs.NONE, "https://github.com/hagezi/dns-servers/blob/main/PRIVACY.md"),
        Maker("dnsforge", "adminForge", "DE", Logs.NONE, "https://dnsforge.de/"),
        Maker("blahdns", "BlahDNS", "", Logs.NONE, "https://blahdns.com/"),
    )
    /** Die Kennungen der Server beginnen mit der ihres Anbieters. Für selbst eingetragene Server gibt es keinen. */
    fun of(s: DnsServer): Maker? = ALL.firstOrNull { s.id == it.id || s.id.startsWith(it.id + "-") }

    private val FIVE = setOf("AU", "CA", "GB", "NZ", "US")
    private val NINE = setOf("DK", "FR", "NL", "NO")
    private val FOURTEEN = setOf("BE", "DE", "ES", "IT", "SE")
    /** 5, 9 oder 14 Eyes, der engste Kreis zählt. 0: kein Mitglied. Quelle: Wikipedia, UKUSA Agreement. */
    fun eyes(country: String) = when (country) { in FIVE -> 5; in NINE -> 9; in FOURTEEN -> 14; else -> 0 }
    /** US-Unternehmen müssen Daten nach dem CLOUD Act herausgeben, egal wo sie liegen. */
    fun cloudAct(m: Maker) = m.seat == "US"
}
