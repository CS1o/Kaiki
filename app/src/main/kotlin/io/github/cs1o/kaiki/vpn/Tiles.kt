package io.github.cs1o.kaiki.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.cs1o.kaiki.Languages
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.screen.MainActivity

abstract class SimpleTile : TileService() {
    protected fun show(label: Int, on: Boolean, usable: Boolean, text: Int, name: String? = null) = qsTile?.run {
        val c = Languages.of(this@SimpleTile)
        this.label = c.getString(label)
        subtitle = name ?: c.getString(text)
        state = if (!usable) Tile.STATE_UNAVAILABLE else if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        updateTile()
    }
    override fun onStartListening() = draw()
    abstract fun draw()

    @SuppressLint("StartActivityAndCollapseDeprecated")
    protected fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("start", true)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 5, i, PendingIntent.FLAG_IMMUTABLE)) else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}

/** Kachel für den Schutz: an, aus. */
class ProtectTile : SimpleTile() {
    override fun draw() { show(R.string.app_name, Waechter.on, true, if (Waechter.on) R.string.on else if (core.prefs.pausedUntil > System.currentTimeMillis()) R.string.paused else R.string.off) }
    override fun onClick() {
        if (Waechter.on) return unlocked { Waechter.stop(this) }
        if (VpnService.prepare(this) != null) openApp() else Waechter.start(this)
    }
    /** Ausschalten soll nicht am Sperrbildschirm vorbei gehen. */
    private fun unlocked(run: () -> Unit) { if (isLocked) unlockAndRun(run) else run() }
}

/** Kachel für das VPN nach Hause. */
class HomeTile : SimpleTile() {
    override fun draw() {
        val has = core.vpns.chosen != null
        val at = Waechter.state?.outside?.atHome == true && Waechter.on
        show(R.string.home_vpn, has && core.prefs.homeOn && Waechter.on, has, if (!has) R.string.not_set_up else if (!core.prefs.homeOn) R.string.off else if (at) R.string.at_home else if (Waechter.on) R.string.on else R.string.off,
            // Läuft eine Verbindung, steht ihr Name da
            if (has && Waechter.on && !at) core.vpnName() else null)
    }
    override fun onClick() {
        if (core.vpns.chosen == null) return openApp()
        if (!Waechter.on) { core.prefs.homeOn = true; if (VpnService.prepare(this) != null) openApp() else Waechter.start(this) }
        else { core.prefs.homeOn = !core.prefs.homeOn; Waechter.refresh() }
        draw()
    }
}
