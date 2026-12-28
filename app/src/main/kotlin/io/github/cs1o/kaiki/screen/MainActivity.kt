package io.github.cs1o.kaiki.screen

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppInfo
import io.github.cs1o.kaiki.data.Entry
import io.github.cs1o.kaiki.data.Journal
import io.github.cs1o.kaiki.data.NetRight
import io.github.cs1o.kaiki.data.Traffic
import io.github.cs1o.kaiki.data.Usage
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.Lists
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.Corona
import io.github.cs1o.kaiki.ui.Focus
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.WRAP
import io.github.cs1o.kaiki.ui.alpha
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.field
import io.github.cs1o.kaiki.ui.glyph
import io.github.cs1o.kaiki.ui.iconButton
import io.github.cs1o.kaiki.ui.isTv
import io.github.cs1o.kaiki.ui.isWide
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.mix
import io.github.cs1o.kaiki.ui.pill
import io.github.cs1o.kaiki.ui.removeSelf
import io.github.cs1o.kaiki.ui.ripple
import io.github.cs1o.kaiki.ui.rounded
import io.github.cs1o.kaiki.ui.row
import io.github.cs1o.kaiki.ui.toast
import io.github.cs1o.kaiki.ui.weight
import io.github.cs1o.kaiki.vpn.Waechter
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

/** Hauptfenster mit vier Bereichen: Übersicht, Apps, Protokoll und Einstellungen. */
class MainActivity : Screen() {
    private lateinit var stage: FrameLayout
    private lateinit var bar: LinearLayout
    private val wide by lazy { isWide }
    /** Hier teilen sich Leiste und Inhalt die ganze Breite. */
    override val side get() = 0
    private var tab = 0
    private val refresh = { draw() }
    private val tick = object : Runnable { override fun run() { live(); stage.postDelayed(this, 2000) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        tab = (state?.getInt("tab") ?: intent.getIntExtra("tab", 0)).coerceIn(0, 3)
        stage = FrameLayout(this)
        if (wide) {
            // Quer ist Höhe knapp, deshalb steht die Leiste links
            bar = Rail().apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)); if (isTv) background = rounded(p.card, dp(28f).toFloat()) else setBackgroundColor(p.card) }
            body.addView(row { addView(bar, LinearLayout.LayoutParams(dp(108), MATCH)); addView(stage, weight(1f, MATCH)) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        } else {
            body.addView(stage, LinearLayout.LayoutParams(MATCH, 0, 1f))
            bar = row { setPadding(dp(8), dp(8), dp(8), dp(8)); setBackgroundColor(p.card) }
            body.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val names = listOf(R.drawable.ic_shield to R.string.tab_home, R.drawable.ic_apps to R.string.tab_apps, R.drawable.ic_list to R.string.tab_log, R.drawable.ic_settings to R.string.settings)
        names.forEachIndexed { i, (icon, text) ->
            bar.addView(column {
                gravity = Gravity.CENTER
                minimumHeight = dp(56)
                defaultFocusHighlightEnabled = false
                addView(glyph(icon, p.textDim), LinearLayout.LayoutParams(dp(56), dp(30)))
                // Vier Wörter teilen sich die Breite, bei großer Schrift werden sie kleiner statt umzubrechen
                addView(label(getString(text), 12f, p.textDim, true).apply { gravity = Gravity.CENTER; maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(8, (12 * resources.configuration.fontScale).toInt().coerceAtLeast(9), 1, android.util.TypedValue.COMPLEX_UNIT_DIP) }, LinearLayout.LayoutParams(MATCH, dp((17 * resources.configuration.fontScale).coerceAtLeast(17f))).apply { topMargin = dp(4) })
                setOnClickListener { show(i) }
            }, if (wide) LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6); bottomMargin = dp(6) } else weight())
        }
        // Nur einschalten: Andere Apps können dieses Fenster auch öffnen und dürfen den Schutz nicht beenden
        if (intent.getBooleanExtra("start", false) && state == null && !Waechter.on) power()
    }

    /** Leiste am Rand. Wer mit der Fernbedienung hineingeht, landet beim aktuellen Bereich und nicht beim nächstgelegenen. */
    private inner class Rail : LinearLayout(this) {
        init { orientation = VERTICAL }
        override fun addFocusables(views: ArrayList<View>, direction: Int, mode: Int) { if (hasFocus()) super.addFocusables(views, direction, mode) else getChildAt(tab)?.addFocusables(views, direction, mode) }
    }

    override fun onSaveInstanceState(s: Bundle) { super.onSaveInstanceState(s); s.putInt("tab", tab) }
    override fun onResume() { super.onResume(); if (stale()) return recreate(); core.watch(refresh); show(tab, true); stage.post(tick); Waechter.refresh() }
    override fun onPause() { super.onPause(); core.unwatch(refresh); stage.removeCallbacks(tick) }

    /** [keep]: Nach dem Zurückkehren bleibt die Auswahl, wie sie war. */
    private fun show(i: Int, keep: Boolean = false) {
        tab = i
        for (n in 0 until bar.childCount) (bar.getChildAt(n) as LinearLayout).let { c ->
            val on = n == i
            c.isSelected = on
            (c.getChildAt(0) as ImageView).apply { imageTintList = android.content.res.ColorStateList.valueOf(if (on) p.onAccentSoft else p.textDim); background = if (on) rounded(p.accentSoft, dp(15f).toFloat()) else null; setPadding(0, dp(3), 0, dp(3)) }
            (c.getChildAt(1) as TextView).setTextColor(if (on) p.text else p.textDim)
        }
        searching(null)
        query = ""
        if (!keep) choice = 0
        // Berechtigungen können sich geändert haben, während die App nicht zu sehen war
        if (i == 1) core.background.execute { if (core.apps.refresh()) runOnUiThread { if (tab == 1) loadApps() } }
        stage.removeAllViews()
        adapter = null
        cards = null
        hero = null
        // Listen werden auf breiten Bildschirmen nicht unnötig lang
        val rest = if (wide && i != 0) maxOf(0, dp(resources.configuration.screenWidthDp - 108 - 760) / 2) else 0
        stage.setPadding(rest, 0, rest, 0)
        build()
    }

    private var cards: Cards? = null
    private var scroll: ScrollView? = null

    private fun build() {
        when (tab) {
            0 -> {
                val list = column { setPadding(dp(16), dp(12), dp(16), dp(12)) }
                scroll = ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
                cards = Cards(this, p, list)
                if (wide) {
                    hero = column { setPaddingRelative(dp(16), dp(12), 0, dp(12)) }
                    disc = dp(resources.configuration.screenHeightDp - 270).coerceIn(dp(72), dp(300))
                    stage.addView(row { addView(hero, weight(1f, MATCH)); addView(scroll, weight(1.15f)) })
                } else {
                    stage.addView(scroll)
                    scroll!!.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> fit(v.height - list.height) }
                }
                draw()
                // Auf dem Fernseher gleich beim wichtigsten Knopf anfangen
                if (isTv && !stage.isInTouchMode) stage.post { if (currentFocus == null || currentFocus?.parent === bar) power?.requestFocus() }
            }
            1 -> appsTab()
            2 -> logTab()
            3 -> {
                val list = column { setPadding(dp(16), 0, dp(16), dp(24)) }
                scroll = ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
                stage.addView(column {
                    addView(label(getString(R.string.settings), 26f, p.text, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(8), dp(24), 0); isAccessibilityHeading = true }, LinearLayout.LayoutParams(MATCH, dp(60)))
                    addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
                })
                cards = Cards(this, p, list)
                draw()
            }
        }
    }

    /** Linke Spalte der Übersicht auf breiten Bildschirmen. */
    private var hero: LinearLayout? = null
    private var power: View? = null

    /** Kantenlänge der Finsternis. Sie nimmt den Platz, der übrig ist, damit die Übersicht ohne Schieben passt. */
    private var disc = 0
    private fun fit(spare: Int) {
        val best = (disc + spare).coerceIn(dp(72), dp(232))
        // Ein paar Punkte Luft sind egal, zu viel Höhe nicht
        if (tab != 0 || best == disc || spare in 0..dp(4)) return
        disc = best
        stage.post { corona.layoutParams?.let { it.width = disc; it.height = disc; corona.layoutParams = it } }
    }

    private fun draw() {
        when (tab) {
            0 -> cards?.let { c -> val y = scroll!!.scrollY; c.clear(); overview(c); c.shape(); scroll!!.post { scroll?.scrollTo(0, y) } }
            1 -> loadApps()
            3 -> cards?.let { c -> val y = scroll!!.scrollY; c.clear(); SettingsHome(this, c).fill(); c.shape(); scroll!!.post { scroll?.scrollTo(0, y) } }
        }
    }
    /** Alle zwei Sekunden. Wer gerade weiter unten liest, wird nicht gestört. */
    private fun live() { if (tab == 0) counts() else if (tab == 2 && (rowsView?.firstVisiblePosition ?: 0) == 0) loadLog() }

    // --- Übersicht ---------------------------------------------------------------------------

    private var numbers: Pair<TextView, TextView>? = null
    private var listsLine: LinearLayout? = null
    private val corona by lazy { Corona(this, p).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } }
    private var listsText = ""

    private fun overview(c: Cards) {
        val on = Waechter.on
        val paused = !on && core.prefs.pausedUntil > System.currentTimeMillis()
        val left = hero
        val way = left?.let { Focus.path(it) }
        left?.removeAllViews()
        (left ?: c.list).addView(column {
            gravity = if (left != null) Gravity.CENTER else Gravity.CENTER_HORIZONTAL
            background = if (on) Corona.night(p, dp(28f).toFloat()) else rounded(p.raised, dp(28f).toFloat())
            setPadding(dp(24), dp(6), dp(24), dp(24))
            val ink = if (on) Color.WHITE else p.text
            val light = mix(Color.WHITE, p.glow, 0.45f)
            // Dieselbe Ansicht bleibt über jedes Neuzeichnen, sonst finge die Bewegung immer von vorn an
            corona.removeSelf()
            if (disc == 0) disc = dp(184)
            addView(corona, LinearLayout.LayoutParams(disc, disc))
            addView(label(getString(if (on) R.string.protected_title else if (paused) R.string.paused else R.string.unprotected), 22f, ink, true).apply { gravity = Gravity.CENTER })
            addView(label(status(), 14f, ink.alpha(0.8f)).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
            addView(row {
                setPadding(0, dp(18), 0, 0)
                addView(pill(getString(if (on) R.string.turn_off else if (paused) R.string.resume else R.string.turn_on), if (on) light else p.accent, if (on) p.nightDeep else p.onAccent) { power() }.also { power = it }, weight())
                if (on) addView(pill(getString(R.string.pause_15), ink.alpha(0.14f), ink) { Waechter.pause(this@MainActivity) }, weight().apply { marginStart = dp(10) })
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }, LinearLayout.LayoutParams(MATCH, if (left != null) MATCH else WRAP))
        left?.let { Focus.back(it, way) }
        corona.on = on

        fun boxes(first: Pair<Int, () -> Unit>, second: Pair<Int, () -> Unit>): Pair<TextView, TextView> {
            val line = row { setPadding(0, if (left != null) 0 else dp(10), 0, 0) }
            fun box(text: Int, click: () -> Unit): TextView {
                val n = label("–", 24f, p.text, true)
                line.addView(column {
                    background = ripple(rounded(p.card, dp(24f).toFloat()), p.text.alpha(0.1f), dp(24f).toFloat())
                    setPadding(dp(20), dp(14), dp(20), dp(14))
                    addView(n); addView(label(getString(text), 13f, p.textDim))
                    setOnClickListener { click() }
                }, weight(1f, MATCH).apply { if (line.childCount > 0) marginStart = dp(10) })
                return n
            }
            val both = box(first.first, first.second) to box(second.first, second.second)
            c.list.addView(line)
            return both
        }
        numbers = boxes(R.string.asked_24 to { openLog(false) }, R.string.blocked_24 to { openLog(true) })

        val s = Waechter.state
        if (on && s != null) {
            val warnings = ArrayList<() -> Unit>()
            s.privateDns?.let { warnings += { c.warn(getString(R.string.warn_private), getString(R.string.warn_private_text, it)) { open(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)) } } }
            if (s.locked) warnings += { c.warn(getString(R.string.warn_locked), getString(if (s.full) R.string.warn_locked_text else R.string.warn_locked_save), { open(Intent(android.provider.Settings.ACTION_VPN_SETTINGS)) }) }
            if (core.weakened()) warnings += { c.warn(getString(R.string.warn_save), getString(R.string.warn_save_text)) { startActivity(SettingsActivity.page(this, SettingsActivity.MODE)) } }
            if (core.lists.missing().isNotEmpty()) warnings += { c.warn(getString(R.string.warn_lists), getString(if (core.lists.working.isEmpty()) R.string.warn_lists_text else R.string.loading)) { core.background.execute { core.lists.loadAll(true) } } }
            if (warnings.isNotEmpty()) { c.section(); warnings.forEach { it() } }
        }
        c.section()
        c.entry(R.drawable.ic_home, R.string.home_vpn, HomeActivity.short(this)) { startActivity(Intent(this, HomeActivity::class.java)) }
        c.entry(R.drawable.ic_globe, R.string.dns_server, dnsText()) { startActivity(SettingsActivity.page(this, SettingsActivity.DNS)) }
        listsLine = c.entry(R.drawable.ic_filter, R.string.filter_lists, listsText.ifEmpty { "…" }) { startActivity(Intent(this, FilterActivity::class.java)) }
        c.entry(R.drawable.ic_sliders, R.string.mode, getString(if (s?.full == true && on) R.string.mode_full else R.string.mode_save)) { startActivity(SettingsActivity.page(this, SettingsActivity.MODE)) }
        counts()
    }

    private fun status(): String {
        val s = Waechter.state
        if (!Waechter.on) return getString(if (core.prefs.pausedUntil > System.currentTimeMillis()) R.string.paused_until else R.string.unprotected_text, Texts.time(this, core.prefs.pausedUntil))
        return getString(if (s == null) R.string.starting else R.string.protected_text)
    }

    private fun dnsText(): String {
        val up = Waechter.engine?.upstream?.takeIf { it.via.isNotEmpty() }
        val backup = core.backup()
        if (up?.onBackup == true && backup != null) return getString(R.string.dns_on_backup, core.server().name, backup.name) + " · ${up.via} · ${up.lastMillis} ms"
        val s = core.server()
        return "${s.flag} ${s.name}".trim() + if (up != null) " · ${up.via} · ${up.lastMillis} ms" else ""
    }

    private fun counts() {
        val (a, b) = numbers ?: return
        core.background.execute {
            val t = core.journal.count(System.currentTimeMillis() - Journal.DAY)
            val active = core.lists.active().size
            val total = core.lists.total()
            runOnUiThread {
                a.text = "%,d".format(t.first); b.text = "%,d".format(t.second)
                listsText = if (active == 0) getString(R.string.no_lists) else resources.getQuantityString(R.plurals.lists, active, active) + " · " + resources.getQuantityString(R.plurals.blocked_domains, total, total)
                listsLine?.let { cards?.setText(it, listsText) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun power() {
        if (Waechter.on) return Waechter.stop(this)
        val ask = VpnService.prepare(this)
        if (ask != null) return startActivityForResult(ask, REQ_VPN)
        begin()
    }
    private fun begin() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTES)
        Waechter.start(this)
        stage.postDelayed({ draw() }, 400)
    }
    @Deprecated("Ohne Zusatzbibliothek gibt es dafür keinen Ersatz")
    override fun onActivityResult(request: Int, code: Int, data: Intent?) {
        if (request == REQ_VPN) if (code == RESULT_OK) begin() else Popup(this).setTitle(R.string.vpn_denied).setMessage(R.string.vpn_denied_text).setPositiveButton(android.R.string.ok, null).show()
    }

    // --- Apps --------------------------------------------------------------------------------

    private var adapter: RowAdapter? = null
    private var rowsView: ListView? = null
    private var query = ""
    private var choice = 0

    private fun search(hint: Int, changed: () -> Unit): EditText = field(p, getString(hint)).apply {
        setText(query)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) { query = s.toString().trim(); changed() }
        })
    }

    /** Schließt die Suche wieder. Null, solange nicht gesucht wird. */
    private var closeSearch: (() -> Unit)? = null
    /** Als Any, weil es diese Klasse erst ab Android 13 gibt. */
    private val back33: Any? = if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { back() } else null
    private var backTaken = false

    @Deprecated("Ab Android 13 übernimmt back33")
    override fun onBackPressed() { if (!back()) @Suppress("DEPRECATION") super.onBackPressed() }

    /** „Zurück“ schließt erst die Suche, führt dann zur Übersicht und erst von dort aus der App. */
    private fun back(): Boolean {
        closeSearch?.let { it(); return true }
        if (tab == 0) return false
        show(0)
        return true
    }
    /** Ab Android 13 muss vorher feststehen, wer „Zurück“ bekommt: hier oder das System. */
    private fun takeBack() {
        val take = tab != 0 || closeSearch != null
        if (Build.VERSION.SDK_INT < 33 || take == backTaken) return
        backTaken = take
        if (take) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back33 as android.window.OnBackInvokedCallback) else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back33 as android.window.OnBackInvokedCallback)
    }

    private fun searching(close: (() -> Unit)?) { closeSearch = close; takeBack() }

    /** Kopfzeile, in der das Suchfeld erst nach einem Tipp auf die Lupe erscheint. [fill] bekommt den Lupenknopf. */
    private fun head(hint: Int, changed: () -> Unit, fill: LinearLayout.(View) -> Unit): View {
        val input = search(hint, changed).also { this.input = it }
        val find = row { visibility = View.GONE; addView(input, weight()) }
        val usual = row { }
        find.addView(iconButton(R.drawable.ic_close, R.string.close_search, p.text) { closeSearch?.invoke() })
        usual.fill(iconButton(R.drawable.ic_search, hint, p.text) {
            usual.visibility = View.GONE; find.visibility = View.VISIBLE
            input.requestFocus()
            input.post { input.windowInsetsController?.show(android.view.WindowInsets.Type.ime()) }
            searching {
                searching(null)
                input.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
                input.setText("")
                find.visibility = View.GONE; usual.visibility = View.VISIBLE
            }
        })
        return FrameLayout(this).apply { minimumHeight = dp(52); addView(usual, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL)); addView(find) }
    }

    private fun frame(head: View, below: View, empty: Int, changed: () -> Unit) {
        val box = column { setPadding(dp(16), dp(8), dp(16), 0) }
        box.addView(head)
        box.addView(below)
        none = label(getString(empty), 15f, p.textDim).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(48), dp(24), dp(20)) }
        noneButton = pill(getString(R.string.data_open), p.accent, p.onAccent) { open(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)) }.apply { visibility = View.GONE }
        val nothing = column { gravity = Gravity.CENTER_HORIZONTAL; addView(none); addView(noneButton, LinearLayout.LayoutParams(WRAP, WRAP)) }
        val lv = ListView(this).apply { divider = null; selector = ripple(null, 0, 0f); isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, 0, 0, dp(16)) }
        // Die Zeilen selbst bekommen keinen Fokus, sonst kommt die Fernbedienung in der Liste nicht voran
        lv.setOnItemClickListener { _, _, i, _ -> adapter?.click(i) }
        adapter = RowAdapter()
        lv.adapter = adapter
        rowsView = lv
        val hold = FrameLayout(this).apply { addView(nothing); addView(lv) }
        lv.emptyView = nothing
        box.addView(hold, LinearLayout.LayoutParams(MATCH, 0, 1f))
        stage.addView(box)
        changed()
    }

    /** Eine Reihe von Auswahlknöpfen, von denen immer einer gilt. */
    private fun chips(names: List<Int>, now: () -> Int, bottom: Int, pick: (Int) -> Unit): View {
        val line = row { setPadding(0, dp(10), 0, bottom) }
        fun draw() {
            line.removeAllViews()
            names.forEachIndexed { i, n ->
                val on = i == now()
                line.addView(label(getString(n), 13f, if (on) p.onAccentSoft else p.textDim, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    isSelected = on
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    background = ripple(rounded(if (on) p.accentSoft else p.card, dp(18f).toFloat()), p.text.alpha(0.1f), dp(18f).toFloat())
                    setOnClickListener { pick(i); draw() }
                }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) })
            }
        }
        draw()
        return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) }
    }

    /** Zeigt statt der normalen Apps die Teile von Android ohne eigenes Symbol. */
    private var system = false

    private fun appsTab() {
        val title = label("", 26f, p.text, true).apply { setPaddingRelative(dp(8), 0, 0, 0); maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(15, 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP); gravity = Gravity.CENTER_VERTICAL }
        lateinit var other: TextView
        fun name() { title.setText(if (system) R.string.system_apps else R.string.tab_apps); other.setText(if (system) R.string.normal_apps else R.string.system_apps) }
        val top = head(R.string.search_apps, { loadApps() }) { find ->
            addView(title, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(find)
            other = pill("", p.accentSoft, p.onAccentSoft) { system = !system; name(); rowsView?.setSelection(0); loadApps() }
            addView(other, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(4) })
        }
        name()
        frame(top, chips(listOf(R.string.all, R.string.blocked, R.string.home_vpn, R.string.direct, R.string.no_net_short), { choice }, dp(10)) { choice = it; loadApps() }, R.string.no_apps) { loadApps() }
    }

    /** Zählt die Aufrufe, damit nie ein älteres Ergebnis ein neueres überschreibt. */
    private var turn = 0

    private fun loadApps() {
        val mine = ++turn
        val q = query.lowercase()
        val which = choice
        val hidden = system
        core.background.execute {
            val counts = core.journal.blockedByUid()
            // Die Suche findet normale und System-Apps
            val rows = core.apps.sorted.filter { a ->
                val s = core.store.app(a.pkg)
                val offline = a.net == NetRight.NEVER
                (if (q.isEmpty()) a.hidden == hidden else q in a.label.lowercase() || q in a.pkg.lowercase()) &&
                    when (which) { 1 -> !offline && (s.blockWifi || s.blockMobile); 2 -> !offline && !s.direct && core.vpns.all.any { it.access(a.pkg) != HomeAccess.OFF }; 3 -> !offline && s.direct; 4 -> a.net != NetRight.YES; else -> true }
            }.map { a -> Row(a, a.label, Texts.app(this, a), counts[a.uid]?.takeIf { it > 0 && !core.store.app(a.pkg).direct }?.let { "%,d".format(it) }, dim = a.net != NetRight.YES) { startActivity(AppActivity.intent(this, a.pkg)) } }
            runOnUiThread { if (tab == 1 && mine == turn) adapter?.set(rows) }
        }
    }

    /** [day] macht daraus eine Überschrift ohne Karte. */
    private class Row(val app: AppInfo?, val title: String, val text: String, val end: String?, val dot: Boolean? = null, val day: Boolean = false, val dim: Boolean = false, val share: Float? = null, val own: Boolean = false, val click: () -> Unit)

    private inner class RowAdapter : BaseAdapter() {
        private var rows: List<Row> = emptyList()
        fun set(r: List<Row>) { rows = r; notifyDataSetChanged() }
        fun click(i: Int) { rows.getOrNull(i)?.click?.invoke() }
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (rows[i].day) 1 else 0
        override fun isEnabled(i: Int) = !rows[i].day
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val r = rows[i]
            if (r.day) return (old as? TextView ?: label("", 14f, p.accent, true).apply { setPadding(dp(16), dp(16), dp(16), dp(8)); isAccessibilityHeading = true }).apply { text = r.title }
            val v = old as? LinearLayout ?: row {
                minimumHeight = dp(58)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(ImageView(context), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                addView(column { addView(label("", 15f, p.text).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }); addView(label("", 13f, p.textDim).apply { maxLines = 2 }); addView(Share(context), LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(5) }) }, weight())
                addView(label("", 13f, p.textDim, true), LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(10) })
            }
            val top = dp(if (i == 0 || rows[i - 1].day) 24f else 5f).toFloat()
            val bottom = dp(if (i == rows.size - 1 || rows[i + 1].day) 24f else 5f).toFloat()
            val fill = android.graphics.drawable.GradientDrawable().apply { setColor(p.card); cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom) }
            // Die Fuge zwischen den Karten steckt im Hintergrund, weil ListView keine Ränder kennt
            v.background = android.graphics.drawable.InsetDrawable(android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(p.text.alpha(0.1f)), fill, fill), 0, 0, 0, dp(2))
            v.setPadding(dp(16), dp(7), dp(16), dp(9))
            (v.getChildAt(0) as ImageView).let { if (r.app != null) it.setImageDrawable(core.apps.icon(r.app.pkg)) else if (r.own) it.setImageDrawable(core.apps.icon(packageName)) else it.setImageDrawable(getDrawable(R.drawable.ic_info)!!.mutate().apply { setTint(p.textDim) }); it.alpha = if (r.dim) 0.4f else 1f }
            val mid = v.getChildAt(1) as LinearLayout
            (mid.getChildAt(0) as TextView).let { it.text = r.title; it.setTextColor(if (r.dim) p.textDim else p.text) }
            (mid.getChildAt(1) as TextView).let { it.text = r.text; it.setTextColor(if (r.dot == false) p.stop else p.textDim) }
            (mid.getChildAt(2) as Share).let { it.visibility = if (r.share == null) View.GONE else View.VISIBLE; it.part = r.share ?: 0f }
            // Gleich breit, damit sich die Balken vergleichen lassen
            (v.getChildAt(2) as TextView).let { it.text = r.end.orEmpty(); it.minWidth = if (r.share == null) 0 else dp(64) }
            v.setOnClickListener { r.click() }
            v.focusable = View.NOT_FOCUSABLE
            return v
        }
    }

    /** Schmaler Balken: Anteil am größten Verbraucher. */
    private inner class Share(c: android.content.Context) : View(c) {
        var part = 0f
            set(v) { field = v; invalidate() }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            paint.color = p.raised
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = p.mark
            val w = maxOf(height.toFloat(), width * part)
            if (layoutDirection == LAYOUT_DIRECTION_RTL) c.drawRoundRect(width - w, 0f, width.toFloat(), height.toFloat(), r, r, paint) else c.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
        }
    }

    // --- Protokoll ---------------------------------------------------------------------------

    private var shownLog = ""
    private var wanted = -1
    private var limit = PAGE
    /** 0: die letzten 24 Stunden, 1: ein Tag, 2: eine Woche, 3: ein Monat (nur beim Datenverbrauch). [back] zählt, wie viele Tage oder Wochen zurück. */
    private var span = 0
    private var back = 0
    private lateinit var period: TextView
    private lateinit var sum: TextView
    private lateinit var older: View
    private lateinit var newer: View
    /** Der dritte Teil des Protokolls zeigt statt Anfragen, wie viel jede App überträgt. */
    private val data get() = choice == DATA
    private var net = Usage.Net.ALL
    /** 0: gesamt, 1: empfangen, 2: gesendet. */
    private var order = 0
    private lateinit var dataBar: View
    private lateinit var none: TextView
    private lateinit var noneButton: View
    private var input: EditText? = null

    private fun openLog(blocked: Boolean) { wanted = if (blocked) 1 else 0; span = 0; back = 0; show(2) }

    private fun logTab() {
        val step = { n: Int -> back = maxOf(0, back + n); again() }
        if (wanted >= 0) choice = wanted
        wanted = -1
        if (span == 3 && !data) { span = 0; back = 0 }
        lateinit var filter: View
        val kinds = ArrayList<TextView>()
        fun mark() {
            kinds.forEachIndexed { i, t -> t.isSelected = i == choice; t.setTextColor(if (i == choice) p.text else p.textDim.alpha(0.6f)) }
            if (::dataBar.isInitialized) { dataBar.visibility = if (data) View.VISIBLE else View.GONE; input?.setHint(if (data) R.string.search_apps else R.string.search_log) }
            filter.background = ripple(if (span == 0) null else rounded(p.accentSoft, dp(24f).toFloat()), p.text.alpha(0.2f), dp(24f).toFloat())
        }
        val top = head(R.string.search_log, { loadLog() }) { find ->
            val words = row { }
            for ((i, n) in listOf(R.string.all, R.string.only_blocked, R.string.data).withIndex()) {
                val t = label(getString(n), 22f, p.text, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0); background = ripple(null, p.text.alpha(0.1f), dp(16f).toFloat()); setOnClickListener { choice = i; if (span == 3 && !data) { span = 0; back = 0 }; mark(); again() } }
                kinds += t
                words.addView(t, LinearLayout.LayoutParams(WRAP, dp(48)))
            }
            // Bei sehr großer Schrift lässt sich die Zeile schieben, statt die Knöpfe zu verdrängen
            addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(words) }, weight())
            addView(find)
            filter = iconButton(R.drawable.ic_filter, R.string.filter, p.text) { filters(::mark) }
            addView(filter)
        }
        fun arrow(text: Int, n: Int) = iconButton(R.drawable.ic_chevron, text, p.text) { step(n) }.apply { val m = dp(10); setPadding(m, m, m, m); layoutParams = LinearLayout.LayoutParams(dp(48), dp(42)) }
        older = arrow(R.string.older, 1)
        newer = arrow(R.string.newer, -1).apply { rotation = 180f }
        period = label("", 14f, p.text, true).apply { gravity = Gravity.CENTER }
        sum = label("", 12f, p.textDim).apply { gravity = Gravity.CENTER }
        val time = row {
            setPadding(0, 0, 0, dp(6))
            addView(older)
            addView(column { minimumHeight = dp(42); gravity = Gravity.CENTER; background = ripple(null, p.text.alpha(0.1f), dp(16f).toFloat()); addView(period); addView(sum); setOnClickListener { if (span == 0) filters(::mark) else jump() } }, weight())
            addView(newer)
        }
        // Netz und Reihenfolge, nur beim Datenverbrauch zu sehen
        dataBar = row {
            addView(chips(listOf(R.string.all, R.string.net_wifi, R.string.net_mobile), { net.ordinal }, dp(10)) { net = Usage.Net.entries[it]; again() }, weight())
            addView(pill("", p.accentSoft, p.onAccentSoft) {}.apply {
                minHeight = dp(36); setPadding(dp(14), dp(6), dp(14), dp(6))
                val names = listOf(R.string.sort_total, R.string.sort_down, R.string.sort_up)
                fun name() { text = "↓ " + getString(names[order]) }
                name()
                setOnClickListener { Popup(context).setTitle(R.string.sort).setSingleChoiceItems(names.map { getString(it) }.toTypedArray(), order) { d, i -> d.dismiss(); order = i; name(); again() }.show() }
            }, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        mark()
        frame(top, column { addView(time); addView(dataBar) }, if (core.prefs.keepLog == 0) R.string.log_off else R.string.log_empty) { again() }
        rowsView?.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: android.widget.AbsListView, state: Int) {}
            override fun onScroll(v: android.widget.AbsListView, first: Int, shown: Int, all: Int) {
                // Weiter unten wird nachgeladen, sobald das Ende in Sicht kommt
                if (all >= limit && first + shown > all - 30) { limit += PAGE; shownLog = ""; loadLog() }
            }
        })
    }
    private fun filters(done: () -> Unit) {
        val names = listOf(R.string.last_24, R.string.by_day, R.string.by_week) + if (data) listOf(R.string.by_month) else emptyList()
        val box = Popup(this).setTitle(R.string.period).setSingleChoiceItems(names.map { getString(it) }.toTypedArray(), span) { d, i -> d.dismiss(); span = i; back = 0; done(); again() }
        // Die Zahlen zum Datenverbrauch gehören Android, löschen lässt sich nur das eigene Protokoll
        if (!data) box.setNegativeButton(R.string.clear_log) { _, _ ->
            Popup(this).setTitle(R.string.clear_log).setMessage(R.string.clear_log_text).setPositiveButton(R.string.delete) { _, _ -> core.background.execute { core.journal.clear(); runOnUiThread { again() } } }.setNegativeButton(android.R.string.cancel, null).show()
        }
        box.show()
    }
    /** Von vorn: anderer Zeitraum oder andere Auswahl. */
    private fun again() { limit = PAGE; shownLog = ""; rowsView?.setSelection(0); loadLog() }

    private fun range(n: Int = back): Pair<LocalDate, LocalDate> {
        val today = LocalDate.now()
        if (span == 1) return today.minusDays(n.toLong()).let { it to it.plusDays(1) }
        if (span == 3) return today.withDayOfMonth(1).minusMonths(n.toLong()).let { it to it.plusMonths(1) }
        val first = today.with(TemporalAdjusters.previousOrSame(WeekFields.of(resources.configuration.locales[0]).firstDayOfWeek)).minusWeeks(n.toLong())
        return first to first.plusDays(7)
    }
    private fun name(n: Int) = range(n).first.let { if (span == 1) Texts.date(this, it) else if (span == 3) Texts.month(this, it) else Texts.week(this, it) }

    /** Liste aller Tage oder Wochen, zu denen es Einträge geben kann. */
    private fun jump() {
        if (span == 0) return
        core.background.execute {
            val oldest = if (data) LocalDate.now().minusDays(Usage.DAYS.toLong()) else Texts.day(core.journal.oldest() ?: System.currentTimeMillis())
            val names = generateSequence(0) { it + 1 }.takeWhile { it == 0 || range(it).second > oldest }.take(100).map { name(it) }.toList()
            runOnUiThread { if (!isDestroyed) Popup(this).setTitle(if (span == 1) R.string.span_day else if (span == 3) R.string.span_month else R.string.span_week).setSingleChoiceItems(names.toTypedArray(), back) { d, i -> d.dismiss(); back = i; again() }.show() }
        }
    }

    private fun loadLog() {
        if (data) return loadData()
        val q = query
        val blocked = choice == 1
        val (s, n, max) = Triple(span, back, limit)
        fun ms(d: LocalDate) = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val from = if (s == 0) System.currentTimeMillis() - Journal.DAY else ms(range().first)
        val to = if (s == 0) Long.MAX_VALUE else ms(range().second)
        val key = "${core.journal.asked}/$q/$blocked/$s/$n/$max/${LocalDate.now()}"
        if (key == shownLog) return
        core.background.execute {
            val all = core.journal.entries(Journal.ALL, blocked, q, max, from, to)
            val (asked, stopped) = core.journal.count(from, to)
            val oldest = core.journal.oldest()
            val rows = ArrayList<Row>(all.size + 8)
            var day: LocalDate? = null
            for (e in all) {
                val d = Texts.day(e.time)
                // Bei einem einzelnen Tag steht das Datum schon oben
                if (d != day && s != 1) { rows += Row(null, Texts.date(this, d), "", null, day = true) {}; day = d }
                rows += Row(core.apps.byUid(e.uid), e.name, "${core.apps.name(e.uid)} · ${Texts.reason(this, e)}", Texts.clock(this, e.time) + if (e.count > 1) "\n×${e.count}" else "", e.ok) { details(e) }
            }
            runOnUiThread {
                if (tab != 2 || query != q || span != s || back != n || (choice == 1) != blocked) return@runOnUiThread
                shownLog = key
                none.setText(if (core.prefs.keepLog == 0) R.string.log_off else R.string.log_empty)
                noneButton.visibility = View.GONE
                adapter?.set(rows)
                heading(getString(R.string.log_sum, asked, stopped), oldest != null && s > 0 && ms(range().first) > oldest)
            }
        }
    }
    /** Zeitraum, Summe und Pfeile über der Liste. */
    private fun heading(text: String, more: Boolean) {
        sum.text = text
        period.text = if (span == 0) getString(R.string.last_24) else name(back)
        fun usable(v: View, on: Boolean) { v.isEnabled = on; v.isFocusable = on; v.alpha = if (on) 1f else 0.3f; v.visibility = if (span == 0) View.INVISIBLE else View.VISIBLE }
        usable(newer, back > 0)
        usable(older, more)
    }

    private fun loadData() {
        val q = query.lowercase()
        val state = listOf(span, back, net, order, q)
        // Android fasst selbst nur alle paar Minuten zusammen, öfter nachzusehen lohnt nicht
        val key = "$state/${System.currentTimeMillis() / 15_000}/${core.usage.allowed}"
        if (key == shownLog) return
        shownLog = key
        fun ms(d: LocalDate) = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val from = if (span == 0) System.currentTimeMillis() - Journal.DAY else ms(range().first)
        val to = if (span == 0) Long.MAX_VALUE else ms(range().second)
        core.background.execute {
            val allowed = core.usage.allowed
            // Dienste von Android ohne eigenen Namen stehen zusammen in einer Zeile
            val (nameless, named) = (if (!allowed) emptyList() else core.usage.all(from, to, net)).partition { it.uid in 0 until android.os.Process.FIRST_APPLICATION_UID && core.apps.byUid(it.uid) == null }
            val all = if (nameless.isEmpty()) named else named + Traffic(0, nameless.sumOf { it.down }, nameless.sumOf { it.up })
            fun size(t: Traffic) = when (order) { 1 -> t.down; 2 -> t.up; else -> t.total }
            val most = all.maxOfOrNull(::size) ?: 0
            val rows = all.sortedByDescending(::size).map { it to core.apps.name(it.uid) }.filter { q.isEmpty() || q in it.second.lowercase() }.map { (t, name) ->
                val app = core.apps.byUid(t.uid)
                Row(app, name, Texts.flow(this, t), Texts.bytes(size(t)), share = if (most > 0) size(t).toFloat() / most else 0f, own = t.uid == android.os.Process.myUid()) { if (app != null) startActivity(AppActivity.intent(this, app.pkg)) }
            }
            val cable = rows.isEmpty() && core.usage.cable
            val total = Traffic(0, all.sumOf { it.down }, all.sumOf { it.up })
            runOnUiThread {
                if (tab != 2 || !data || state != listOf(span, back, net, order, query.lowercase())) return@runOnUiThread
                none.setText(if (!allowed) R.string.data_need_text else if (cable) R.string.data_lan else if (q.isNotEmpty()) R.string.no_apps else R.string.data_empty)
                dataBar.visibility = if (allowed) View.VISIBLE else View.GONE
                noneButton.visibility = if (allowed) View.GONE else View.VISIBLE
                adapter?.set(rows)
                heading(if (allowed) Texts.bytes(total.total) + "   " + Texts.flow(this, total) else "", span > 0 && range().first > LocalDate.now().minusDays(Usage.DAYS.toLong()))
            }
        }
    }

    private fun details(e: Entry) {
        val app = core.apps.byUid(e.uid)
        val isName = Lists.clean(e.name) == e.name
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (isName) {
            if (app != null) items += getString(if (e.ok) R.string.block_for_app else R.string.allow_for_app, app.label) to { core.store.setRule(app.pkg, e.name, !e.ok); toast(R.string.rule_saved) }
            items += getString(if (e.ok) R.string.block_for_all else R.string.allow_for_all) to { core.store.setRule(null, e.name, !e.ok); toast(R.string.rule_saved) }
        }
        if (app != null) items += getString(R.string.open_app_page, app.label) to { startActivity(AppActivity.intent(this, app.pkg)) }
        if (e.ok.not() && (e.reason.name == "LIST" || e.reason.name == "RULE_GLOBAL")) items += getString(R.string.filter_lists) to { startActivity(Intent(this, FilterActivity::class.java)) }
        Popup(this).setTitle(e.name).setMessage("${core.apps.name(e.uid)}\n${Texts.reason(this, e)}\n${Texts.date(this, Texts.day(e.time))}, ${Texts.clock(this, e.time)}").setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun open(i: Intent) = try { startActivity(i) } catch (_: android.content.ActivityNotFoundException) { toast(R.string.app_missing) }

    companion object {
        private const val REQ_VPN = 1
        private const val REQ_NOTES = 2
        private const val PAGE = 300
        private const val DATA = 2
    }
}
