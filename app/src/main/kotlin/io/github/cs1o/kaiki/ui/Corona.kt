package io.github.cs1o.kaiki.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Das Logo in groß. Solange der Schutz läuft, wandert der Lichtpunkt um die schwarze Scheibe und der Strahlenkranz
 * lebt. Alle Ebenen werden einmal gemalt und danach nur noch gedreht. Bewegt wird mit 30 Bildern je Sekunde und nur,
 * wenn man es sieht. Im Energiesparmodus und bei abgeschalteten Animationen steht das Bild still.
 */
@SuppressLint("ViewConstructor")
class Corona(c: Context, private val p: Palette) : View(c) {
    private var level = 0f
    private var fade: ValueAnimator? = null
    private var shown = false
    private val seen = Rect()
    private val box = RectF()
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private var layers: List<Bitmap> = emptyList()

    /** Beim Einschalten geht das Licht langsam auf, beim Ausschalten schneller wieder aus. */
    var on = false
        set(v) {
            if (field == v) return
            field = v
            fade?.cancel()
            if (!shown || !ValueAnimator.areAnimatorsEnabled()) { level = if (v) 1f else 0f; invalidate() }
            else fade = ValueAnimator.ofFloat(level, if (v) 1f else 0f).apply {
                duration = if (v) 1400 else 450
                addUpdateListener { level = it.animatedValue as Float; invalidate() }
                start()
            }
            run()
        }

    private val beat = object : Runnable {
        override fun run() {
            if (!shown || !on || still()) return
            // Weggescrollt: nur ab und zu nachsehen, ob es wieder im Bild ist
            val visible = getLocalVisibleRect(seen)
            if (visible) invalidate()
            postOnAnimationDelayed(this, if (visible) 25 else 400)
        }
    }

    private fun run() { removeCallbacks(beat); beat.run() }
    private fun still() = !ValueAnimator.areAnimatorsEnabled() || context.getSystemService(PowerManager::class.java).isPowerSaveMode

    override fun onVisibilityAggregated(visible: Boolean) { super.onVisibilityAggregated(visible); shown = visible; run() }
    /** Die Übersicht setzt die Ansicht beim Neuzeichnen um. Ein laufendes Aufgehen des Lichts darf dabei nicht abreißen. */
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); shown = false; removeCallbacks(beat) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (w > 0 && w != ow) layers = paint(w) }

    override fun onDraw(c: Canvas) {
        if (layers.isEmpty()) return
        val m = width / 2f
        val unit = width / SPAN
        val t = SystemClock.uptimeMillis()
        fun turn(millis: Long) = t % millis * 360f / millis
        fun wave(millis: Long) = sin(t % millis * 2 * PI / millis).toFloat()
        if (level < 1f) {
            line.style = Paint.Style.STROKE
            line.strokeWidth = 1.6f * unit
            line.color = p.textDim.alpha(0.55f * (1 - level))
            c.drawCircle(m, m, 25f * unit, line)
        }
        if (level <= 0f) return
        val (rays, body, flare) = layers
        fun layer(b: Bitmap, angle: Float, size: Float, alpha: Float) {
            c.save(); c.rotate(angle, m, m); c.scale(size, size, m, m)
            image.alpha = (255 * alpha * level).toInt().coerceIn(0, 255)
            box.set(0f, 0f, width.toFloat(), width.toFloat())
            c.drawBitmap(b, null, box, image)
            c.restore()
        }
        val open = 0.82f + 0.18f * level
        layer(rays, turn(97_000), open * (1f + 0.025f * wave(7_000)), 0.80f + 0.20f * wave(5_300))
        layer(rays, 140f - turn(71_000), open * (1f - 0.03f * wave(8_900)), 0.70f + 0.25f * wave(6_700))
        val angle = turn(48_000)
        layer(body, angle, 1f, 1f)
        // Der Lichtpunkt blitzt beim Einschalten kurz auf
        val flash = 1f + 0.5f * sin(level * PI).toFloat()
        c.save(); c.rotate(angle, m, m); c.translate(17.6f * unit, -17f * unit)
        layer(flare, 0f, flash * (1f + 0.06f * wave(3_100)), 1f)
        c.restore()
    }

    /** Strahlen, Ring mit Scheibe und Lichtpunkt. Maße wie im App-Symbol, Mittelpunkt (54, 54). */
    private fun paint(w: Int): List<Bitmap> {
        val glow = p.glow
        fun sheet(size: Int, draw: (Canvas, Paint) -> Unit) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it)
            c.scale(size / SPAN, size / SPAN); c.translate(SPAN / 2 - 54, SPAN / 2 - 54)
            draw(c, Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        }
        // Weiche Strahlen brauchen keine volle Auflösung
        val rays = sheet(minOf(w, 320)) { c, q ->
            val around = SweepGradient(54f, 54f, IntArray(RAYS.size + 1) { glow.alpha(RAYS[it % RAYS.size]) }, null)
            val reach = SPAN / 2
            val out = RadialGradient(54f, 54f, reach, intArrayOf(0, 0, Color.BLACK.alpha(0.75f), Color.BLACK.alpha(0.28f), Color.BLACK.alpha(0.08f), 0), floatArrayOf(0f, 0.57f, 0.66f, 0.79f, 0.91f, 1f), Shader.TileMode.CLAMP)
            q.shader = ComposeShader(around, out, PorterDuff.Mode.DST_IN)
            c.drawCircle(54f, 54f, reach, q)
        }
        val body = sheet(w) { c, q ->
            q.shader = LinearGradient(72f, 34f, 38f, 76f, intArrayOf(Color.WHITE, mix(Color.WHITE, glow, 0.5f), glow.alpha(0.45f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(54f, 54f, 25.6f, q)
            q.shader = null; q.color = 0xFF04040A.toInt()
            c.drawCircle(53.6f, 54.4f, 24.3f, q)
        }
        val flare = sheet(w) { c, q ->
            q.shader = RadialGradient(54f, 54f, 17f, intArrayOf(Color.WHITE, Color.WHITE.alpha(0.95f), mix(Color.WHITE, glow, 0.6f).alpha(0.4f), glow.alpha(0f)), floatArrayOf(0f, 0.16f, 0.4f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(54f, 54f, 17f, q)
            q.shader = null; q.color = Color.WHITE
            c.drawCircle(54f, 54f, 4.2f, q)
        }
        return listOf(rays, body, flare)
    }

    companion object {
        /** So viele Einheiten des App-Symbols passen ins Bild. */
        private const val SPAN = 80f
        /** Helligkeit der Strahlen rundherum. */
        private val RAYS = floatArrayOf(0.9f, 0.45f, 0.75f, 0.3f, 0.6f, 1f, 0.5f, 0.35f, 0.8f, 0.55f, 0.25f, 0.7f, 0.95f, 0.4f, 0.6f, 0.3f, 0.85f, 0.5f)

        /** Nachthimmel hinter dem Logo. */
        fun night(p: Palette, radius: Float) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.nightTop, p.nightDeep)).apply { cornerRadius = radius }
    }
}
