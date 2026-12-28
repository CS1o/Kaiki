package io.github.cs1o.kaiki.screen

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppInfo
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.data.Entry
import io.github.cs1o.kaiki.data.NetRight
import io.github.cs1o.kaiki.data.Vpn
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.DomainRules
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.Lists
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.WRAP
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.iconButton
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.pill
import io.github.cs1o.kaiki.ui.rounded
import io.github.cs1o.kaiki.ui.row
import io.github.cs1o.kaiki.ui.toast
import io.github.cs1o.kaiki.vpn.Waechter

/** Eine App: was sie darf und welche Domains sie gerade ansprechen will. */
class AppActivity : Screen() {
    private lateinit var info: AppInfo
    private lateinit var top: Cards
    private lateinit var live: Cards
    private lateinit var scroll: ScrollView
    private var shown = ""
    private var s get() = core.store.app(info.pkg); set(v) = core.store.setApp(info.pkg, v)
    private val tick = object : Runnable { override fun run() { load(); scroll.postDelayed(this, 1500) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        info = core.apps.find(intent.getStringExtra("pkg").orEmpty()) ?: return finish()
        body.addView(row {
            setPaddingRelative(dp(8), dp(8), dp(12), dp(8))
            addView(iconButton(R.drawable.ic_back, R.string.back, p.text) { finish() })
            addView(ImageView(context).apply { setImageDrawable(core.apps.icon(info.pkg)) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(8); marginEnd = dp(12) })
            addView(column { addView(label(info.label, 20f, p.text, true).apply { setSingleLine() }); addView(label(info.pkg, 12f, p.textDim).apply { setSingleLine() }) }, io.github.cs1o.kaiki.ui.weight())
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        val a = column()
        val b = column()
        top = Cards(this, p, a)
        live = Cards(this, p, b)
        scroll = ScrollView(this).apply { addView(column { setPadding(dp(16), 0, dp(16), dp(32)); addView(a); addView(b) }); isVerticalScrollBarEnabled = false }
        body.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        settings()
    }

    /** Was die App übertragen hat, eine Zeile je Zeitraum. Leer ohne die Freigabe in Android. */
    private var traffic = ""
    private fun count() = core.background.execute {
        val now = System.currentTimeMillis()
        val text = if (!core.usage.allowed || info.net == NetRight.NEVER) "" else listOf(R.string.last_24 to 1, R.string.last_7 to 7, R.string.last_30 to 30).joinToString("\n") { (name, days) ->
            core.usage.app(info.uid, now - days * io.github.cs1o.kaiki.data.Journal.DAY).let { "${getString(name)}: ${Texts.flow(this, it)}" }
        }
        if (text != traffic) runOnUiThread { traffic = text; if (!isDestroyed) settings() }
    }

    override fun onResume() {
        super.onResume()
        if (!::scroll.isInitialized) return
        shown = ""
        count()
        settings()
        scroll.post(tick)
        // Vielleicht kommt man gerade aus den Android-Einstellungen zurück
        core.background.execute { if (core.apps.refresh()) runOnUiThread { if (!isDestroyed) { info = core.apps.find(info.pkg) ?: return@runOnUiThread finish(); settings(); shown = ""; load() } } }
    }
    override fun onPause() { super.onPause(); if (::scroll.isInitialized) scroll.removeCallbacks(tick) }

    private fun change(f: (AppSetting) -> AppSetting) { s = f(s); settings(); shown = ""; load() }

    private fun settings() {
        val s = s
        top.clear()
        if (info.net != NetRight.YES) {
            top.section()
            top.warn(getString(if (info.net == NetRight.NEVER) R.string.no_net else R.string.net_revoked), getString(if (info.net == NetRight.NEVER) R.string.no_net_text else R.string.net_revoked_text), if (info.net == NetRight.NEVER) null else {
                { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", info.pkg, null))) }
            })
            // Ohne Netzrecht gibt es nichts zu regeln
            if (info.net == NetRight.NEVER) return top.shape()
        }
        top.section(R.string.access)
        top.radio(R.string.allowed, R.string.allowed_text, !s.direct && !s.blocked) { change { it.copy(direct = false, blockWifi = false, blockMobile = false) } }
        top.radio(R.string.blocked, R.string.blocked_text, !s.direct && s.blocked) { change { it.copy(direct = false, blockWifi = true, blockMobile = true) } }
        top.radio(R.string.direct, R.string.direct_text, s.direct) { change { it.copy(direct = true, blockWifi = false, blockMobile = false, strict = false) } }
        if (!s.direct) {
            if (!s.blocked) {
                top.toggle(R.string.block_wifi, 0, s.blockWifi) { on -> change { it.copy(blockWifi = on) } }
                top.toggle(R.string.block_mobile, 0, s.blockMobile) { on -> change { it.copy(blockMobile = on) } }
            }
            if (s.blockWifi || s.blockMobile) {
                top.toggle(R.string.notify, R.string.notify_text, s.notify) { on -> change { it.copy(notify = on) } }
                top.toggle(R.string.strict, R.string.strict_text, s.strict) { on -> change { it.copy(strict = on) } }
            }
            top.toggle(R.string.use_lists, R.string.use_lists_text, s.lists) { on -> change { it.copy(lists = on) } }
            connections()
        }
        if (traffic.isNotEmpty()) { top.section(); top.line(getString(R.string.data_usage), traffic) }
        top.shape()
    }

    /** Welche VPN-Verbindung diese App benutzen darf und wofür. */
    private fun connections() {
        val all = core.vpns.all
        val active = core.vpns.active
        val one = all.singleOrNull()
        top.section(getString(R.string.home_vpn) + if (one != null) ": ${one.name}" else "")
        if (all.isEmpty()) return Unit.also { top.action(R.string.not_set_up, getString(R.string.not_set_up_text)) { startActivity(Intent(this, HomeActivity::class.java)) } }
        if (active == null) top.action(R.string.vpn_none_on, getString(R.string.vpn_none_on_text)) { startActivity(Intent(this, HomeActivity::class.java)) }
        fun set(v: Vpn, a: HomeAccess) {
            if (a == HomeAccess.ALL && v.config?.allTraffic4 != true) Popup(this).setTitle(getString(R.string.only_home, v.name)).setMessage(R.string.only_home_missing).setPositiveButton(android.R.string.ok, null).show()
            core.vpns.setAccess(v.id, info.pkg, a)
            settings()
        }
        if (one != null) {
            val now = one.access(info.pkg)
            top.radio(R.string.home_off, R.string.home_off_text, now == HomeAccess.OFF) { set(one, HomeAccess.OFF) }
            top.radio(R.string.home_net, R.string.home_net_text, now == HomeAccess.HOME) { set(one, HomeAccess.HOME) }
            top.radio(getString(R.string.only_home, one.name), getString(R.string.only_home_text), now == HomeAccess.ALL) { set(one, HomeAccess.ALL) }
        } else {
            // Bei mehreren Verbindungen je eine Zeile, sonst wird die Seite endlos
            for (v in all) {
                val names = listOf(getString(R.string.home_off), getString(R.string.home_net), getString(R.string.only_home, v.name))
                top.line(v.name + if (v.id == active?.id) " · " + getString(R.string.on) else "", names[v.access(info.pkg).ordinal]) {
                    Popup(this).setTitle(v.name).setSingleChoiceItems(names.toTypedArray(), v.access(info.pkg).ordinal) { d, i -> d.dismiss(); set(v, HomeAccess.entries[i]) }.show()
                }
            }
        }
        core.vpns.only(info.pkg).takeIf { it.isNotEmpty() }?.let { only -> top.note(getString(R.string.only_note, only.joinToString { it.name }) + if (only.any { it.homes.isNotEmpty() && it.homeDirect }) " " + getString(R.string.only_note_home) else "") }
    }

    // --- Domains -----------------------------------------------------------------------------

    private fun load() {
        core.background.execute {
            val all = core.journal.domains(info.uid)
            val rules = s.domains
            val key = all.joinToString { "${it.name}${it.ok}${it.count}" } + rules + s.direct + Waechter.on
            if (key != shown) runOnUiThread { if (!isDestroyed) { shown = key; domains(all, rules) } }
        }
    }

    private fun domains(all: List<Entry>, rules: Map<String, Boolean>) {
        val y = scroll.scrollY
        live.clear()
        if (info.net == NetRight.NEVER) return
        live.section(getString(R.string.domains), if (all.isEmpty()) null else pill(getString(R.string.clear_all), p.accentSoft, p.onAccentSoft) { clearAll(rules.isNotEmpty()) }.apply { minHeight = dp(36); setPadding(dp(16), dp(4), dp(16), dp(4)) })
        live.list.addView(row {
            setPadding(0, 0, 0, dp(10))
            (packageManager.getLaunchIntentForPackage(info.pkg) ?: packageManager.getLeanbackLaunchIntentForPackage(info.pkg))?.let { i -> addView(pill(getString(R.string.launch), p.accentSoft, p.onAccentSoft) { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }) }
            addView(pill(getString(R.string.add_domain), p.accentSoft, p.onAccentSoft) { add() })
        }, live.list.childCount - 1)
        val matcher = DomainRules(rules)
        val named = HashSet<String>()
        for (e in all) {
            val rule = matcher.match(e.name)
            rule?.let { named += it.first }
            row(e.name, rule?.second, "${Texts.reason(this, e)} · ${Texts.time(this, e.time)}" + if (e.count > 1) " · ×${e.count}" else "", e.ok, e)
        }
        // Regeln, zu denen noch nichts aufgetaucht ist
        for ((d, ok) in rules) if (d !in named) row(d, ok, getString(R.string.rule_only), ok, null)
        if (all.isEmpty() && rules.isEmpty()) live.note(if (s.direct) R.string.domains_direct else if (!Waechter.on) R.string.domains_off else R.string.domains_empty)
        live.shape()
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** Löscht die Anfragen dieser App, auf Wunsch auch ihre Regeln. */
    private fun clearAll(rules: Boolean) {
        fun run(alsoRules: Boolean) = core.background.execute {
            core.journal.clear(info.uid)
            if (alsoRules) s = s.copy(domains = emptyMap())
            runOnUiThread { shown = ""; load() }
        }
        val b = Popup(this).setTitle(R.string.clear_all)
        if (!rules) b.setMessage(R.string.clear_app_text).setPositiveButton(R.string.delete) { _, _ -> run(false) }.setNegativeButton(android.R.string.cancel, null).show()
        else b.setItems(arrayOf(getString(R.string.clear_requests), getString(R.string.clear_requests_rules)), listOf(getString(R.string.clear_requests_text), getString(R.string.clear_requests_rules_text))) { _, i -> run(i == 1) }.show()
    }

    private fun row(name: String, rule: Boolean?, text: String, ok: Boolean, e: Entry?) {
        val state = rule ?: ok
        val mark = label(getString(if (state) R.string.is_allowed else R.string.is_blocked), 12f, if (state) p.onAccentSoft else p.onStop, true).apply {
            background = rounded(if (state) p.accentSoft else p.stopSoft, dp(12f).toFloat())
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        live.line(name, text, null, mark) { choose(name, rule, e) }
    }

    private fun choose(name: String, rule: Boolean?, e: Entry?) {
        val address = Lists.clean(name.removePrefix("*.")) == null || Cidr.literal(name.substringBeforeLast(':')) != null
        if (address) { Popup(this).setTitle(name).setMessage(R.string.address_text).setPositiveButton(android.R.string.ok, null).show(); return }
        val items = ArrayList<Pair<String, () -> Unit>>()
        val base = name.removePrefix("*.")
        fun rule(d: String, v: Boolean?) { core.store.setRule(info.pkg, d, v); shown = ""; load() }
        if (rule != true) {
            items += getString(R.string.allow_always) to { rule(base, true) }
            items += getString(R.string.allow_sub, parent(base)) to { rule("*.${parent(base)}", true) }
            if (e != null && Waechter.on) items += getString(R.string.allow_15) to { Waechter.engine?.allowFor(info.uid, base, Waechter.PAUSE_MS); toast(R.string.allowed_15) }
        }
        if (rule != false) items += getString(R.string.block_always) to { rule(base, false) }
        val own = DomainRules(s.domains).match(base)
        if (own != null) items += getString(R.string.remove_rule, own.first) to { rule(own.first, null) }
        Popup(this).setTitle(name).also { if (e != null) it.setMessage(Texts.reason(this, e)) }.setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun add() = ask(R.string.add_domain, "beispiel.de, *.beispiel.de", "") { raw ->
        val t = raw.trim().lowercase()
        val d = Lists.clean(t) ?: return@ask toast(R.string.bad_domain)
        val name = if (t.startsWith("*.")) "*.$d" else d
        Popup(this).setTitle(name).setItems(arrayOf(getString(R.string.allow_always), getString(R.string.block_always))) { _, i -> core.store.setRule(info.pkg, name, i == 0); shown = ""; load() }.show()
    }

    companion object {
        fun intent(c: Context, pkg: String): Intent = Intent(c, AppActivity::class.java).putExtra("pkg", pkg).setData(android.net.Uri.fromParts("app", pkg, null))

        /** Der Bereich über einem Namen: aus api.eu.beispiel.de wird beispiel.de. Bei Endungen wie co.uk bleibt eine Stufe mehr. */
        fun parent(d: String): String {
            val l = d.split('.')
            if (l.size <= 2) return d
            val two = l[l.size - 2].length <= 3 && l.last().length == 2
            return l.takeLast(if (two) 3 else 2).joinToString(".")
        }
    }
}
