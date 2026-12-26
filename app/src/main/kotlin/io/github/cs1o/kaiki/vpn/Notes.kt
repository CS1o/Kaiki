package io.github.cs1o.kaiki.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.cs1o.kaiki.Languages
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppInfo
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.screen.AppActivity
import io.github.cs1o.kaiki.screen.MainActivity
import java.text.DateFormat
import java.util.Date

/** Mitteilungen: die laufende Anzeige, gesperrte Apps und neue Apps. */
class Notes(private val base: Context) {
    private val c get() = Languages.of(base)
    private val nm = base.getSystemService(NotificationManager::class.java)
    private val last = HashMap<Int, Long>()

    init {
        fun channel(id: String, name: Int, level: Int) = NotificationChannel(id, c.getString(name), level).apply { setShowBadge(id != "lauf") }
        nm.createNotificationChannels(listOf(channel("lauf", R.string.channel_running, NotificationManager.IMPORTANCE_LOW), channel("sperre", R.string.channel_blocked, NotificationManager.IMPORTANCE_DEFAULT), channel("neu", R.string.channel_new, NotificationManager.IMPORTANCE_DEFAULT)))
    }

    fun open(): PendingIntent = PendingIntent.getActivity(base, 0, Intent(base, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private fun service(action: String) = PendingIntent.getService(base, 1, Intent(base, Waechter::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
    private fun act(action: String, pkg: String, domain: String, code: Int) = PendingIntent.getBroadcast(base, code, Intent(base, Actions::class.java).setAction(action).putExtra("pkg", pkg).putExtra("domain", domain), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun button(text: Int, p: PendingIntent) = Notification.Action.Builder(null, c.getString(text), p).build()

    fun running(s: Waechter.State?): Notification = Notification.Builder(base, "lauf").setSmallIcon(R.drawable.ic_shield).setOngoing(true).setShowWhen(false)
        .setContentTitle(c.getString(R.string.protected_title))
        .setContentText(if (s != null && s.home && !s.outside.atHome) c.getString(R.string.home_ready, base.core.vpnName().orEmpty()) else c.getString(if (s == null) R.string.starting else if (s.outside.atHome && base.core.prefs.homeOn) R.string.at_home else if (s.full) R.string.mode_full else R.string.mode_save))
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).setContentIntent(open())
        .addAction(button(R.string.pause_15, service(Waechter.PAUSE))).addAction(button(R.string.turn_off, service(Waechter.STOP))).build()

    fun paused(until: Long) = nm.notify(PAUSED, Notification.Builder(base, "lauf").setSmallIcon(R.drawable.ic_shield).setOngoing(true)
        .setContentTitle(c.getString(R.string.paused)).setContentText(c.getString(R.string.paused_until, DateFormat.getTimeInstance(DateFormat.SHORT, c.resources.configuration.locales[0]).format(Date(until))))
        .setContentIntent(open()).addAction(button(R.string.resume, act(Actions.RESUME, "", "", 7))).build())
    fun clearPause() { nm.cancel(PAUSED); nm.cancel(ENDED) }

    /** Ungewollt aus darf nie still passieren. */
    fun ended() = nm.notify(ENDED, Notification.Builder(base, "sperre").setSmallIcon(R.drawable.ic_shield).setAutoCancel(true)
        .setContentTitle(c.getString(R.string.ended)).setContentText(c.getString(R.string.ended_text)).setStyle(Notification.BigTextStyle().bigText(c.getString(R.string.ended_text)))
        .setContentIntent(PendingIntent.getActivity(base, 2, Intent(base, MainActivity::class.java).putExtra("start", true), PendingIntent.FLAG_IMMUTABLE)).build())

    /** Höchstens alle paar Sekunden je App, sonst flackert die Leiste. */
    fun blocked(a: AppInfo, domain: String) {
        val now = System.currentTimeMillis()
        synchronized(last) { if (now - (last[a.uid] ?: 0) < 5000) return; last[a.uid] = now }
        nm.notify(a.pkg, BLOCKED, Notification.Builder(base, "sperre").setSmallIcon(R.drawable.ic_shield).setOnlyAlertOnce(true).setAutoCancel(true)
            .setContentTitle(c.getString(R.string.blocked_for, a.label)).setContentText(domain).setContentIntent(page(a.pkg))
            .addAction(button(R.string.allow_domain, act(Actions.ALLOW, a.pkg, domain, a.pkg.hashCode())))
            .addAction(button(R.string.allow_15, act(Actions.ALLOW_SHORT, a.pkg, domain, a.pkg.hashCode()))).build())
    }

    fun newApp(a: AppInfo) = nm.notify(a.pkg, NEW, Notification.Builder(base, "neu").setSmallIcon(R.drawable.ic_shield).setAutoCancel(true)
        .setContentTitle(c.getString(R.string.new_app, a.label)).setContentText(c.getString(R.string.new_app_text)).setContentIntent(page(a.pkg))
        .addAction(button(R.string.allow, act(Actions.APP_ALLOW, a.pkg, "", a.pkg.hashCode())))
        .addAction(button(R.string.watch, act(Actions.APP_WATCH, a.pkg, "", a.pkg.hashCode())))
        .addAction(button(R.string.keep_blocked, act(Actions.APP_KEEP, a.pkg, "", a.pkg.hashCode()))).build())

    private fun page(pkg: String) = PendingIntent.getActivity(base, pkg.hashCode(), AppActivity.intent(base, pkg), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object { const val RUNNING = 1; const val PAUSED = 2; const val BLOCKED = 3; const val NEW = 4; const val ENDED = 5 }
}

/** Knöpfe in den Mitteilungen. */
class Actions : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val pkg = i.getStringExtra("pkg").orEmpty()
        val domain = i.getStringExtra("domain").orEmpty()
        val core = c.core
        val nm = c.getSystemService(NotificationManager::class.java)
        when (i.action) {
            RESUME -> { if (VpnService.prepare(c) == null) Waechter.start(c); return }
            ALLOW -> core.store.setRule(pkg, domain, true)
            ALLOW_SHORT -> core.apps.find(pkg)?.let { Waechter.engine?.allowFor(it.uid, domain, Waechter.PAUSE_MS) }
            APP_ALLOW -> core.store.setApp(pkg, AppSetting.DEFAULT)
            APP_WATCH -> core.store.setApp(pkg, core.store.app(pkg).copy(blockWifi = true, blockMobile = true, notify = true))
        }
        nm.cancel(pkg, if (i.action == ALLOW || i.action == ALLOW_SHORT) Notes.BLOCKED else Notes.NEW)
    }
    companion object {
        const val RESUME = "io.github.cs1o.kaiki.RESUME"
        const val ALLOW = "io.github.cs1o.kaiki.ALLOW"
        const val ALLOW_SHORT = "io.github.cs1o.kaiki.ALLOW_SHORT"
        const val APP_ALLOW = "io.github.cs1o.kaiki.APP_ALLOW"
        const val APP_WATCH = "io.github.cs1o.kaiki.APP_WATCH"
        const val APP_KEEP = "io.github.cs1o.kaiki.APP_KEEP"
    }
}

/** Nach dem Einschalten des Handys oder einem Update der App. */
class Boot : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // Der Wecker für die Listen richtet sich nach der Uhrzeit und muss nach einer Zeitumstellung neu gestellt werden
        if (i.action == Intent.ACTION_TIME_CHANGED || i.action == Intent.ACTION_TIMEZONE_CHANGED) return io.github.cs1o.kaiki.data.Updates.schedule(c)
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val p = c.core.prefs
        // Eine Pause endet spätestens mit dem Neustart
        if ((p.on || p.pausedUntil > 0) && VpnService.prepare(c) == null) Waechter.start(c)
    }
}
