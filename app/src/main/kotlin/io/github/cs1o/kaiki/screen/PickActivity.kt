package io.github.cs1o.kaiki.screen

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppInfo
import io.github.cs1o.kaiki.data.NetRight
import io.github.cs1o.kaiki.data.Vpn
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Mark
import io.github.cs1o.kaiki.ui.WRAP
import io.github.cs1o.kaiki.ui.alpha
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.field
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.pill
import io.github.cs1o.kaiki.ui.ripple
import io.github.cs1o.kaiki.ui.row
import io.github.cs1o.kaiki.ui.weight

/** Auswahl der Apps für eine VPN-Verbindung, mit Suche. */
class PickActivity : Screen() {
    private val id get() = intent.getStringExtra("id").orEmpty()
    private lateinit var vpn: Vpn
    /** Stand der Haken, solange noch nicht gespeichert ist. */
    private val chosen = HashMap<String, HomeAccess>()
    private var touched = false
    private var apps: List<AppInfo> = emptyList()
    private var query = ""
    private val adapter = Rows()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        vpn = core.vpns.find(id) ?: return finish()
        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        (state?.getSerializable("chosen") as? HashMap<String, HomeAccess>).let { if (it != null) { chosen += it; touched = true } else chosen += vpn.apps }
        header(getString(R.string.pick_title, vpn.name), pill(getString(R.string.done), p.accent, p.onAccent) { touched = true; finish() })
        val input = field(p, getString(R.string.search_apps)).apply {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) { query = s.toString().trim().lowercase(); adapter.show() }
            })
        }
        val none = label(getString(R.string.no_apps), 15f, p.textDim).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(48), dp(24), dp(48)) }
        val list = ListView(this).apply { divider = null; selector = ripple(null, 0, 0f); isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, 0, 0, dp(24)); adapter = this@PickActivity.adapter; emptyView = none; setOnItemClickListener { _, v, i, _ -> flip(this@PickActivity.adapter.getItem(i), (v as LinearLayout).getChildAt(2) as Mark); this@PickActivity.adapter.notifyDataSetChanged() } }
        body.addView(column {
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(input, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })
            addView(FrameLayout(context).apply { addView(none); addView(list) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        // Ohne Eingabe soll die Tastatur zu bleiben
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)

        core.background.execute {
            core.apps.refresh()
            val all = core.apps.sorted.filter { it.net != NetRight.NEVER && !core.store.app(it.pkg).direct }.sortedBy { it.pkg !in chosen }
            runOnUiThread { apps = all; adapter.show() }
        }
    }

    override fun onSaveInstanceState(s: Bundle) { super.onSaveInstanceState(s); if (touched) s.putSerializable("chosen", HashMap(chosen)) }
    /** Gespeichert wird beim Verlassen, egal ob über „Fertig“ oder „Zurück“. */
    override fun onPause() {
        super.onPause()
        if (!touched || !::vpn.isInitialized) return
        val now = chosen.filterValues { it != HomeAccess.OFF }
        if (now != core.vpns.find(id)?.apps) core.vpns.change(id) { it.copy(apps = now) }
    }

    private fun flip(a: AppInfo, m: Mark) {
        touched = true
        m.on = !m.on
        // Wer vorher „Nur über …“ hatte, bekommt das beim erneuten Anhaken zurück
        if (m.on) chosen[a.pkg] = vpn.access(a.pkg).takeIf { it != HomeAccess.OFF } ?: HomeAccess.HOME else chosen -= a.pkg
    }

    private inner class Rows : BaseAdapter() {
        private var shown: List<AppInfo> = emptyList()
        /** System-Apps ohne Symbol erscheinen nur, wenn sie gewählt sind oder gesucht werden. */
        fun show() { shown = apps.filter { if (query.isEmpty()) !it.hidden || it.pkg in chosen else query in it.label.lowercase() || query in it.pkg.lowercase() }; notifyDataSetChanged() }
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val a = shown[i]
            val v = old as? LinearLayout ?: row {
                minimumHeight = dp(58)
                addView(ImageView(context), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                addView(column { addView(label("", 15f, p.text).apply { setSingleLine() }); addView(label("", 13f, p.textDim).apply { maxLines = 2 }) }, weight())
                addView(Mark(context, p, false), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(12) })
            }
            val top = dp(if (i == 0) 24f else 5f).toFloat()
            val bottom = dp(if (i == shown.size - 1) 24f else 5f).toFloat()
            val fill = android.graphics.drawable.GradientDrawable().apply { setColor(p.card); cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom) }
            v.background = android.graphics.drawable.InsetDrawable(android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(p.text.alpha(0.1f)), fill, fill), 0, 0, 0, dp(2))
            v.setPaddingRelative(dp(16), dp(7), dp(18), dp(9))
            (v.getChildAt(0) as ImageView).setImageDrawable(core.apps.icon(a.pkg))
            val mid = v.getChildAt(1) as LinearLayout
            (mid.getChildAt(0) as TextView).text = a.label
            (mid.getChildAt(1) as TextView).let {
                it.text = if (chosen[a.pkg] == HomeAccess.ALL) getString(R.string.only_home, vpn.name) else if (a.net == NetRight.REVOKED) getString(R.string.net_revoked) else ""
                it.visibility = if (it.text.isEmpty()) View.GONE else View.VISIBLE
            }
            val m = v.getChildAt(2) as Mark
            m.on = a.pkg in chosen
            v.setOnClickListener { flip(a, m); notifyDataSetChanged() }
            v.focusable = View.NOT_FOCUSABLE
            return v
        }
    }

    companion object {
        fun intent(c: Context, id: String): Intent = Intent(c, PickActivity::class.java).putExtra("id", id)
    }
}
