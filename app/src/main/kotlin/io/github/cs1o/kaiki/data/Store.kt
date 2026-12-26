package io.github.cs1o.kaiki.data

import android.content.Context
import io.github.cs1o.kaiki.net.HomeAccess
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Was für eine App eingestellt ist. Fehlt ein Eintrag, gilt: erlaubt, mit Filter, ohne Heimnetz. */
data class AppSetting(
    /** Am VPN vorbei: Kaiki sieht von dieser App nichts. */
    val direct: Boolean = false,
    val blockWifi: Boolean = false,
    val blockMobile: Boolean = false,
    val lists: Boolean = true,
    /** Nur noch zum Übernehmen aus Version 1.2. Heute hat jede Verbindung ihre eigenen Apps, siehe [Vpn.apps]. */
    val oldHome: HomeAccess = HomeAccess.OFF,
    val strict: Boolean = false,
    val notify: Boolean = false,
    val domains: Map<String, Boolean> = emptyMap(),
) {
    val blocked get() = blockWifi && blockMobile

    fun json() = JSONObject().apply {
        if (direct) put("direct", true)
        if (blockWifi) put("blockWifi", true)
        if (blockMobile) put("blockMobile", true)
        if (!lists) put("lists", false)
        if (oldHome != HomeAccess.OFF) put("home", oldHome.name)
        if (strict) put("strict", true)
        if (notify) put("notify", true)
        if (domains.isNotEmpty()) put("domains", rules(domains))
    }

    companion object {
        val DEFAULT = AppSetting()
        fun of(o: JSONObject) = AppSetting(
            o.optBoolean("direct"), o.optBoolean("blockWifi"), o.optBoolean("blockMobile"), o.optBoolean("lists", true),
            HomeAccess.entries.firstOrNull { it.name == o.optString("home") } ?: HomeAccess.OFF, o.optBoolean("strict"), o.optBoolean("notify"), rules(o.optJSONObject("domains")),
        )
    }
}

data class ListEntry(
    val id: String,
    val name: String,
    val url: String,
    val on: Boolean,
    val size: Int = 0,
    val updated: Long = 0,
    val stamp: String = "",
    val error: String = "",
    val own: Boolean = false,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("on", on).put("size", size).put("updated", updated).put("stamp", stamp).put("error", error).put("own", own)
    companion object {
        fun of(o: JSONObject) = ListEntry(o.getString("id"), o.getString("name"), o.getString("url"), o.optBoolean("on"), o.optInt("size"), o.optLong("updated"), o.optString("stamp"), o.optString("error"), o.optBoolean("own"))
    }
}

/** Woran das eigene WLAN erkannt wird. Der Name des WLANs wäre nur mit Standortrecht lesbar. */
data class HomePrint(val gateway4: String, val gateway6: String, val dns: String, val domain: String, val net: String) {
    fun json(): JSONObject = JSONObject().put("gateway4", gateway4).put("gateway6", gateway6).put("dns", dns).put("domain", domain).put("net", net)

    /**
     * Die IPv6-Adresse des Routers ist weltweit praktisch einmalig. Ist sie
     * gemerkt, zählt nur sie: Jede zweite FRITZ!Box hat sonst dieselben Merkmale, und ein fremdes WLAN ginge als Zuhause durch.
     */
    fun matches(o: HomePrint) = if (gateway6.isNotEmpty()) gateway6 == o.gateway6
        else gateway4 == o.gateway4 && dns == o.dns && domain == o.domain && net == o.net
    companion object {
        fun of(o: JSONObject) = HomePrint(o.optString("gateway4"), o.optString("gateway6"), o.optString("dns"), o.optString("domain"), o.optString("net"))
    }
}

private fun rules(m: Map<String, Boolean>) = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }
private fun rules(o: JSONObject?): Map<String, Boolean> = o?.keys()?.asSequence()?.associateWith { o.getBoolean(it) } ?: emptyMap()

/** Alle Regeln in einer Datei. Änderungen ersetzen den ganzen Stand, damit nie etwas Halbes auf der Platte liegt. */
class Store(c: Context) {
    private val file = File(c.filesDir, "regeln.json")
    @Volatile var apps: Map<String, AppSetting> = emptyMap(); private set
    @Volatile var global: Map<String, Boolean> = emptyMap(); private set
    @Volatile var lists: List<ListEntry> = emptyList(); private set
    /** Nur noch zum Übernehmen aus Version 1.1. Heute gehört das zur Verbindung, siehe [Vpn.homes]. */
    @Volatile var homes: List<HomePrint> = emptyList(); private set
    /** Wird nach jeder Änderung aufgerufen. */
    var changed: () -> Unit = {}

    init {
        try { load(JSONObject(file.readText())) } catch (_: Exception) { }
        val known = lists.associateBy { it.id }
        lists = PRESETS.map { p -> known[p.id]?.copy(name = p.name, url = p.url) ?: p } + lists.filter { it.own }
    }

    fun app(pkg: String) = apps[pkg] ?: AppSetting.DEFAULT

    @Synchronized fun setApp(pkg: String, s: AppSetting) { apps = if (s == AppSetting.DEFAULT) apps - pkg else apps + (pkg to s); save() }
    @Synchronized fun setApps(all: Map<String, AppSetting>) { apps = (apps + all).filterValues { it != AppSetting.DEFAULT }; save() }
    /** [allow] null entfernt die Regel. */
    @Synchronized fun setRule(pkg: String?, domain: String, allow: Boolean?) {
        if (pkg == null) global = if (allow == null) global - domain else global + (domain to allow)
        else { val s = app(pkg); setApp(pkg, s.copy(domains = if (allow == null) s.domains - domain else s.domains + (domain to allow))); return }
        save()
    }
    @Synchronized fun setList(e: ListEntry, quiet: Boolean = false) { lists = if (lists.any { it.id == e.id }) lists.map { if (it.id == e.id) e else it } else lists + e; save(quiet) }
    @Synchronized fun removeList(id: String) { lists = lists.filter { it.id != id }; save() }
    @Synchronized fun setHomes(h: List<HomePrint>) { homes = h; save() }

    fun json(): JSONObject = JSONObject()
        .put("apps", JSONObject().apply { apps.forEach { (k, v) -> put(k, v.json()) } })
        .put("global", rules(global))
        .put("lists", JSONArray(lists.map { it.json() }))
        .apply { if (homes.isNotEmpty()) put("homes", JSONArray(homes.map { it.json() })) }

    private fun load(o: JSONObject) {
        val a = o.optJSONObject("apps") ?: JSONObject()
        apps = a.keys().asSequence().associateWith { AppSetting.of(a.getJSONObject(it)) }
        global = rules(o.optJSONObject("global"))
        val l = o.optJSONArray("lists") ?: JSONArray()
        lists = List(l.length()) { ListEntry.of(l.getJSONObject(it)) }
        val h = o.optJSONArray("homes") ?: JSONArray()
        homes = List(h.length()) { HomePrint.of(h.getJSONObject(it)) }
    }

    @Synchronized fun restore(o: JSONObject) {
        val had = lists.associateBy { it.id }
        load(o)
        // Die Listendateien selbst stecken nicht in der Sicherung und werden neu geladen
        lists = PRESETS.map { p -> (lists.firstOrNull { it.id == p.id } ?: p).copy(name = p.name, url = p.url) } + lists.filter { it.own }
        lists = lists.map { e -> had[e.id]?.let { e.copy(size = it.size, updated = it.updated, stamp = it.stamp) } ?: e.copy(size = 0, updated = 0, stamp = "") }
        save()
    }

    private fun save(quiet: Boolean = false) {
        val tmp = File(file.path + ".neu")
        tmp.writeText(json().toString())
        tmp.renameTo(file)
        if (!quiet) changed()
    }

    companion object {
        private const val HAGEZI = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/"
        private fun hagezi(id: String, name: String, file: String, on: Boolean = false) = ListEntry(id, name, "$HAGEZI$file-onlydomains.txt", on)
        const val DOH = "doh"
        /** Listen anderer Anbieter, in der Auswahl ein eigener Abschnitt. */
        val CLASSICS = setOf("adguard", "stevenblack", "lowe")
        val PRESETS = listOf(
            hagezi("light", "HaGeZi Light", "light"),
            hagezi("normal", "HaGeZi Normal", "multi"),
            hagezi("pro", "HaGeZi Pro", "pro", true),
            hagezi("proplus", "HaGeZi Pro++", "pro.plus"),
            hagezi("ultimate", "HaGeZi Ultimate", "ultimate"),
            hagezi("tif", "HaGeZi Threat Intelligence", "tif"),
            hagezi("tifmedium", "HaGeZi Threat Intelligence Medium", "tif.medium"),
            hagezi("fake", "HaGeZi Fake", "fake"),
            hagezi("popup", "HaGeZi Pop-up Ads", "popupads"),
            hagezi(DOH, "HaGeZi DoH", "doh", true),
            hagezi("samsung", "HaGeZi Samsung", "native.samsung"),
            hagezi("xiaomi", "HaGeZi Xiaomi", "native.xiaomi"),
            hagezi("tiktok", "HaGeZi TikTok", "native.tiktok"),
            hagezi("gambling", "HaGeZi Gambling", "gambling"),
            ListEntry("adguard", "AdGuard DNS Filter", "https://adguardteam.github.io/HostlistsRegistry/assets/filter_1.txt", false),
            ListEntry("stevenblack", "StevenBlack", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", false),
            ListEntry("lowe", "Peter Lowe", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext", false),
        )
    }
}
