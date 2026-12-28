package io.github.cs1o.kaiki.screen

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.LinearLayout
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.Vpn
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.WgConfig
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.toast
import io.github.cs1o.kaiki.vpn.Waechter

/** Eine VPN-Verbindung: Name, Zustand, Zuhause-Erkennung und Einzelheiten. */
class VpnActivity : ImportScreen() {
    private val id get() = intent.getStringExtra("id").orEmpty()
    private val vpn: Vpn? get() = core.vpns.find(id)
    private val on get() = core.vpns.active?.id == id
    private var statusLine: LinearLayout? = null
    private var title = ""
    private val refresh = { draw() }
    private val tick = object : Runnable { override fun run() { statusLine?.let { cards.setText(it, details()) }; scroll.postDelayed(this, 1000) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = vpn?.name ?: return finish()
        frame(title)
    }
    override fun onResume() { super.onResume(); if (vpn == null) return finish(); core.watch(refresh); draw(); scroll.post(tick) }
    override fun onPause() { super.onPause(); core.unwatch(refresh); if (title.isNotEmpty()) scroll.removeCallbacks(tick) }

    private fun change(f: (Vpn) -> Vpn) { core.vpns.change(id, f); draw() }

    private fun draw() {
        val v = vpn ?: return
        // Die Überschrift ist der Name, nach dem Umbenennen einmal neu aufbauen
        if (v.name != title) return recreate()
        val cfg = v.config
        val y = scroll.scrollY
        cards.clear()
        cards.section()
        cards.toggle(R.string.vpn_on, R.string.home_toggle_text, on) { core.vpns.turn(id, it) }
        statusLine = cards.line(getString(R.string.state), details())
        cards.action(R.string.vpn_name, v.name) { ask(R.string.vpn_name, getString(R.string.vpn_first_name), v.name) { t -> if (t.isNotBlank()) change { it.copy(name = t) } } }
        cards.action(R.string.test, getString(R.string.test_text)) { test() }

        cards.section(R.string.tab_apps)
        cards.action(R.string.home_apps, "…") { startActivity(PickActivity.intent(this, id)) }.let { line ->
            core.background.execute {
                val names = core.apps.sorted.filter { it.pkg in v.apps }.joinToString { it.label }
                runOnUiThread { cards.setText(line, names.ifEmpty { getString(R.string.home_apps_none) }) }
            }
        }
        cards.note(R.string.home_apps_note)

        cards.section(R.string.at_home_title)
        val now = Waechter.print()
        val known = now != null && v.homes.any { it.matches(now) }
        if (now != null && !known) cards.action(R.string.i_am_home, getString(R.string.i_am_home_text, listOf(now.gateway4, now.domain).filter { it.isNotEmpty() }.joinToString(", "))) { change { it.copy(homes = it.homes + now) }; toast(R.string.home_saved) }
        else cards.line(getString(if (known) R.string.at_home else R.string.home_unknown), getString(if (known) R.string.at_home_text else if (Waechter.on) R.string.home_unknown_text else R.string.home_unknown_off))
        if (v.homes.isNotEmpty()) cards.toggle(getString(R.string.home_direct), getString(R.string.home_direct_text, v.name), v.homeDirect) { x -> core.vpns.change(id) { it.copy(homeDirect = x) } }
        if (v.homes.isNotEmpty()) cards.action(R.string.forget_homes, resources.getQuantityString(R.plurals.homes, v.homes.size, v.homes.size)) { change { it.copy(homes = emptyList()) } }

        // Ohne IPv6-Adresse sehen sich viele Router zum Verwechseln ähnlich
        if (v.homes.any { it.gateway6.isEmpty() }) cards.note(R.string.home_weak)
        cards.section(R.string.details)
        cards.action(R.string.home_range, v.nets.joinToString().ifEmpty { getString(R.string.home_range_missing) }) {
            ask(R.string.home_range, "192.168.178.0/24", v.nets.joinToString()) { t ->
                val parts = t.split(',', ' ').filter { it.isNotBlank() }
                if (parts.any { Cidr.parse(it) == null }) toast(R.string.bad_range) else change { it.copy(net = parts.joinToString(",")) }
            }
        }
        cards.action(R.string.home_domains, v.names.joinToString().ifEmpty { getString(R.string.home_domains_none) }) {
            ask(R.string.home_domains, "fritz.box, meinedomain.de", v.domains) { t -> change { it.copy(domains = t.trim()) } }
        }
        cards.line(getString(R.string.server), v.servers)
        if (cfg?.amnezia != null) cards.line(getString(R.string.amnezia_on), getString(R.string.amnezia_text))
        cards.line(getString(R.string.dns_home), cfg?.dns.orEmpty().joinToString { it.hostAddress!! }.ifEmpty { "–" })
        cards.toggle(R.string.keepalive, R.string.keepalive_text, v.keepalive) { x -> core.vpns.change(id) { it.copy(keepalive = x) } }
        sources(R.string.replace_profile)
        cards.section()
        cards.action(R.string.delete_vpn, null) {
            Popup(this).setTitle(R.string.delete_vpn).setMessage(getString(R.string.delete_profile_text) + if (HomeAccess.ALL in v.apps.values) "\n\n" + getString(R.string.delete_vpn_only) else "").setPositiveButton(R.string.delete) { _, _ -> core.vpns.remove(id); finish() }.setNegativeButton(android.R.string.cancel, null).show()
        }
        cards.shape()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun details(): String {
        if (!on) return getString(R.string.off)
        val peer = Waechter.engine?.wireGuard?.peers?.firstOrNull() ?: return HomeActivity.status(this)
        if (peer.lastHandshake == 0L) return HomeActivity.status(this)
        return HomeActivity.status(this) + "\n" + getString(R.string.handshake, Texts.ago(this, SystemClock.elapsedRealtime() - peer.lastHandshake)) + "\n↓ ${Texts.bytes(peer.receivedBytes)}   ↑ ${Texts.bytes(peer.sentBytes)}"
    }

    private fun test() {
        if (!on) return toast(R.string.vpn_test_off)
        val peer = Waechter.engine?.wireGuard?.peers?.firstOrNull() ?: return toast(if (!Waechter.on) R.string.test_off else if (Waechter.state?.outside?.atHome == true) R.string.at_home else R.string.off)
        val before = peer.lastHandshake
        peer.connect()
        toast(R.string.testing)
        var tries = 0
        fun look() {
            if (isDestroyed) return
            if (peer.lastHandshake != before) return Popup(this).setTitle(R.string.test_ok).setMessage(R.string.test_ok_text).setPositiveButton(android.R.string.ok, null).show().let { }
            if (++tries < 24) scroll.postDelayed({ look() }, 500) else Popup(this).setTitle(R.string.test_bad).setMessage(R.string.test_bad_text).setPositiveButton(android.R.string.ok, null).show()
        }
        look()
    }

    /** Tauscht nur das Profil. Name und gemerkte WLANs bleiben. */
    override fun take(text: String, cfg: WgConfig, name: String) {
        Popup(this).setTitle(R.string.profile_use).setMessage(summary(cfg))
            .setPositiveButton(R.string.use) { _, _ -> change { it.copy(profile = text, net = guess(cfg)) } }.setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        fun intent(c: Context, id: String): Intent = Intent(c, VpnActivity::class.java).putExtra("id", id)
    }
}
