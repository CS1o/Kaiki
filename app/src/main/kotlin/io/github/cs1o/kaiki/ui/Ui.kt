package io.github.cs1o.kaiki.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.Prefs

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

val EASE_OUT = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())
fun View.dp(v: Float): Int = context.dp(v)
fun View.dp(v: Int): Int = context.dp(v)
fun Context.sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

fun Context.toast(id: Int, vararg args: Any) = Toast.makeText(this, getString(id, *args), Toast.LENGTH_SHORT).show()


/**
 * Farben nach Material 3. Entweder dynamisch aus der Farbwahl des Systems oder die eigene
 * feste Palette, jeweils hell, dunkel oder mit echtem Schwarz.
 */
class Palette(c: Context, prefs: Prefs = c.core.prefs) {
    val dark = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val oled = dark && prefs.oled
    private val dynamic = prefs.dynamicColors
    private fun pick(c: Context, light: Int, night: Int, ownLight: Long, ownNight: Long) =
        if (dynamic) c.getColor(if (dark) night else light) else (if (dark) ownNight else ownLight).toInt()
    /** Zieht Flächen auf OLED Richtung Schwarz, damit sie sich gerade noch abheben. */
    private fun Int.deep(keep: Float) = if (!oled) this else Color.rgb((Color.red(this) * keep).toInt(), (Color.green(this) * keep).toInt(), (Color.blue(this) * keep).toInt())
    val surface = pick(c, android.R.color.system_neutral1_50, android.R.color.system_neutral1_900, 0xFFF7F5FC, 0xFF0F0E17).deep(0f)
    val card = pick(c, android.R.color.system_neutral1_0, android.R.color.system_neutral1_800, 0xFFFFFFFF, 0xFF1C1A27).deep(0.45f)
    val raised = pick(c, android.R.color.system_neutral2_100, android.R.color.system_neutral2_700, 0xFFE4E0F0, 0xFF413D53).deep(0.55f)
    val text = pick(c, android.R.color.system_neutral1_900, android.R.color.system_neutral1_50, 0xFF1B1924, 0xFFE8E4F2)
    val textDim = pick(c, android.R.color.system_neutral2_600, android.R.color.system_neutral2_300, 0xFF534F63, 0xFFC6C1D6)
    val accent = pick(c, android.R.color.system_accent1_600, android.R.color.system_accent1_200, 0xFF5B47C4, 0xFFC9BFFF)
    val onAccent = pick(c, android.R.color.system_accent1_0, android.R.color.system_accent1_800, 0xFFFFFFFF, 0xFF2C1B87)
    val accentSoft = pick(c, android.R.color.system_accent1_100, android.R.color.system_accent2_700, 0xFFE5DEFF, 0xFF443A7A)
    val onAccentSoft = pick(c, android.R.color.system_accent1_900, android.R.color.system_accent1_100, 0xFF1B0B5E, 0xFFE5DEFF)

    /**
     * Kräftige Farbe für Ausgewähltes. Aus einem grauen Hintergrundbild macht Android auch graue
     * Akzente, dann springt das eigene Lila ein.
     */
    val mark: Int
    val onMark: Int

    /** Licht und Nachthimmel hinter dem großen Logo, in Hell und Dunkel gleich. */
    val glow: Int
    val nightTop: Int
    val nightDeep: Int

    /** Für Gesperrtes. */
    val stop = (if (dark) 0xFFFFB4A9 else 0xFFB3261E).toInt()
    val stopSoft = (if (dark) 0xFF5C1A15 else 0xFFF9DEDC).toInt()
    val onStop = (if (dark) 0xFFF9DEDC else 0xFF5C1A15).toInt()

    init {
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        val hue = if (hsv[1] < 0.15f) 246f else hsv[0]
        glow = Color.HSVToColor(floatArrayOf(hue, 0.47f, 1f))
        nightTop = Color.HSVToColor(floatArrayOf(hue, 0.52f, if (oled) 0.13f else 0.23f))
        nightDeep = Color.HSVToColor(floatArrayOf(hue, 0.55f, if (oled) 0f else 0.06f))
        val tone = floatArrayOf(if (hsv[1] < 0.15f) 252f else hsv[0], 0.85f, if (dark) 0.80f else 0.62f)
        // Blau und Lila sind bei gleicher Kraft viel dunkler als Türkis und gingen auf dunklem Grund unter
        while (dark && tone[1] > 0.3f && Color.luminance(Color.HSVToColor(tone)) < 0.25f) { tone[1] -= 0.05f; tone[2] = minOf(1f, tone[2] + 0.04f) }
        mark = Color.HSVToColor(tone)
        onMark = if (Color.luminance(mark) > if (dark) 0.2f else 0.36f) Color.BLACK else Color.WHITE
    }
}

fun Int.alpha(a: Float): Int = Color.argb((255 * a).toInt().coerceIn(0, 255), Color.red(this), Color.green(this), Color.blue(this))

fun rounded(fill: Int, radius: Float) = GradientDrawable().apply { setColor(fill); cornerRadius = radius }

fun ripple(content: Drawable?, color: Int, radius: Float): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(color), content, rounded(Color.WHITE, radius))

fun View.clipRound(radius: Float) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
    }
    clipToOutline = true
}

fun Context.label(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView = Label(this).apply {
    this.text = text
    textSize = size
    setTextColor(color)
    if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false)
}

/** Richtet Text nach der Leserichtung der Oberfläche aus. Sonst stünde Lateinisches zwischen Arabischem auf der falschen Seite. */
private class Label(c: Context) : TextView(c) {
    init { textAlignment = TEXT_ALIGNMENT_VIEW_START }

    override fun setGravity(g: Int) {
        super.setGravity(g)
        textAlignment = if (g and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL) TEXT_ALIGNMENT_GRAVITY else TEXT_ALIGNMENT_VIEW_START
    }
}

fun Context.glyph(res: Int, color: Int) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
}

/** Runder Knopf nur mit Symbol. */
fun Context.iconButton(res: Int, description: Int, color: Int, onClick: () -> Unit) = glyph(res, color).apply {
    contentDescription = getString(description)
    background = ripple(null, color.alpha(0.2f), dp(24f).toFloat())
    val p = dp(12)
    setPadding(p, p, p, p)
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    setOnClickListener { onClick() }
}

fun Context.pill(text: CharSequence, fill: Int, color: Int, onClick: () -> Unit) = label(text, 14f, color, true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(44)
    setPadding(dp(20), dp(8), dp(20), dp(8))
    background = ripple(rounded(fill, dp(22f).toFloat()), color.alpha(0.2f), dp(22f).toFloat())
    setOnClickListener { onClick() }
}

fun Context.column(block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; block() }
fun Context.row(block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    block()
}

fun weight(w: Float = 1f, height: Int = WRAP) = LinearLayout.LayoutParams(0, height, w)

fun View.removeSelf() = (parent as? ViewGroup)?.removeView(this)
