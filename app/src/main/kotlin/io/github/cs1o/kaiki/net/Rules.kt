package io.github.cs1o.kaiki.net

/** Warum etwas erlaubt oder gesperrt wurde. Steht so auch im Protokoll. */
enum class Reason { ALLOWED, APP_BLOCKED, APP_WIFI, APP_MOBILE, RULE_APP, RULE_GLOBAL, LIST, ALIAS, TEMPORARY, HOME, HOME_DENIED, HOME_DOWN, NO_DNS, BYPASS, UNKNOWN_APP, ADDRESS }

class Verdict(val allow: Boolean, val reason: Reason, val detail: String = "")

/** Was eine App zu Hause darf. */
enum class HomeAccess { OFF, HOME, ALL }

/** Freigaben und Sperren. „*.beispiel.de“ gilt für beispiel.de und alles darunter, ohne Stern nur genau dieser Name. */
class DomainRules(rules: Map<String, Boolean>) {
    private val exact = rules.filterKeys { !it.startsWith("*.") }
    private val wide = rules.filterKeys { it.startsWith("*.") }.mapKeys { it.key.substring(2) }
    val isEmpty = rules.isEmpty()

    /** Die genaueste Regel gewinnt. Ergebnis: Regel und ob sie erlaubt, oder null. */
    fun match(domain: String): Pair<String, Boolean>? {
        if (isEmpty) return null
        exact[domain]?.let { return domain to it }
        if (wide.isEmpty()) return null
        var at = 0
        while (true) {
            val d = if (at == 0) domain else domain.substring(at)
            wide[d]?.let { return "*.$d" to it }
            at = domain.indexOf('.', at) + 1
            if (at == 0) return null
        }
    }
}

class AppRule(
    val name: String,
    val blockWifi: Boolean = false,
    val blockMobile: Boolean = false,
    val lists: Boolean = true,
    val home: HomeAccess = HomeAccess.OFF,
    /** Auch fest eingebaute IP-Adressen sperren. Dafür muss der gesamte Verkehr durch die App. */
    val strict: Boolean = false,
    val domains: DomainRules = DomainRules(emptyMap()),
    /**
     * Die App darf nur über diese VPN-Verbindung ins Internet, und die steht gerade nicht zur Verfügung. Dann bleibt sie
     * offline, statt heimlich direkt hinauszugehen. [home] gilt weiter für das Heimnetz der Verbindung, die an ist.
     */
    val only: String? = null,
) {
    val blocked get() = blockWifi && blockMobile
    val restricted get() = blockWifi || blockMobile || !domains.isEmpty || !lists || only != null
}

/** Alle Regeln als unveränderlicher Stand. Jede Änderung ergibt ein neues Objekt, deshalb braucht niemand zu warten. */
class Rules(
    private val apps: Map<Int, AppRule> = emptyMap(),
    private val global: DomainRules = DomainRules(emptyMap()),
    val lists: List<BlockList> = emptyList(),
    val homeDomains: List<String> = emptyList(),
    /** Verbindungen ohne vorherige DNS-Anfrage sperren (nur Vollbetrieb). */
    val needDns: Boolean = false,
    val stopBypass: Boolean = true,
    /** Das eigene WLAN ist gemerkt. Dann bekommt ein fremdes Netz keine Namen von zu Hause zu sehen. */
    val homeKnown: Boolean = false,
) {
    fun app(uid: Int) = apps[uid] ?: DEFAULT
    /** Android merkt sich DNS-Antworten für alle Apps gemeinsam. Gelten je App eigene Regeln, darf nichts gemerkt werden. */
    val perApp = apps.values.any { it.restricted }
    val needsFull = apps.values.any { it.home == HomeAccess.ALL || it.strict || it.only != null } || needDns

    /** Es gibt Apps, die nicht frei ins Netz dürfen. Dann ist Verkehr ohne erkennbare App verdächtig und bleibt gesperrt. */
    val guarded = apps.values.any { it.home == HomeAccess.ALL || it.only != null || it.blockWifi || it.blockMobile }
    /** Es gibt Apps, die nur über ein VPN hinaus dürfen. */
    val tied = apps.values.any { it.home == HomeAccess.ALL || it.only != null }
    /** Kennungen der Apps, die im jetzigen Netz nicht direkt hinaus dürfen. */
    fun shut(mobile: Boolean): Set<Int> = apps.filterValues { it.only != null || it.home == HomeAccess.ALL || if (mobile) it.blockMobile else it.blockWifi }.keys

    @Volatile private var temporary = emptyMap<String, Long>()

    fun allowFor(uid: Int, domain: String, until: Long) { temporary = temporary + ("$uid/$domain" to until) }
    fun takeTemporary(old: Rules) { temporary = old.temporary }
    private fun temporarily(uid: Int, domain: String, now: Long): Boolean {
        val t = temporary
        if (t.isEmpty()) return false
        return (t["$uid/$domain"] ?: 0) > now || (t["$uid/*"] ?: 0) > now
    }

    fun isHome(domain: String) = homeDomains.any { domain == it || (domain.endsWith(it) && domain[domain.length - it.length - 1] == '.') }

    fun check(uid: Int, domain: String, mobile: Boolean, now: Long): Verdict {
        val app = app(uid)
        // Steht vor allen Freigaben: Keine davon darf die App am VPN vorbei lassen
        if (app.only != null) return if (app.home != HomeAccess.OFF && isHome(domain)) Verdict(true, Reason.HOME) else Verdict(false, Reason.HOME_DOWN, app.only)
        val own = app.domains.match(domain)
        if (own != null && own.second) return Verdict(true, Reason.RULE_APP, own.first)
        if (temporarily(uid, domain, now)) return Verdict(true, Reason.TEMPORARY)
        // Isoliert, aber mit Zugriff aufs Heimnetz: Dann ist genau das erlaubt und sonst nichts
        if (own == null && app.home != HomeAccess.OFF && isHome(domain)) return Verdict(true, Reason.HOME)
        if (app.blocked) return Verdict(false, Reason.APP_BLOCKED)
        if (mobile && app.blockMobile) return Verdict(false, Reason.APP_MOBILE)
        if (!mobile && app.blockWifi) return Verdict(false, Reason.APP_WIFI)
        if (own != null) return Verdict(false, Reason.RULE_APP, own.first)
        if (isHome(domain)) return Verdict(true, Reason.HOME)
        global.match(domain)?.let { return Verdict(it.second, Reason.RULE_GLOBAL, it.first) }
        if (app.lists) listed(domain)?.let { return Verdict(false, Reason.LIST, it.name) }
        return OK
    }

    /** Getarnte Tracker: Der Name selbst ist unverdächtig, leitet aber auf einen gesperrten weiter. */
    fun checkAlias(uid: Int, alias: String, mobile: Boolean): Verdict? {
        val app = app(uid)
        app.domains.match(alias)?.let { return if (it.second) null else Verdict(false, Reason.ALIAS, alias) }
        global.match(alias)?.let { return if (it.second) null else Verdict(false, Reason.ALIAS, alias) }
        if (app.lists && listed(alias) != null) return Verdict(false, Reason.ALIAS, alias)
        return null
    }

    fun listed(domain: String): BlockList? = lists.firstOrNull { it.blocks(domain) }

    /** Darf die App überhaupt gerade ins Netz? Für Verbindungen ohne bekannten Namen. */
    fun appBlocked(uid: Int, mobile: Boolean) = app(uid).let { it.only != null || if (mobile) it.blockMobile else it.blockWifi }

    companion object {
        val DEFAULT = AppRule("")
        val OK = Verdict(true, Reason.ALLOWED)
    }
}
