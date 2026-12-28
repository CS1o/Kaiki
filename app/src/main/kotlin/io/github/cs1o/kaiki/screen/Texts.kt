package io.github.cs1o.kaiki.screen

import android.content.Context
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.AppInfo
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.data.Entry
import io.github.cs1o.kaiki.data.NetRight
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.Reason
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/** Übersetzt Gründe und Zustände in verständliche Sätze. */
object Texts {
    fun reason(c: Context, e: Entry): String = when (e.reason) {
        Reason.ALLOWED -> c.getString(R.string.why_allowed)
        Reason.APP_BLOCKED -> c.getString(R.string.why_app)
        Reason.APP_WIFI -> c.getString(R.string.why_wifi)
        Reason.APP_MOBILE -> c.getString(R.string.why_mobile)
        Reason.RULE_APP -> c.getString(if (e.ok) R.string.why_rule_app_ok else R.string.why_rule_app, e.detail)
        Reason.RULE_GLOBAL -> c.getString(if (e.ok) R.string.why_rule_ok else R.string.why_rule, e.detail)
        Reason.LIST -> c.getString(R.string.why_list, e.detail)
        Reason.ALIAS -> c.getString(R.string.why_alias, e.detail)
        Reason.TEMPORARY -> c.getString(R.string.why_temporary)
        Reason.HOME -> c.getString(R.string.why_home)
        Reason.HOME_DENIED -> c.getString(R.string.why_home_denied)
        Reason.HOME_DOWN -> if (e.detail.isEmpty()) c.getString(R.string.why_home_down) else c.getString(R.string.why_only, e.detail)
        Reason.NO_DNS -> c.getString(R.string.why_no_dns)
        Reason.BYPASS -> c.getString(R.string.why_bypass)
        Reason.UNKNOWN_APP -> c.getString(R.string.why_unknown)
        Reason.ADDRESS -> c.getString(R.string.why_app)
    }

    /** Zeile unter dem Namen einer App: was sie darf und über welche Verbindung sie nach Hause kommt. */
    fun app(c: Context, a: AppInfo): String = when (a.net) {
        NetRight.NEVER -> c.getString(R.string.no_net)
        NetRight.REVOKED -> c.getString(R.string.net_revoked)
        NetRight.YES -> setting(c, a.pkg, c.core.store.app(a.pkg))
    }

    private fun setting(c: Context, pkg: String, s: AppSetting): String {
        if (s.direct) return c.getString(R.string.direct)
        val parts = ArrayList<String>()
        parts += c.getString(if (s.blocked) R.string.blocked else if (s.blockWifi) R.string.blocked_wifi else if (s.blockMobile) R.string.blocked_mobile else R.string.allowed)
        val active = c.core.vpns.active?.id
        for ((access, text) in listOf(HomeAccess.HOME to R.string.home_via, HomeAccess.ALL to R.string.all_via)) {
            val names = c.core.vpns.all.filter { it.access(pkg) == access }.joinToString { if (it.id == active) it.name else c.getString(R.string.vpn_is_off, it.name) }
            if (names.isNotEmpty()) parts += c.getString(text, names)
        }
        if (!s.lists) parts += c.getString(R.string.no_filter)
        if (s.domains.isNotEmpty()) parts += c.resources.getQuantityString(R.plurals.rules, s.domains.size, s.domains.size)
        return parts.joinToString(" · ")
    }

    /** Heute nur die Uhrzeit, sonst mit Tag. */
    fun time(c: Context, t: Long, seconds: Boolean = true): String {
        val l = c.resources.configuration.locales[0]
        val d = day(t)
        val clock = DateFormat.getTimeInstance(if (seconds) DateFormat.MEDIUM else DateFormat.SHORT, l).format(Date(t))
        val today = LocalDate.now()
        return when (d) {
            today -> clock
            today.minusDays(1) -> c.getString(R.string.yesterday_at, clock)
            today.plusDays(1) -> c.getString(R.string.tomorrow_at, clock)
            else -> DateFormat.getDateInstance(DateFormat.SHORT, l).format(Date(t)) + ", " + clock
        }
    }
    fun clock(c: Context, t: Long): String = DateFormat.getTimeInstance(DateFormat.MEDIUM, c.resources.configuration.locales[0]).format(Date(t))
    fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()

    /** Zum Beispiel „Heute, Freitag, 25. Dezember“. */
    fun date(c: Context, d: LocalDate): String {
        val l = c.resources.configuration.locales[0]
        val today = LocalDate.now()
        val long = d.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(l, if (d.year == today.year) "EEEEdMMMM" else "EEEEdMMMMy"), l))
        return when (d) { today -> c.getString(R.string.today_date, long); today.minusDays(1) -> c.getString(R.string.yesterday_date, long); else -> long }
    }
    fun week(c: Context, first: LocalDate): String {
        val l = c.resources.configuration.locales[0]
        fun s(d: LocalDate) = d.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(l, "dMMM"), l))
        val range = "${s(first)} – ${s(first.plusDays(6))}"
        val now = LocalDate.now()
        return if (now >= first && now < first.plusDays(7)) c.getString(R.string.this_week, range) else range
    }
    fun ago(c: Context, ms: Long): String = when {
        ms < 60_000 -> c.getString(R.string.ago_seconds, ms / 1000)
        ms < 3600_000 -> c.getString(R.string.ago_minutes, ms / 60_000)
        else -> c.getString(R.string.ago_hours, ms / 3600_000)
    }
    /** Empfangen und gesendet in einer Zeile. */
    fun flow(c: Context, t: io.github.cs1o.kaiki.data.Traffic) = "↓ ${bytes(t.down)}   ↑ ${bytes(t.up)}"
    fun month(c: Context, first: LocalDate): String {
        val l = c.resources.configuration.locales[0]
        return first.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(l, "LLLLy"), l))
    }
    fun bytes(n: Long): String = if (n < 1_000_000) "${n / 1000} kB" else if (n < 1_000_000_000) "%.1f MB".format(n / 1e6) else "%.2f GB".format(n / 1e9)
}
