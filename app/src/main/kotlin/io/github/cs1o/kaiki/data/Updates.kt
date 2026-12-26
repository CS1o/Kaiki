package io.github.cs1o.kaiki.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.vpn.Waechter
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Aktualisiert die Listen zu festen Zeiten: um 0 Uhr oder alle 4, 8 oder 12 Stunden, gezählt ab 0 Uhr.
 * Dafür weckt ein einziger Wecker das Handy kurz auf. Geladen wird nur, was sich geändert hat.
 *
 * Solange der Schutz läuft, lädt er selbst, denn er kennt das echte Netz. Androids Aufgabenplaner taugt dafür nicht:
 * Er ordnet dem Betreiber eines VPNs das eigene VPN als Netz zu und startet die Aufgabe dann nie.
 */
object Updates {
    /** Stunden zwischen zwei Prüfungen, 0 heißt aus. */
    val CHOICES = listOf(0, 24, 12, 8, 4)

    fun next(now: ZonedDateTime, every: Int): ZonedDateTime {
        val day = now.truncatedTo(ChronoUnit.DAYS)
        for (h in every until 24 step every) { val t = day.withHour(h); if (t > now) return t }
        return day.plusDays(1)
    }
    private fun previous(now: ZonedDateTime, every: Int) = now.truncatedTo(ChronoUnit.DAYS).withHour(now.hour / every * every)

    fun schedule(c: Context) {
        val p = c.core.prefs
        val js = c.getSystemService(JobScheduler::class.java)
        val am = c.getSystemService(AlarmManager::class.java)
        js.cancel(OLD_JOB)
        val every = p.updateEvery
        if (every == 0) { js.cancel(JOB); am.cancel(alarm(c)); return }
        val now = ZonedDateTime.now()
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next(now, every).toInstant().toEpochMilli(), alarm(c))
        // War das Handy zur letzten Zeit aus, wird nachgeholt
        if (p.lastUpdate == 0L) p.lastUpdate = System.currentTimeMillis()
        else if (due(c)) run(c)
    }

    /** Ist seit der letzten festen Zeit noch nichts geprüft worden? */
    fun due(c: Context): Boolean {
        val p = c.core.prefs
        return p.updateEvery > 0 && p.lastUpdate < previous(ZonedDateTime.now(), p.updateEvery).toInstant().toEpochMilli()
    }

    fun run(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java)
        if (Waechter.updateLists()) return js.cancel(JOB)
        if (js.getPendingJob(JOB) == null) js.schedule(JobInfo.Builder(JOB, ComponentName(c, ListJob::class.java))
            .setRequiredNetworkType(if (c.core.prefs.updateWifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY).setExpedited(true).build())
    }

    /** Lädt alle eingeschalteten Listen und meldet, ob das Netz mitgespielt hat. */
    fun load(c: Context): Boolean {
        val core = c.core
        core.lists.loadAll(false)
        // Schlug alles fehl, lag es am Netz. Eine einzelne tote Adresse zählt nicht, sonst liefe es ohne Ende
        val on = core.store.lists.filter { it.on }
        val ok = on.isEmpty() || on.any { it.error.isEmpty() }
        if (ok) core.prefs.lastUpdate = System.currentTimeMillis()
        return ok
    }

    /** Neuer Versuch nach einem Fehlschlag. */
    fun later(c: Context) = c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 30 * 60_000L, alarm(c))

    private fun alarm(c: Context) = PendingIntent.getBroadcast(c, 8, Intent(c, ListAlarm::class.java), PendingIntent.FLAG_IMMUTABLE)
    private const val OLD_JOB = 1
    private const val JOB = 2
}

class ListAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = Updates.schedule(c)
}

/** Für den Fall, dass der Schutz gerade aus ist: wartet, bis das gewünschte Netz da ist, und lädt dann. */
class ListJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        // Vielleicht hat es der Schutz inzwischen erledigt
        core.background.execute { jobFinished(p, Updates.due(this) && !Updates.load(this)) }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}
