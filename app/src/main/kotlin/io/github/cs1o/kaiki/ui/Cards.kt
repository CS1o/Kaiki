package io.github.cs1o.kaiki.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.cs1o.kaiki.R

/** Baut Einstellungslisten: Abschnitte aus Karten mit schmalen Fugen, außen stark und innen leicht gerundet. */
class Cards(private val a: Activity, private val p: Palette, val list: LinearLayout) {
    private var group: LinearLayout? = null
    private val groups = ArrayList<LinearLayout>()

    /** Was vor dem Neuaufbau ausgewählt war. Mit der Fernbedienung stünde man sonst jedes Mal wieder am Anfang. */
    private var way: List<Int>? = null

    fun clear() { way = Focus.path(list); list.removeAllViews(); group = null; groups.clear() }

    fun section(title: Int = 0) = section(if (title == 0) "" else a.getString(title))
    /** [end] steht rechts neben der Überschrift. */
    fun section(title: String, end: View? = null) {
        if (end != null) list.addView(a.row {
            setPaddingRelative(dp(16), dp(14), 0, dp(4))
            addView(a.label(title, 14f, p.accent, true).apply { isAccessibilityHeading = true }, weight())
            addView(end)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        else list.addView(if (title.isNotEmpty()) a.label(title, 14f, p.accent, true).apply { setPadding(dp(16), dp(22), dp(16), dp(8)); isAccessibilityHeading = true } else View(a), LinearLayout.LayoutParams(MATCH, if (title.isNotEmpty()) WRAP else a.dp(14)))
        group = a.column().also { groups += it; list.addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
    }

    fun add(v: View, height: Int = WRAP) = group!!.addView(v, LinearLayout.LayoutParams(MATCH, height))
    fun note(text: CharSequence) = list.addView(a.label(text, 13f, p.textDim).apply { setPadding(dp(16), dp(12), dp(16), 0); setLineSpacing(0f, 1.15f) })
    fun note(text: Int) = note(a.getString(text))

    /** Zum Schluss aufrufen: gibt jeder Karte ihre Form. */
    fun shape() {
        for (box in groups) {
            for (i in 0 until box.childCount) {
                val v = box.getChildAt(i)
                val t = a.dp(if (i == 0) 24f else 5f).toFloat()
                val b = a.dp(if (i == box.childCount - 1) 24f else 5f).toFloat()
                val radii = floatArrayOf(t, t, t, t, b, b, b, b)
                val fill = GradientDrawable().apply { setColor(p.card); cornerRadii = radii }
                val mask = GradientDrawable().apply { setColor(-1); cornerRadii = radii }
                v.background = RippleDrawable(ColorStateList.valueOf(p.text.alpha(0.1f)), fill, mask)
                (v.layoutParams as LinearLayout.LayoutParams).topMargin = if (i == 0) 0 else a.dp(2)
            }
        }
        Focus.back(list, way)
        way = null
    }

    fun line(title: CharSequence, text: CharSequence?, start: View? = null, end: View? = null, click: (() -> Unit)? = null): LinearLayout {
        val r = a.row {
            minimumHeight = dp(68)
            setPaddingRelative(dp(if (start == null) 20 else 16), dp(12), dp(16), dp(12))
            start?.let { addView(it, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16) }) }
            addView(a.column {
                addView(a.label(title, 16f, p.text))
                addView(a.label(text ?: "", 13f, p.textDim).apply { setPadding(0, dp(2), 0, 0); visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE })
            }, weight())
            end?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) }) }
            if (click != null) setOnClickListener { click() }
        }
        add(r)
        return r
    }
    /** Ändert die kleine zweite Zeile einer Karte. */
    fun setText(line: LinearLayout, text: CharSequence) {
        for (i in 0 until line.childCount) ((line.getChildAt(i) as? LinearLayout)?.getChildAt(1) as? TextView)?.let { it.text = text; it.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE; return }
    }

    fun badge(icon: Int, strong: Boolean = false) = a.glyph(icon, if (strong) p.onAccent else p.onAccentSoft).apply {
        background = rounded(if (strong) p.accent else p.accentSoft, dp(20f).toFloat())
        val m = dp(9)
        setPadding(m, m, m, m)
    }
    fun entry(icon: Int, title: Int, text: CharSequence, click: () -> Unit) = line(a.getString(title), text, badge(icon), null, click)
    fun warn(title: CharSequence, text: CharSequence, click: (() -> Unit)?) = line(title, text, a.glyph(R.drawable.ic_info, 0xFFFFFFFF.toInt()).apply { background = rounded(0xFFB3541E.toInt(), dp(20f).toFloat()); val m = dp(9); setPadding(m, m, m, m) }, null, click)
    fun app(icon: Drawable) = ImageView(a).apply { setImageDrawable(icon) }

    fun toggle(title: CharSequence, text: CharSequence?, on: Boolean, start: View? = null, change: (Boolean) -> Unit): LinearLayout {
        val s = Toggle(a, p, on)
        lateinit var row: LinearLayout
        fun state() { row.stateDescription = a.getString(if (s.on) R.string.on else R.string.off) }
        row = line(title, text, start, s) { s.on = !s.on; state(); change(s.on) }
        state()
        return row
    }
    fun toggle(title: Int, text: Int, on: Boolean, change: (Boolean) -> Unit) = toggle(a.getString(title), if (text == 0) null else a.getString(text), on, null, change)

    fun action(title: Int, text: CharSequence?, click: () -> Unit) = line(a.getString(title), text, null, null, click)

    /** Auswahlpunkt als Karte. */
    fun radio(title: Int, text: Int, on: Boolean, click: () -> Unit): LinearLayout = radio(a.getString(title), if (text == 0) null else a.getString(text), on, null, click)
    fun radio(title: String, text: String?, on: Boolean, end: View? = null, click: () -> Unit): LinearLayout = line(title, text, Mark(a, p, true).apply { this.on = on; setPadding(0, 0, 0, 0) }, end, click).also {
        it.getChildAt(0).layoutParams = LinearLayout.LayoutParams(a.dp(24), a.dp(24)).apply { marginEnd = a.dp(16) }
        it.stateDescription = a.getString(if (on) R.string.on else R.string.off)
    }
    /** Wie oben, aber der Kreis hat eine eigene Aufgabe. Er bekommt dafür die ganze linke Seite als Tippfläche. */
    fun radio(title: String, text: String?, on: Boolean, end: View?, quick: () -> Unit, quickText: String, click: () -> Unit): LinearLayout = radio(title, text, on, end, click).also { r ->
        val mark = r.getChildAt(0)
        r.removeViewAt(0)
        r.setPaddingRelative(0, 0, r.paddingEnd, 0)
        r.getChildAt(0).setPadding(0, a.dp(12), 0, a.dp(12))
        r.addView(FrameLayout(a).apply {
            addView(mark, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            mark.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            contentDescription = quickText
            background = RippleDrawable(ColorStateList.valueOf(p.text.alpha(0.14f)), null, null)
            setOnClickListener { quick() }
        }, 0, LinearLayout.LayoutParams(a.dp(56), MATCH).apply { gravity = Gravity.CENTER_VERTICAL })
    }

    fun pick(title: Int, options: List<String>, selected: Int, change: (Int) -> Unit) {
        var now = selected.coerceIn(0, options.size - 1)
        lateinit var row: LinearLayout
        row = action(title, options[now]) {
            Popup(a).setTitle(title).setSingleChoiceItems(options.toTypedArray(), now) { d, i ->
                now = i
                setText(row, options[i])
                d.dismiss()
                change(i)
            }.show()
        }
    }
}

/** Kleiner Dialog mit einem Textfeld. */
fun Activity.ask(title: Int, hint: CharSequence, text: String, lines: Int = 1, done: (String) -> Unit) {
    val p = Palette(this)
    val f = field(p, hint, lines).apply { setText(text); setSelection(text.length) }
    Popup(this).setTitle(title).setView(column { setPadding(dp(24), dp(4), dp(24), dp(4)); addView(f, LinearLayout.LayoutParams(MATCH, WRAP)) })
        .setPositiveButton(android.R.string.ok) { _, _ -> done(f.text.toString()) }.setNegativeButton(android.R.string.cancel, null).withKeyboard().show()
    f.requestFocus()
}

fun Activity.field(p: Palette, hint: CharSequence, lines: Int = 1) = EditText(this).apply {
    this.hint = hint
    textSize = 16f
    setTextColor(p.text)
    setHintTextColor(p.textDim)
    background = rounded(p.raised, dp(16f).toFloat())
    setPadding(dp(16), dp(12), dp(16), dp(12))
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    // Schlüssel und Domains gehen keine Tastatur etwas an
    imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    if (lines > 1) { minLines = lines; maxLines = lines * 2; gravity = android.view.Gravity.TOP }
}
