package io.github.cs1o.kaiki.data

import io.github.cs1o.kaiki.Core
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Sicherung als Datei, mit Passwort verschlüsselt, weil der VPN-Schlüssel darin steckt. */
object Backup {
    /** So begann schon die Datei, als die App noch Pförtner hieß. Es bleibt dabei, damit alte Sicherungen lesbar sind. */
    private val MAGIC = "PFOERTNER1".toByteArray()
    private const val ROUNDS = 310_000

    private fun key(password: String, salt: ByteArray) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, ROUNDS, 256)).encoded, "AES",
    )

    fun write(core: Core, password: String): ByteArray {
        val o = JSONObject().put("store", core.store.json()).put("prefs", JSONObject(core.prefs.export())).put("vpns", core.vpns.json())
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt)) }
        return MAGIC + salt + c.iv + c.doFinal(o.toString().toByteArray())
    }

    /** Wirft eine Ausnahme bei falschem Passwort oder beschädigter Datei. Dann bleibt alles, wie es war. */
    fun read(core: Core, data: ByteArray, password: String) {
        require(data.size > MAGIC.size + 44 && data.copyOf(MAGIC.size).contentEquals(MAGIC))
        val at = MAGIC.size
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, data.copyOfRange(at, at + 16)), GCMParameterSpec(128, data, at + 16, 12)) }
        val o = JSONObject(String(c.doFinal(data, at + 28, data.size - at - 28)))
        val prefs = o.getJSONObject("prefs")
        val store = o.getJSONObject("store")
        val list = o.optJSONArray("vpns")?.let { Vpns.read(it) }
        core.prefs.import(prefs.keys().asSequence().associateWith { prefs.get(it) })
        core.vpns.restore(list.orEmpty())
        // Sicherungen bis Version 1.1 kennen nur ein Profil
        if (list == null) {
            val h = store.optJSONArray("homes") ?: JSONArray()
            core.vpns.adopt(o.optString("profile"), prefs.optString("homeNet"), prefs.optString("homeDomains"), prefs.optBoolean("keepaliveAlways"), List(h.length()) { HomePrint.of(h.getJSONObject(it)) })
        }
        store.remove("homes")
        core.store.restore(store)
        core.vpns.takeOldApps()
    }
}
