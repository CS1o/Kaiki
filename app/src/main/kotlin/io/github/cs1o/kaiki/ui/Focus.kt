package io.github.cs1o.kaiki.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.ScrollView

/** Läuft die App auf einem Fernseher? */
val Context.isTv get() = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

/** Breit und quer, etwa Fernseher und Tablet: Die Leiste steht dann links und die Übersicht hat zwei Spalten. */
val Context.isWide get() = resources.configuration.let { it.screenWidthDp >= 720 && it.screenWidthDp > it.screenHeightDp }

/** Bedienung mit Fernbedienung oder Tastatur. */
object Focus {
    /** Zeichnet einen Rahmen um das, was gerade ausgewählt ist. Beim Tippen mit dem Finger ist er nicht zu sehen. */
    fun ring(root: ViewGroup, p: Palette) {
        val ring = GradientDrawable().apply { setStroke(root.dp(3), p.mark); cornerRadius = root.dp(24f).toFloat() }
        val now = Rect()
        val last = Rect()
        root.overlay.add(ring)
        root.viewTreeObserver.addOnPreDrawListener(ViewTreeObserver.OnPreDrawListener {
            // Eine Liste behält den Fokus selbst, gemeint ist die gewählte Zeile
            val f = root.findFocus().let { if (it is AbsListView) it.selectedView else it }
            if (f == null || root.isInTouchMode || f is ScrollView || f is HorizontalScrollView || !f.isShown || !f.getGlobalVisibleRect(now)) now.setEmpty()
            else {
                f.getDrawingRect(now)
                root.offsetDescendantRectToMyCoords(f, now)
                now.inset(-root.dp(2), -root.dp(2))
            }
            if (now != last) {
                last.set(now)
                ring.cornerRadius = minOf(root.dp(24f).toFloat(), now.height() / 2f)
                ring.bounds = now
                root.invalidate()
            }
            true
        })
    }

    /** Wo in [box] die Auswahl steht, als Weg durch die Ansichten. Null, wenn sie woanders ist. */
    fun path(box: ViewGroup): List<Int>? {
        var v: View = box.findFocus() ?: return null
        val way = ArrayList<Int>()
        while (v !== box) { val up = v.parent as? ViewGroup ?: return null; way += up.indexOfChild(v); v = up }
        return way.reversed()
    }

    /** Setzt die Auswahl nach einem Neuaufbau wieder dorthin, wo sie war, oder möglichst nah daran. */
    fun back(box: ViewGroup, way: List<Int>?) {
        if (way == null || box.isInTouchMode) return
        var v: View = box
        for (i in way) v = (v as? ViewGroup)?.takeIf { it.childCount > 0 }?.let { it.getChildAt(minOf(i, it.childCount - 1)) } ?: break
        if (!v.requestFocus()) box.requestFocus()
    }
}
