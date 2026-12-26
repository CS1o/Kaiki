package io.github.cs1o.kaiki.screen

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.net.Lists
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.iconButton
import io.github.cs1o.kaiki.ui.toast

/** Eigene Regeln, die für alle Apps gelten. */
class RulesActivity : Screen() {
    private lateinit var cards: Cards

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header(getString(R.string.rules_all), iconButton(R.drawable.ic_add, R.string.add_domain, p.text) { add() })
        val list = column { setPadding(dp(16), 0, dp(16), dp(32)) }
        cards = Cards(this, p, list)
        body.addView(ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        draw()
    }

    private fun draw() {
        cards.clear()
        val g = core.store.global.toSortedMap(compareBy { it.removePrefix("*.") })
        for ((title, allow) in listOf(R.string.is_blocked to false, R.string.is_allowed to true)) {
            val part = g.filterValues { it == allow }.keys
            if (part.isEmpty()) continue
            cards.section(title)
            for (d in part) cards.line(d, null) {
                Popup(this).setTitle(d).setItems(arrayOf(getString(if (allow) R.string.block_always else R.string.allow_always), getString(R.string.delete))) { _, i ->
                    core.store.setRule(null, d, if (i == 0) !allow else null)
                    draw()
                }.show()
            }
        }
        cards.note(R.string.rules_note)
        cards.shape()
    }

    private fun add() = ask(R.string.add_domain, "beispiel.de\n*.beispiel.de", "", 4) { raw ->
        val names = raw.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.mapNotNull { t -> Lists.clean(t)?.let { if (t.startsWith("*.")) "*.$it" else it } }
        if (names.isEmpty()) return@ask toast(R.string.bad_domain)
        Popup(this).setTitle(names.singleOrNull() ?: resources.getQuantityString(R.plurals.rules, names.size, names.size)).setItems(arrayOf(getString(R.string.block_always), getString(R.string.allow_always))) { _, i ->
            names.forEach { core.store.setRule(null, it, i == 1) }
            draw()
        }.show()
    }
}
