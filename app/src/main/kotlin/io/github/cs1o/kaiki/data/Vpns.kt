package io.github.cs1o.kaiki.data

import android.content.Context
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.WgConfig
import org.json.JSONArray
import org.json.JSONObject

/** Eine WireGuard-Verbindung mit allem, was nur für sie gilt. */
data class Vpn(
    val id: String,
    val name: String,
    /** Das Profil im Originaltext, mit dem geheimen Schlüssel. */
    val profile: String,
    /** Von Hand eingetragener Adressbereich, leer: aus dem Profil. */
    val net: String = "",
    val domains: String = "",
    val keepalive: Boolean = false,
    /** WLANs, in denen diese Verbindung ruht, weil man schon dort ist. */
    val homes: List<HomePrint> = emptyList(),
    /** Dürfen Apps mit „Nur über …“ in einem der gemerkten WLANs direkt ins Internet? Sonst bleiben sie dort offline. */
    val homeDirect: Boolean = true,
    /** Welche Apps diese Verbindung benutzen dürfen und wofür. */
    val apps: Map<String, HomeAccess> = emptyMap(),
) {
    val config: WgConfig? by lazy { try { WgConfig.parse(profile) } catch (_: Exception) { null } }

    /** Adressbereiche am anderen Ende: aus dem Profil, oder von Hand eingetragen, wenn dort nur „alles“ steht. */
    val nets: List<Cidr> by lazy { net.split(',', ' ', '\n').mapNotNull { if (it.isBlank()) null else Cidr.parse(it)?.network() }.ifEmpty { config?.homeNets.orEmpty() } }
    val names: List<String> by lazy { (config?.domains.orEmpty() + domains.split(',', ' ', '\n').map { it.trim().trim('.').removePrefix("*.").lowercase() }).filter { it.isNotEmpty() }.distinct() }
    val servers get() = config?.peers.orEmpty().joinToString { "${it.host}:${it.port}" }

    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("profile", profile).put("net", net).put("domains", domains).put("keepalive", keepalive).put("homes", JSONArray(homes.map { it.json() }))
        .put("homeDirect", homeDirect).put("apps", JSONObject().apply { apps.forEach { (k, v) -> put(k, v.name) } })

    companion object {
        fun of(o: JSONObject): Vpn {
            val h = o.optJSONArray("homes") ?: JSONArray()
            val a = o.optJSONObject("apps") ?: JSONObject()
            val apps = a.keys().asSequence().mapNotNull { k -> HomeAccess.entries.firstOrNull { it.name == a.optString(k) }?.let { k to it } }.toMap()
            return Vpn(o.getString("id"), o.getString("name"), o.getString("profile"), o.optString("net"), o.optString("domains"), o.optBoolean("keepalive"), List(h.length()) { HomePrint.of(h.getJSONObject(it)) }, o.optBoolean("homeDirect", true), apps)
        }
    }
    fun access(pkg: String) = apps[pkg] ?: HomeAccess.OFF
}

/**
 * Alle eingerichteten Verbindungen. Höchstens eine ist aktiv: [chosen] merkt sich welche, an und aus schaltet
 * [Prefs.homeOn]. Im Speicher liegt alles nur verschlüsselt.
 */
class Vpns(private val c: Context, private val prefs: Prefs, private val store: Store) {
    @Volatile private var loaded: List<Vpn>? = null
    val all: List<Vpn> get() = loaded ?: load()
    /** Die zuletzt benutzte Verbindung, auch wenn sie gerade aus ist. */
    val chosen: Vpn? get() = all.firstOrNull { it.id == prefs.vpnId } ?: all.firstOrNull()
    /** Die eingeschaltete Verbindung. */
    val active: Vpn? get() = if (prefs.homeOn) chosen else null
    var changed: () -> Unit = {}

    @Synchronized private fun load(): List<Vpn> {
        loaded?.let { return it }
        loaded = parse(prefs.vpns)
        // Bis Version 1.1 gab es nur ein Profil ohne Namen, verteilt auf mehrere Stellen
        val old = prefs.oldProfile
        if (old.isNotEmpty()) {
            if (loaded!!.isEmpty()) adopt(old, prefs.old("homeNet"), prefs.old("homeDomains"), prefs.oldKeepalive, store.homes)
            prefs.forgetOld()
            store.setHomes(emptyList())
        }
        takeOldApps()
        return loaded!!
    }

    /** Bis Version 1.2 galt eine App-Auswahl für alle Verbindungen. Jede bekommt sie als Anfang. */
    @Synchronized fun takeOldApps() {
        val old = store.apps.filterValues { it.oldHome != HomeAccess.OFF }
        if (old.isEmpty() || all.isEmpty()) return
        save(all.map { v -> v.copy(apps = old.mapValues { it.value.oldHome } + v.apps) })
        store.setApps(old.mapValues { it.value.copy(oldHome = HomeAccess.OFF) })
    }

    /** Verbindungen, auf die eine App für ihr Internet festgelegt ist. */
    fun only(pkg: String) = all.filter { it.access(pkg) == HomeAccess.ALL }
    fun setAccess(id: String, pkg: String, a: HomeAccess) = change(id) { it.copy(apps = if (a == HomeAccess.OFF) it.apps - pkg else it.apps + (pkg to a)) }

    fun find(id: String?) = all.firstOrNull { it.id == id }

    @Synchronized private fun save(list: List<Vpn>) { loaded = list; prefs.vpns = if (list.isEmpty()) "" else JSONArray(list.map { it.json() }).toString(); changed() }

    /** Fügt hinzu oder ersetzt. Gibt es zwei mit gleichem Namen, bekommt die neue eine Nummer. */
    @Synchronized fun put(v: Vpn): Vpn {
        val others = all.filter { it.id != v.id }.map { it.name.lowercase() }.toSet()
        val base = v.name.trim().ifEmpty { "VPN" }.take(40)
        val named = v.copy(name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it.lowercase() !in others })
        save(if (find(v.id) != null) all.map { if (it.id == v.id) named else it } else all + named)
        return named
    }
    @Synchronized fun change(id: String, f: (Vpn) -> Vpn) { find(id)?.let { put(f(it)) } }

    @Synchronized fun remove(id: String) {
        // War es die eingeschaltete, darf nicht still eine andere einspringen
        if (active?.id == id) prefs.homeOn = false
        if (prefs.vpnId == id) prefs.vpnId = ""
        save(all.filter { it.id != id })
    }

    /** Schaltet diese Verbindung ein und damit jede andere aus. */
    @Synchronized fun turn(id: String, on: Boolean) {
        if (on) { prefs.vpnId = id; prefs.homeOn = true } else if (active?.id == id) prefs.homeOn = false
        changed()
    }

    /** Übernimmt ein Profil aus Version 1.1 oder älter. */
    @Synchronized fun adopt(profile: String, net: String, domains: String, keepalive: Boolean, homes: List<HomePrint>) {
        if (profile.isEmpty()) return
        val v = Vpn(newId(), c.getString(R.string.vpn_first_name), profile, net, domains, keepalive, homes)
        prefs.vpnId = v.id
        put(v)
    }
    fun json() = JSONArray(all.map { it.json() })
    @Synchronized fun restore(l: List<Vpn>) = save(l)

    companion object {
        fun newId() = java.util.UUID.randomUUID().toString().take(8)
        fun read(a: JSONArray) = List(a.length()) { Vpn.of(a.getJSONObject(it)) }
        private fun parse(s: String): List<Vpn> = try { if (s.isEmpty()) emptyList() else read(JSONArray(s)) } catch (_: Exception) { emptyList() }
    }
}
