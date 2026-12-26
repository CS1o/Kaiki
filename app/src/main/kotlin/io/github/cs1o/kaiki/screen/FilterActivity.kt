package io.github.cs1o.kaiki.screen

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.ListEntry
import io.github.cs1o.kaiki.data.Store
import io.github.cs1o.kaiki.data.Updates
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.toast
import java.time.ZonedDateTime

/** Sperrlisten, ihre Aktualisierung und die eigenen Regeln für alle Apps. */
class FilterActivity : Screen() {
    private lateinit var c: Cards
    private lateinit var scroll: ScrollView
    private val refresh = { draw() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header(getString(R.string.filter_lists))
        val list = column { setPadding(dp(16), 0, dp(16), dp(32)) }
        c = Cards(this, p, list)
        scroll = ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
        body.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }
    override fun onResume() { super.onResume(); if (stale()) return recreate(); core.watch(refresh); draw() }
    override fun onPause() { super.onPause(); core.unwatch(refresh) }

    private fun draw() {
        val y = scroll.scrollY
        c.clear()
        val g = core.store.global
        c.section(R.string.own_rules)
        c.action(R.string.rules_all, if (g.isEmpty()) getString(R.string.rules_none) else resources.getQuantityString(R.plurals.rules, g.size, g.size)) { startActivity(Intent(this, RulesActivity::class.java)) }

        val all = core.store.lists
        c.section(R.string.lists_hagezi)
        all.filter { !it.own && it.id !in Store.CLASSICS }.forEach(::entry)
        c.note(R.string.lists_note)
        c.section(R.string.lists_classics)
        all.filter { it.id in Store.CLASSICS }.forEach(::entry)
        c.note(R.string.lists_classics_note)
        c.section(R.string.own_lists)
        all.filter { it.own }.forEach(::entry)
        c.action(R.string.add_list, getString(R.string.add_list_text)) { add() }

        c.section(R.string.updates)
        val prefs = core.prefs
        c.pick(R.string.auto_update, Updates.CHOICES.map(::every), Updates.CHOICES.indexOf(prefs.updateEvery)) { prefs.updateEvery = Updates.CHOICES[it]; Updates.schedule(this); draw() }
        if (prefs.updateEvery > 0) c.toggle(R.string.update_wifi, R.string.update_wifi_text, prefs.updateWifi) { prefs.updateWifi = it; Updates.schedule(this) }
        c.action(R.string.update_lists, getString(if (core.lists.working.isEmpty()) R.string.update_lists_text else R.string.loading)) { core.background.execute { Updates.load(this) } }
        if (prefs.updateEvery > 0) c.note(getString(R.string.next_update, Texts.time(this, Updates.next(ZonedDateTime.now(), prefs.updateEvery).toInstant().toEpochMilli(), false)))
        c.shape()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun every(h: Int) = when (h) { 0 -> getString(R.string.update_off); 24 -> getString(R.string.update_daily); else -> getString(R.string.update_hours, h) }

    private fun entry(e: ListEntry) {
        val text = when {
            e.id in core.lists.working -> getString(R.string.loading)
            e.error.isNotEmpty() -> getString(R.string.list_error, e.error)
            e.size > 0 -> resources.getQuantityString(R.plurals.domains, e.size, e.size) + " · " + getString(R.string.checked, Texts.time(this, e.updated, false))
            else -> getString(ABOUT[e.id] ?: R.string.list_not_loaded)
        }
        c.toggle(e.name, text, e.on) { on ->
            core.store.setList(e.copy(on = on))
            if (on) core.background.execute { if (core.lists.load(e.id, true)) core.store.changed() }
        }.setOnLongClickListener { if (e.own) remove(e); e.own }
    }

    private fun add() = ask(R.string.add_list, "https://…", "") { raw ->
        val url = raw.trim()
        val host = try { android.net.Uri.parse(url).host } catch (_: Exception) { null }
        if (!url.startsWith("https://") || host.isNullOrEmpty()) { toast(R.string.https_only); return@ask }
        val e = ListEntry("own${System.currentTimeMillis()}", url.substringAfterLast('/').ifEmpty { host }.take(40) + " ($host)", url, true, own = true)
        core.store.setList(e)
        core.background.execute { if (core.lists.load(e.id, true)) core.store.changed() }
    }
    private fun remove(e: ListEntry) { Popup(this).setTitle(e.name).setMessage(e.url).setPositiveButton(R.string.delete) { _, _ -> core.lists.delete(e.id) }.setNegativeButton(android.R.string.cancel, null).show() }

    companion object {
        private val ABOUT = mapOf(
            "light" to R.string.list_light, "normal" to R.string.list_normal, "pro" to R.string.list_pro, "proplus" to R.string.list_proplus, "ultimate" to R.string.list_ultimate,
            "tif" to R.string.list_tif, "tifmedium" to R.string.list_tifmedium, "fake" to R.string.list_fake, "popup" to R.string.list_popup, Store.DOH to R.string.list_doh,
            "samsung" to R.string.list_maker, "xiaomi" to R.string.list_maker, "tiktok" to R.string.list_maker, "gambling" to R.string.list_gambling,
            "adguard" to R.string.list_adguard, "stevenblack" to R.string.list_stevenblack, "lowe" to R.string.list_lowe,
        )
    }
}
