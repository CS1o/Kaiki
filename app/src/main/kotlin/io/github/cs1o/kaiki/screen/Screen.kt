package io.github.cs1o.kaiki.screen

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.LinearLayout
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.ui.Focus
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Palette
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.iconButton
import io.github.cs1o.kaiki.ui.isTv
import io.github.cs1o.kaiki.ui.isWide
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.row
import io.github.cs1o.kaiki.ui.weight

/** Gemeinsamer Rahmen der eigenständigen Bildschirme: Farben, Ränder, Titelzeile. */
@SuppressLint("Registered")
abstract class Screen : Activity() {
    protected lateinit var p: Palette
    protected lateinit var body: LinearLayout

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(io.github.cs1o.kaiki.Languages.wrap(base))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        p = Palette(this)
        look
        body = column { setBackgroundColor(p.surface) }
        window.setDecorFitsSystemWindows(false)
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        setContentView(body)
        Focus.ring(body, p)
        window.insetsController?.setSystemBarsAppearance(if (p.dark) 0 else bars, bars)
        body.setOnApplyWindowInsetsListener { v, wi ->
            val i = wi.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            // Fernseher schneiden am Rand gern etwas ab
            val rim = if (isTv) dp(20) else 0
            v.setPadding(i.left + side + rim, i.top + rim, i.right + side + rim, i.bottom + rim)
            WindowInsets.CONSUMED
        }
    }

    /** Auf breiten Bildschirmen bleibt eine Seite so schmal, dass man sie gut lesen kann. */
    protected open val side get() = if (isWide) maxOf(0, dp(resources.configuration.screenWidthDp - 760) / 2) else 0

    /** Farben oder Sprache wurden auf einer anderen Seite geändert. */
    private val look by lazy { lookNow() }
    private fun lookNow() = core.prefs.run { listOf(dynamicColors, oled, theme, language).joinToString() }
    protected fun stale() = look != lookNow()

    protected fun header(title: String, vararg end: View) = body.addView(row {
        setPaddingRelative(dp(8), dp(8), dp(12), dp(8))
        addView(iconButton(R.drawable.ic_back, R.string.back, p.text) { finish() })
        // Lange Überschriften werden kleiner, statt abgeschnitten zu werden
        addView(label(title, 26f, p.text, true).apply { maxLines = 1; gravity = android.view.Gravity.CENTER_VERTICAL; setAutoSizeTextTypeUniformWithConfiguration(15, 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        end.forEach { addView(it) }
    }, LinearLayout.LayoutParams(MATCH, -2))
}
