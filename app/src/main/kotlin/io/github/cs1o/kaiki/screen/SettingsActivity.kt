package io.github.cs1o.kaiki.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.cs1o.kaiki.Languages
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.Backup
import io.github.cs1o.kaiki.data.Mode
import io.github.cs1o.kaiki.net.DnsServer
import io.github.cs1o.kaiki.net.Filters
import io.github.cs1o.kaiki.net.Logs
import io.github.cs1o.kaiki.net.Maker
import io.github.cs1o.kaiki.net.Makers
import io.github.cs1o.kaiki.net.Servers
import io.github.cs1o.kaiki.net.Way
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.WRAP
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.field
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.row
import io.github.cs1o.kaiki.ui.toast
import io.github.cs1o.kaiki.vpn.Waechter
import java.time.LocalDate

/** Einstellungen: eine Übersicht und je Thema eine Unterseite. */
class SettingsActivity : Screen() {
    private val prefs get() = core.prefs
    private lateinit var c: Cards
    private lateinit var scroll: ScrollView
    private val page get() = intent.getStringExtra("page").orEmpty()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header(getString(TITLES[page] ?: R.string.settings))
        val list = column { setPadding(dp(16), 0, dp(16), dp(32)) }
        c = Cards(this, p, list)
        scroll = ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
        body.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }
    private val refresh = { build() }
    private val choosing get() = page == SERVER || page == BACKUP
    override fun onResume() { super.onResume(); if (stale()) return recreate(); if (choosing) core.watch(refresh); build() }
    override fun onPause() { super.onPause(); core.unwatch(refresh) }

    private fun build() {
        val y = scroll.scrollY
        c.clear()
        when (page) { DNS -> dns(); SERVER -> servers(false); BACKUP -> servers(true); MODE -> mode(); LOG -> log(); LOOK -> look(); SYSTEM -> system(); PLACES -> places(); else -> overview() }
        c.shape()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun overview() {
        c.section()
        fun sub(icon: Int, id: String, text: CharSequence) = c.entry(icon, TITLES[id]!!, text) { startActivity(page(this, id)) }
        sub(R.drawable.ic_sliders, MODE, modes()[prefs.mode.ordinal])
        sub(R.drawable.ic_list, LOG, days()[KEEP.indexOf(prefs.keepLog).coerceAtLeast(0)])
        c.section()
        sub(R.drawable.ic_palette, LOOK, getString(R.string.look_text))
        c.entry(R.drawable.ic_globe, R.string.language, Languages.current(this).let { if (it.isEmpty()) getString(R.string.language_system) else Languages.name(it) }) { language() }
        sub(R.drawable.ic_settings, SYSTEM, getString(R.string.system_text))
        c.section()
        sub(R.drawable.ic_link, PLACES, getString(R.string.places_text))
        c.entry(R.drawable.ic_info, R.string.about, getString(R.string.about_text, packageManager.getPackageInfo(packageName, 0).versionName)) { about() }
    }

    /** Wem was gehört. Die eigene Lizenz und die der Kotlin-Bibliothek müssen mitgeliefert werden. */
    private fun about() {
        Popup(this).setTitle(R.string.about).setMessage(R.string.credits).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.licenses) { _, _ -> Popup(this).setTitle(R.string.licenses).setMessage(listOf("LICENSE.txt", "Apache-2.0.txt").joinToString("\n\n\n") { f -> assets.open(f).bufferedReader().use { it.readText() } }).setPositiveButton(android.R.string.ok, null).show() }.show()
    }

    private fun dns() {
        c.section()
        val main = core.server()
        val backup = core.backup()
        c.action(R.string.dns_main, "${main.flag} ${main.name} · ${way(main, prefs.dnsWay)}".trim()) { startActivity(page(this, SERVER)) }
        c.action(R.string.dns_backup, if (backup == null) getString(R.string.dns_no_backup) else "${backup.flag} ${backup.name} · ${way(backup, prefs.backupWay)}".trim()) { startActivity(page(this, BACKUP)) }
        c.note(R.string.dns_note)
        c.section()
        c.toggle(R.string.stop_bypass, R.string.stop_bypass_text, prefs.stopBypass) { prefs.stopBypass = it; Waechter.refresh() }
        c.toggle(R.string.need_dns, R.string.need_dns_text, prefs.needDns) { prefs.needDns = it; Waechter.refresh() }
    }
    private fun way(s: DnsServer, wish: Way) = getString(WAYS[s.way(wish)]!!)

    /** Die Auswahl der Server, für den Hauptserver und den Ersatz gleich. */
    private fun servers(second: Boolean) {
        val chosen = if (second) prefs.backupId else core.server().id
        val wish = if (second) prefs.backupWay else prefs.dnsWay
        fun set(id: String, w: Way) {
            if (second) { prefs.backupId = id; prefs.backupWay = w } else { prefs.dnsId = id; prefs.dnsWay = w; if (prefs.backupId == id) prefs.backupId = "" }
            Waechter.serverChanged()
            build()
        }
        fun pick(s: DnsServer) {
            if (s.ways.size == 1) return set(s.id, s.ways[0])
            var at = if (s.id == chosen) s.ways.indexOf(wish).coerceAtLeast(0) else 0
            val b = Popup(this).setTitle(s.name).setOptions(R.string.way_question, s.ways.map { getString(WAYS[it]!!) }, s.ways.map { getString(WAY_TEXTS[it]!!) }, at) { at = it }
            facts(s)?.let { b.setView(it) }
            Makers.of(s)?.let { m -> b.setNegativeButton(R.string.policy) { _, _ -> open(Intent(Intent.ACTION_VIEW, Uri.parse(m.policy))) } }
            b.setPositiveButton(R.string.use) { _, _ -> set(s.id, s.ways[at]) }.show()
        }
        val speed = core.speed
        fun flag(s: DnsServer) = if (s.flag.isEmpty()) null else label(s.flag, 24f, p.text).apply {
            contentDescription = country(s.place)
        }
        fun row(s: DnsServer) {
            val on = s.id == chosen
            val how = if (on) getString(R.string.way_active, way(s, wish)) else ""
            val time = speed.results[s.id]?.let { if (it.millis == null) getString(R.string.speed_dead) else getString(if (!speed.running && s.id in speed.best()) R.string.speed_ms_best else R.string.speed_ms, it.millis) } ?: ""
            val extra = when (s.filters) { Filters.FAMILY -> getString(R.string.family_plain); Filters.FAMILY_ADS -> getString(R.string.family_ads); else -> "" }
            // Erste Zeile das Technische, zweite der Datenschutz. Einzelheiten kommen erst beim Antippen
            val lines = listOf(listOf(time, extra, how).filter { it.isNotEmpty() }.joinToString(" · "), privacy(s)).filter { it.isNotEmpty() }
            c.radio(s.name, lines.joinToString("\n"), on, flag(s), { set(s.id, s.ways[0]) }, getString(R.string.dns_quick, s.name)) { pick(s) }
        }
        if (second) c.note(R.string.dns_backup_note)
        c.section()
        c.entry(R.drawable.ic_speed, R.string.speed_test, speedText()) { measure(); build() }
        if (!speed.running && speed.results.isNotEmpty()) c.entry(R.drawable.ic_delete, R.string.speed_reset, getString(R.string.speed_reset_text)) { speed.clear(); build() }
        c.action(R.string.privacy_help, getString(R.string.privacy_help_text)) { Popup(this).setTitle(R.string.privacy_help_title).setMessage(R.string.privacy_help_long).setPositiveButton(android.R.string.ok, null).show() }
        if (second) { c.section(); c.radio(getString(R.string.dns_no_backup), getString(R.string.dns_no_backup_text), chosen.isEmpty()) { set("", Way.AUTO) } }
        // Der Hauptserver taugt nicht als sein eigener Ersatz
        val list = Servers.PRESETS.filter { !second || it.id != core.server().id }
        for ((title, some) in list.groupBy { FILTERS[it.filters]!! }) {
            c.section(title)
            // Nach Alphabet, nach einer Messung steht in jeder Gruppe der schnellste oben
            val sorted = some.sortedBy { it.name.lowercase() }
            (if (speed.running) sorted else sorted.sortedBy { speed.results[it.id]?.let { r -> r.millis ?: Int.MAX_VALUE } ?: 0 }).forEach(::row)
        }
        c.section(R.string.dns_own_group)
        if (!(second && prefs.dnsId == Servers.NEXT)) {
            val own = Servers.next(prefs.nextId)
            if (own != null && chosen == Servers.NEXT) row(own)
            c.radio(getString(R.string.dns_next_id), own?.let { prefs.nextId } ?: getString(R.string.dns_next_id_text), false) {
                ask(R.string.dns_next_id, "abc123", prefs.nextId) { t -> val n = Servers.next(t); if (n == null) toast(R.string.dns_bad) else { prefs.nextId = t.trim().lowercase(); pick(n) } }
            }
        }
        if (!(second && prefs.dnsId == Servers.OWN)) {
            val own = Servers.custom(prefs.dnsOwn)
            if (own != null && chosen == Servers.OWN) row(own)
            c.radio(getString(R.string.dns_own), prefs.dnsOwn.ifEmpty { getString(R.string.dns_own_text) }, false) {
                ask(R.string.dns_own, "dns.beispiel.de, https://…/dns-query", prefs.dnsOwn) { t -> val n = Servers.custom(t); if (n == null) toast(R.string.dns_bad) else { prefs.dnsOwn = t.trim(); pick(n) } }
            }
        }
    }

    private fun country(code: String) = when (code) {
        Servers.WORLD -> getString(R.string.place_world)
        "EU" -> getString(R.string.place_eu)
        "US" -> "USA"
        else -> java.util.Locale("", code).getDisplayCountry(resources.configuration.locales[0])
    }

    /** Der engste Kreis, zu dem der Sitz oder der Standort der Server gehört. */
    private fun eyes(s: DnsServer, m: Maker) = listOf(Makers.eyes(m.seat), Makers.eyes(s.place)).filter { it > 0 }.minOrNull() ?: 0

    /** Eine kurze Zeile für die Liste, zum Beispiel „Sitz Schweiz · No-Log“. */
    private fun privacy(s: DnsServer): String {
        val m = Makers.of(s) ?: return ""
        val parts = ArrayList<String>()
        parts += if (m.seat.isEmpty()) getString(R.string.seat_unknown) else getString(R.string.seat_in, if (m.seat == "EU") "EU" else country(m.seat))
        eyes(s, m).let { if (it > 0) parts += getString(R.string.eyes, it) }
        if (Makers.cloudAct(m)) parts += getString(R.string.cloud_act)
        parts += getString(when (m.logs) { Logs.NONE -> R.string.logs_none; Logs.HOURS -> R.string.logs_hours; Logs.MONTHS -> R.string.logs_months })
        return parts.joinToString(" · ")
    }

    /** Alles Weitere zum Anbieter, erscheint beim Antippen eines Servers. */
    private fun facts(s: DnsServer): android.view.View? {
        val m = Makers.of(s) ?: return null
        val rows = ArrayList<Pair<Int, String>>()
        rows += R.string.fact_maker to m.name + "\n" + when (m.seat) { "" -> getString(R.string.fact_seat_unknown); "EU" -> getString(R.string.fact_seat_eu); else -> country(m.seat) }
        rows += R.string.fact_servers to country(s.place)
        val seat = Makers.eyes(m.seat)
        val place = Makers.eyes(s.place)
        rows += R.string.fact_eyes to when {
            seat > 0 -> getString(R.string.fact_eyes_seat, seat)
            place > 0 -> getString(R.string.fact_eyes_place, place)
            // Verteilte Server stehen immer auch in Mitgliedsländern, bei DNS4EU etwa in Madrid und Paris
            s.place == Servers.WORLD || s.place == "EU" -> getString(R.string.fact_eyes_world)
            else -> getString(R.string.fact_eyes_unknown)
        }
        rows += R.string.cloud_act to getString(if (Makers.cloudAct(m)) R.string.fact_cloud_yes else if (m.id == "blahdns") R.string.fact_cloud_blahdns else R.string.fact_cloud_no)
        rows += R.string.fact_logs to getString(LOGS[m.id]!!)
        rows += R.string.fact_filter to getString(FILTERS[s.filters]!!) + if (m.id == "dns4eu") "\n" + getString(R.string.fact_court) else ""
        return column {
            setPadding(dp(24), 0, dp(24), dp(12))
            for ((title, text) in rows) addView(row {
                gravity = android.view.Gravity.TOP
                setPadding(0, dp(5), 0, dp(5))
                addView(label(getString(title), 13f, p.textDim), LinearLayout.LayoutParams(0, WRAP, 0.34f).apply { marginEnd = dp(10) })
                addView(label(text, 14f, p.text), LinearLayout.LayoutParams(0, WRAP, 0.66f))
            })
        }
    }

    private fun measure() { if (!core.speed.running) core.speed.start(core.servers(), Waechter.outsideNet) { core.notifyUi() } }

    private fun speedText(): String {
        val speed = core.speed
        if (speed.running) return getString(R.string.speed_running, speed.results.size, speed.total)
        val best = speed.best()
        if (best.isEmpty()) return getString(if (speed.at == 0L) R.string.speed_text else R.string.speed_none)
        val names = core.servers().filter { it.id in best }.map { it.name }.sortedBy { it.lowercase() }.joinToString()
        return getString(R.string.speed_best, names, speed.results[best.first()]!!.millis, Texts.time(this, speed.at, false))
    }

    private fun modes() = listOf(getString(R.string.mode_auto), getString(R.string.mode_save), getString(R.string.mode_full))
    private fun mode() {
        c.section()
        fun one(m: Mode, title: Int, text: Int) = c.radio(title, text, prefs.mode == m) { prefs.mode = m; Waechter.refresh(); build() }
        one(Mode.AUTO, R.string.mode_auto, R.string.mode_auto_text)
        one(Mode.SAVE, R.string.mode_save, R.string.mode_save_text)
        one(Mode.FULL, R.string.mode_full, R.string.mode_full_text)
        c.section()
        c.toggle(R.string.block_new, R.string.block_new_text, prefs.blockNew) { prefs.blockNew = it }
        c.section()
        c.action(R.string.vpn_settings, getString(R.string.vpn_settings_text)) { open(Intent(Settings.ACTION_VPN_SETTINGS)) }
    }

    private fun days() = KEEP.map { if (it == 0) getString(R.string.log_none) else resources.getQuantityString(R.plurals.days, it, it) }
    private fun log() {
        c.section()
        c.pick(R.string.keep_log, days(), KEEP.indexOf(prefs.keepLog)) { prefs.keepLog = KEEP[it]; if (KEEP[it] == 0) core.background.execute { core.journal.clear() } }
        c.action(R.string.clear_log, null) { core.background.execute { core.journal.clear(); runOnUiThread { toast(R.string.log_cleared) } } }
        c.note(R.string.log_note)
    }

    private fun look() {
        c.section()
        c.pick(R.string.theme, resources.getStringArray(R.array.themes).toList(), prefs.theme) { prefs.theme = it; core.applyTheme() }
        c.toggle(R.string.oled, R.string.oled_text, prefs.oled) { prefs.oled = it; recreate() }
        c.toggle(R.string.dynamic_colors, R.string.dynamic_colors_text, prefs.dynamicColors) { prefs.dynamicColors = it; recreate() }
    }

    private fun system() {
        c.section(R.string.backup_title)
        c.action(R.string.backup, getString(R.string.backup_text)) { password(R.string.backup) { word = it; result(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "kaiki-${LocalDate.now()}.sicherung"), REQ_SAVE) } }
        c.action(R.string.restore, getString(R.string.restore_text)) { result(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_LOAD) }
        c.section()
        c.action(R.string.app_info, getString(R.string.app_info_text)) { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
    }

    /** Jedes Ziel, zu dem die App selbst Verbindungen aufbaut. Mehr gibt es nicht. */
    private fun places() {
        c.note(R.string.places_intro)
        c.section(R.string.dns_server)
        val plan = core.dnsPlan()
        for ((s, wish) in listOf(plan.main to plan.way, plan.backup to plan.backupWay)) {
            if (s == null) continue
            val w = s.way(wish)
            if (w != Way.DOH) c.line("${s.addresses.firstOrNull() ?: s.host}:${s.port}", getString(R.string.place_dot, s.host))
            if (w != Way.DOT) c.line(Uri.parse(s.doh).host!!, getString(if (w == Way.AUTO) R.string.place_doh_backup else R.string.place_doh))
        }
        c.section(R.string.filter_lists)
        core.store.lists.filter { it.on }.groupBy { Uri.parse(it.url).host.orEmpty() }.forEach { (h, l) -> c.line(h, l.joinToString { it.name }) }
        core.vpns.all.takeIf { it.isNotEmpty() }?.let { all -> c.section(R.string.home_vpn); all.forEach { c.line(it.servers, "${it.name} · " + getString(if (it.id == core.vpns.active?.id) R.string.place_home else R.string.place_home_off)) } }
        c.section(R.string.place_net)
        c.line(getString(R.string.place_local), getString(R.string.place_local_text))
    }

    private fun language() {
        val tags = listOf("") + Languages.TAGS
        Popup(this).setTitle(R.string.language).setSingleChoiceItems(tags.map { if (it.isEmpty()) getString(R.string.language_system) else Languages.name(it) }.toTypedArray(), tags.indexOf(Languages.current(this))) { d, i ->
            d.dismiss()
            if (Languages.choose(this, tags[i])) recreate()
        }.show()
    }

    // --- Sicherung ---------------------------------------------------------------------------

    private var word = ""

    private fun password(title: Int, done: (String) -> Unit) {
        val f = field(p, getString(R.string.password)).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        Popup(this).setTitle(title).setMessage(R.string.password_text).setView(column { setPadding(dp(24), dp(12), dp(24), dp(4)); addView(f, LinearLayout.LayoutParams(MATCH, WRAP)) })
            .setPositiveButton(android.R.string.ok) { _, _ -> if (f.text.length < 8) toast(R.string.password_short) else done(f.text.toString()) }.setNegativeButton(android.R.string.cancel, null).withKeyboard().show()
        f.requestFocus()
    }

    private fun open(i: Intent) = try { startActivity(i) } catch (_: ActivityNotFoundException) { toast(R.string.app_missing) }
    @Suppress("DEPRECATION")
    private fun result(i: Intent, code: Int) = try { startActivityForResult(i, code) } catch (_: ActivityNotFoundException) { toast(R.string.app_missing) }

    @Deprecated("Ohne Zusatzbibliothek gibt es dafür keinen Ersatz")
    override fun onActivityResult(request: Int, code: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (code != RESULT_OK) return
        fun job(ok: Int, bad: Int, run: () -> Unit) = core.background.execute { val t = try { run(); ok } catch (_: Exception) { bad }; runOnUiThread { toast(t); if (!isDestroyed) build() } }
        if (request == REQ_SAVE) { val w = word; word = ""; if (w.isNotEmpty()) job(R.string.backup_done, R.string.backup_failed) { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.write(core, w)) } } }
        else password(R.string.restore) { w ->
            job(R.string.restore_done, R.string.restore_failed) {
                val b = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                Backup.read(core, b, w)
                Waechter.serverChanged()
                core.lists.loadAll(true)
            }
        }
    }

    companion object {
        const val DNS = "dns"
        const val SERVER = "server"
        const val BACKUP = "backup"
        const val MODE = "mode"
        const val LOG = "log"
        const val LOOK = "look"
        const val SYSTEM = "system"
        const val PLACES = "places"
        private val TITLES = mapOf(DNS to R.string.dns_server, SERVER to R.string.dns_main, BACKUP to R.string.dns_backup, MODE to R.string.mode, LOG to R.string.tab_log, LOOK to R.string.look, SYSTEM to R.string.system_title, PLACES to R.string.places)
        private val WAYS = mapOf(Way.AUTO to R.string.way_auto, Way.DOT to R.string.way_dot, Way.DOH to R.string.way_doh)
        private val WAY_TEXTS = mapOf(Way.AUTO to R.string.way_auto_text, Way.DOT to R.string.way_dot_text, Way.DOH to R.string.way_doh_text)
        private val FILTERS = mapOf(Filters.NONE to R.string.filters_none, Filters.MALWARE to R.string.filters_malware, Filters.ADS to R.string.filters_ads, Filters.STRICT to R.string.filters_strict, Filters.FAMILY to R.string.filters_family, Filters.FAMILY_ADS to R.string.filters_family)
        private val LOGS = mapOf("quad9" to R.string.logs_quad9, "cloudflare" to R.string.logs_cloudflare, "adguard" to R.string.logs_adguard, "nextdns" to R.string.logs_nextdns, "dns4eu" to R.string.logs_dns4eu, "hagezi" to R.string.logs_hagezi, "dnsforge" to R.string.logs_dnsforge, "blahdns" to R.string.logs_blahdns)
        private val KEEP = listOf(1, 7, 14, 30, 90, 0)
        fun page(c: Context, page: String): Intent = Intent(c, SettingsActivity::class.java).putExtra("page", page)
        private const val REQ_SAVE = 1
        private const val REQ_LOAD = 2
    }
}
