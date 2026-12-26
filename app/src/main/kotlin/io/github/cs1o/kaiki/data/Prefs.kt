package io.github.cs1o.kaiki.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.cs1o.kaiki.net.Servers
import io.github.cs1o.kaiki.net.Way
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Mode { AUTO, SAVE, FULL }

class Prefs(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun put(k: String, v: Any) = p.edit().apply { when (v) { is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Long -> putLong(k, v); else -> putString(k, v.toString()) } }.apply()

    var on: Boolean get() = p.getBoolean("on", false); set(v) = put("on", v)
    var pausedUntil: Long get() = p.getLong("pausedUntil", 0); set(v) = put("pausedUntil", v)
    var homeOn: Boolean get() = p.getBoolean("homeOn", true); set(v) = put("homeOn", v)
    var mode: Mode get() = Mode.entries[p.getInt("mode", 0)]; set(v) = put("mode", v.ordinal)
    /** Kennung aus Servers.PRESETS. Bis Version 1.0 stand hier eine Nummer. */
    var dnsId: String get() = p.getString("dnsId", null) ?: when (p.getInt("dns", 0)) { -1 -> Servers.OWN; 1 -> "dns4eu"; 2 -> "cloudflare"; else -> "quad9" }; set(v) = put("dnsId", v)
    var dnsWay: Way get() = Way.entries[p.getInt("dnsWay", 0)]; set(v) = put("dnsWay", v.ordinal)
    /** Springt ein, wenn der Hauptserver nicht antwortet. Leer heißt: keiner. */
    var backupId: String get() = p.getString("backupId", "")!!; set(v) = put("backupId", v)
    var backupWay: Way get() = Way.entries[p.getInt("backupWay", 0)]; set(v) = put("backupWay", v.ordinal)
    var nextId: String get() = p.getString("nextId", "")!!; set(v) = put("nextId", v)
    var dnsOwn: String get() = p.getString("dnsOwn", "")!!; set(v) = put("dnsOwn", v)
    var stopBypass: Boolean get() = p.getBoolean("stopBypass", true); set(v) = put("stopBypass", v)
    var needDns: Boolean get() = p.getBoolean("needDns", false); set(v) = put("needDns", v)
    var blockNew: Boolean get() = p.getBoolean("blockNew", false); set(v) = put("blockNew", v)
    /** Welche der eingerichteten Verbindungen zuletzt gewählt war. */
    var vpnId: String get() = p.getString("vpnId", "")!!; set(v) = put("vpnId", v)
    /** Stunden zwischen zwei Prüfungen der Listen, 0 heißt aus. */
    var updateEvery: Int get() = p.getInt("updateEvery", if (p.getBoolean("autoUpdate", true)) 24 else 0); set(v) = put("updateEvery", v)
    var updateWifi: Boolean get() = p.getBoolean("updateWifi", true); set(v) = put("updateWifi", v)
    var lastUpdate: Long get() = p.getLong("lastUpdate", 0); set(v) = put("lastUpdate", v)
    /** Tage, 0 heißt: nichts aufschreiben. */
    var keepLog: Int get() = p.getInt("keepLog", 7); set(v) = put("keepLog", v)
    var oled: Boolean get() = p.getBoolean("oled", false); set(v) = put("oled", v)
    var dynamicColors: Boolean get() = p.getBoolean("dynamicColors", true); set(v) = put("dynamicColors", v)
    var theme: Int get() = p.getInt("theme", 0); set(v) = put("theme", v)
    var language: String get() = p.getString("language", "")!!; set(v) = put("language", v)
    var seeded: Boolean get() = p.getBoolean("seeded", false); set(v) = put("seeded", v)
    /** Über IPv6 hat es zuletzt mit dem Heim-Router geklappt. */
    var home6: Boolean get() = p.getBoolean("home6", false); set(v) = put("home6", v)

    /** Die VPN-Verbindungen enthalten geheime Schlüssel und liegen deshalb nur verschlüsselt im Speicher. */
    var vpns: String
        get() = secret("vpns")
        set(v) = if (v.isEmpty()) p.edit().remove("vpns").apply() else put("vpns", Vault.seal(v))
    private fun secret(k: String) = try { p.getString(k, null)?.let { Vault.open(it) } ?: "" } catch (_: Exception) { "" }

    // Angaben aus Version 1.1 und älter, damals gab es nur ein Profil
    val oldProfile: String get() = secret("profile")
    fun old(k: String): String = p.getString(k, "")!!
    val oldKeepalive get() = p.getBoolean("keepaliveAlways", false)
    fun forgetOld() = p.edit().remove("profile").remove("homeNet").remove("homeDomains").remove("keepaliveAlways").apply()

    fun export(): Map<String, Any> = p.all.filterKeys { it in KEEP }.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    fun import(m: Map<String, Any>) {
        // Eine Sicherung aus Version 1.0 kennt nur die alten Angaben, dann dürfen die neuen nicht im Weg stehen
        p.edit().apply { for (k in listOf("dnsId", "dnsWay", "backupId", "backupWay", "nextId", "updateEvery", "updateWifi", "vpnId")) if (k !in m) remove(k) }.apply()
        m.forEach { (k, v) -> if (k in KEEP) put(k, v) }
    }

    companion object {
        private val KEEP = setOf("homeOn", "mode", "dns", "dnsId", "dnsWay", "backupId", "backupWay", "nextId", "dnsOwn", "stopBypass", "needDns", "blockNew", "vpnId", "autoUpdate", "updateEvery", "updateWifi", "keepLog", "oled", "dynamicColors", "theme")
    }
}

/** Verschlüsselt mit einem Schlüssel, den Android im Sicherheitsspeicher hält und nie herausgibt. */
private object Vault {
    private const val NAME = "profil"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun seal(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    fun open(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
}
