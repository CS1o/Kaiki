package io.github.cs1o.kaiki

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.cs1o.kaiki.data.HomePrint
import io.github.cs1o.kaiki.data.NetRight
import io.github.cs1o.kaiki.data.Vpns
import io.github.cs1o.kaiki.net.Filters
import io.github.cs1o.kaiki.screen.Texts
import io.github.cs1o.kaiki.screen.VpnActivity
import io.github.cs1o.kaiki.data.AppSetting
import io.github.cs1o.kaiki.data.Backup
import io.github.cs1o.kaiki.data.ListAlarm
import io.github.cs1o.kaiki.data.Mode
import io.github.cs1o.kaiki.data.Updates
import io.github.cs1o.kaiki.net.Aead
import io.github.cs1o.kaiki.net.Dns
import io.github.cs1o.kaiki.net.DnsPlan
import io.github.cs1o.kaiki.net.DnsServer
import io.github.cs1o.kaiki.net.HomeAccess
import io.github.cs1o.kaiki.net.Makers
import io.github.cs1o.kaiki.net.NetHost
import io.github.cs1o.kaiki.net.Reason
import io.github.cs1o.kaiki.net.Servers
import io.github.cs1o.kaiki.net.Upstream
import io.github.cs1o.kaiki.net.Way
import io.github.cs1o.kaiki.net.X25519
import io.github.cs1o.kaiki.screen.AppActivity
import io.github.cs1o.kaiki.screen.FilterActivity
import io.github.cs1o.kaiki.screen.HomeActivity
import io.github.cs1o.kaiki.screen.MainActivity
import io.github.cs1o.kaiki.screen.PickActivity
import io.github.cs1o.kaiki.screen.RulesActivity
import io.github.cs1o.kaiki.screen.SettingsActivity
import io.github.cs1o.kaiki.vpn.Waechter
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Bedient die App wie ein Mensch, prüft den Netzverkehr einer fremden App (der Android-Kommandozeile),
 * macht Bilder und schreibt ein Protokoll. Läuft nur im Emulator.
 * Ergebnisse: app/build/outputs/connected_android_test_additional_output
 */
class DurchlaufTest {
    private val ins: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui: UiAutomation = ins.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val app = ins.targetContext
    private val core get() = app.core
    private val out: File = (InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { File(it) } ?: app.externalMediaDirs.first()).apply { mkdirs() }
    private val log = File(out, "protokoll.txt")
    private var shots = 0
    private val h by lazy { ui.takeScreenshot().height }
    private val w get() = app.resources.displayMetrics.widthPixels
    private var home: Zuhause? = null

    @Test
    fun durchlauf() {
        Assume.assumeTrue("Nur im Emulator", Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") || Build.FINGERPRINT.contains("generic"))
        log.writeText("Gerät ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${w}x$h\n")
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> note("ABSTURZ in ${t.name}\n" + e.stackTraceToString()); old?.uncaughtException(t, e) }
        shell("svc wifi enable")
        shell("cmd statusbar collapse")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        val steps: List<Pair<String, () -> Unit>> = listOf(
            "start" to ::start, "tempo" to ::speed, "dns" to ::dns, "server" to ::servers, "ersatz" to ::fallback, "listen" to ::lists, "quellen" to ::sources, "zeitplan" to ::updates, "uebersicht" to ::overview, "apps" to ::appsTab, "sperren" to ::blocking, "voll" to ::full, "zuhause" to ::homeNet, "amnezia" to ::amnezia, "verbindungen" to ::connections, "killswitch" to ::killswitch, "leck" to ::leaks, "heimerkennung" to ::atHome,
            "netzwechsel" to ::network, "direkt" to ::direct, "offen" to ::reachable, "androidsperre" to ::lockdown, "kacheln" to ::tiles, "sicherung" to ::backup, "zurueck" to ::goBack, "sprache" to ::language, "sprachen" to ::languages, "daten" to ::data, "fernseher" to ::television, "logo" to ::logo, "bilder" to ::screens, "schaufenster" to ::showcase, "ruhe" to ::idle, "affe" to ::monkey,
        )
        var bad = 0
        for ((name, run) in steps) {
            if (ONLY.isNotEmpty() && name !in ONLY) continue
            val t = SystemClock.uptimeMillis()
            try { if (name != "bilder") { core.store.setApp(SHELL, AppSetting.DEFAULT); if (home != null) give(HomeAccess.HOME) }; core.prefs.mode = Mode.AUTO; pause(400); run(); note("OK      $name (${SystemClock.uptimeMillis() - t} ms)") }
            catch (e: Throwable) {
                bad++
                note("FEHLER  $name: " + e.stackTraceToString().lines().take(12).joinToString("\n    "))
                shot("FEHLER_$name")
                shell("cmd statusbar collapse")
            }
        }
        home?.close()
        Waechter.stop(app)
        note("Fertig, $bad Schritte mit Fehler")
        check(bad == 0) { "$bad Schritte mit Fehler, siehe protokoll.txt" }
    }

    // --- Schritte ---------------------------------------------------------------------------

    private fun start() {
        // Reste früherer Läufe wegräumen
        if (Waechter.on) { Waechter.stop(app); await("Alter Schutz ist aus", 5000) { !Waechter.on } }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        core.store.restore(org.json.JSONObject())
        core.journal.clear()
        shell("cmd locale set-app-locales ${app.packageName} --user 0 --locales de-DE")
        shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        open(Intent(app, MainActivity::class.java))
        shot("aus")
        // Ohne erteiltes VPN-Recht darf ein Start nicht abstürzen
        if (android.net.VpnService.prepare(app) != null) { Waechter.start(app); pause(800); expect(!Waechter.on, "Ohne VPN-Recht bleibt er aus") }
        tap("Einschalten")
        pause(1500)
        shot("android_fragt")
        find("OK")?.let { tap("OK") }
        await("Schutz läuft", 8000) { Waechter.on && Waechter.engine != null }
        await("Listen geladen", 90_000) { core.lists.missing().isEmpty() }
        pause(1500)
        shot("an")
        note("Shell-App bekannt: ${core.apps.find(SHELL)?.uid}")
        note("Zustand: voll=${Waechter.state?.full} privatesDNS=${Waechter.state?.privateDns} gesperrt=${Waechter.state?.locked}")
        note(shell("dumpsys connectivity").lines().filter { "198.18.53" in it }.take(3).joinToString("\n") { it.take(900) })
    }

    private fun speed() {
        val key = ByteArray(32) { it.toByte() }
        val b = ByteArray(65536)
        val o = ByteArray(65536)
        val a = Aead(key)
        val c = Aead(key)
        var n = 0L
        fun round(times: Int): Pair<Long, Long> {
            var x = 0L; var y = 0L
            repeat(times) { val t = System.nanoTime(); a.seal(n, b, 16, 1360, null, o, 16); val u = System.nanoTime(); c.open(n++, o, 16, 1376, null, b, 16); x += u - t; y += System.nanoTime() - u }
            return x / times to y / times
        }
        round(5000)
        val (x, y) = round(20000)
        note("Je Paket mit 1360 Byte: verschlüsseln $x ns, entschlüsseln $y ns")
        val t = System.nanoTime(); repeat(20) { X25519.newSecret().let { X25519.publicKey(it) } }
        note("Schlüsselrechnung (alle 2 Minuten vier davon): ${(System.nanoTime() - t) / 20_000} µs, Zufall mit eingerechnet")
    }

    private fun dns() {
        val a = lookup("example.com")
        if (a.isEmpty()) note(lastPing)
        expect(!closed(a), "example.com wird aufgelöst: $a")
        val b = lookup("analytics.adjust.com")
        expect(closed(b), "analytics.adjust.com ist gesperrt: '$b'")
        note("DNS über ${Waechter.engine?.upstream?.via}, ${Waechter.engine?.upstream?.lastMillis} ms")
        core.journal.flush()
        val l = core.journal.entries(2000)
        note("Protokoll der Shell: " + l.take(8).joinToString { "${it.name} ${it.ok} ${it.reason}" })
        expect(l.any { it.name == "example.com" && it.ok }, "Anfrage ist der richtigen App zugeordnet")
        expect(l.any { it.name == "analytics.adjust.com" && !it.ok && (it.reason == Reason.LIST || it.reason == Reason.ALIAS) }, "Sperre steht im Protokoll")
        core.store.setRule(null, "analytics.adjust.com", true)
        pause(500)
        expect(!closed(lookup("analytics.adjust.com")), "Freigabe für alle wirkt sofort")
        core.store.setRule(null, "analytics.adjust.com", null)
        core.store.setRule(null, "example.org", false)
        pause(500)
        expect(closed(lookup("example.org")), "Eigene Sperre für alle wirkt")
        core.store.setRule(null, "example.org", null)
        pause(400)
        val t = SystemClock.elapsedRealtime()
        for (n in NAMES) lookup(n)
        note("${NAMES.size} neue Namen nacheinander: ${SystemClock.elapsedRealtime() - t} ms")
    }

    /** Fragt jeden Server der Auswahl auf jedem Weg, den die App für ihn anbietet. */
    private fun servers() {
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val timer = java.util.concurrent.Executors.newScheduledThreadPool(1)
        val net = object : NetHost {
            override fun socket() = java.net.Socket()
            override fun resolve(name: String) = java.net.InetAddress.getAllByName(name).toList()
        }
        val bad = ArrayList<String>()
        val wrong = ArrayList<String>()
        for (s in Servers.PRESETS) for (w in s.ways.filter { it != Way.AUTO }) {
            val up = Upstream(DnsPlan(s, w), net, pool, timer)
            fun ask(name: String): Pair<List<String>?, Long> {
                val t = SystemClock.elapsedRealtime()
                val f = java.util.concurrent.CompletableFuture<ByteArray?>()
                up.query(Dns.query(name, Dns.A)) { f.complete(it) }
                val r = try { f.get(20, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) { null }
                return r?.let { m -> Dns.answer(m)?.addresses.orEmpty().map { java.net.InetAddress.getByAddress(it).hostAddress!! } } to SystemClock.elapsedRealtime() - t
            }
            val (a, t) = ask("example.com")
            val (_, t2) = ask("www.debian.org")
            val ads = ADS.map { ask(it).first }
            // Manche Server antworten bei Gesperrtem mit der Adresse einer Hinweisseite, dann sind alle gleich
            val same = ads.filterNotNull().filter { it.isNotEmpty() }.distinct().size == 1
            val stopped = ads.count { it != null && (it.isEmpty() || it[0] == "0.0.0.0" || same) }
            note("   ${if (a.isNullOrEmpty()) "AUS " else "geht"}  ${s.name} $w ${up.via}: ${a?.size} Adressen, $t ms, danach $t2 ms, Werbung gesperrt $stopped von ${ADS.size}, soll ${s.filters}")
            if (a.isNullOrEmpty()) bad += "${s.name} $w"
            else if (if (s.filters in listOf(Filters.ADS, Filters.STRICT, Filters.FAMILY_ADS)) stopped < 2 else stopped > 1) { wrong += "${s.name} $w"; note("         " + ads) }
        }
        pool.shutdownNow(); timer.shutdownNow()
        note("Ohne Antwort: $bad")
        expect(bad.isEmpty(), "Alle Server der Auswahl antworten")
        expect(wrong.isEmpty(), "Alle Server filtern, was ihre Gruppe verspricht: $wrong")
        // Speedtest mit dem Finger
        core.prefs.nextId = ""
        core.speed.clear()
        open(SettingsActivity.page(app, "dns")); shot("dns_seite")
        expect(find("Speedtest") == null, "Kein dritter Speedtest auf der DNS-Seite")
        open(SettingsActivity.page(app, "server")); shot("server_vorher")
        fun titles() = nodes().mapNotNull { it.text?.toString() }.filter { t -> Servers.PRESETS.any { it.name == t && it.filters == Filters.NONE } }
        expect(titles().let { it.size > 3 && it == it.sortedBy { n -> n.lowercase() } }, "Ohne Messung nach Alphabet: ${titles()}")
        expect(find("Messwerte löschen") == null, "Ohne Messwerte kein Löschen")
        // Angaben zu den Anbietern
        expect(Servers.PRESETS.all { Makers.of(it) != null }, "Zu jedem Server gibt es Angaben")
        for (u in Servers.PRESETS.map { Makers.of(it)!!.policy }.toSet()) {
            val code = try { (java.net.URL(u).openConnection() as java.net.HttpURLConnection).run { connectTimeout = 8000; readTimeout = 8000; setRequestProperty("User-Agent", "Mozilla/5.0"); responseCode } } catch (e: Exception) { e.toString() }
            note("   $u: $code")
        }
        for (n in listOf("Cloudflare", "DNS4EU Unfiltered")) { tap(n); pause(700); shot("angaben_$n"); if (n != "Cloudflare") expect(nodes().any { it.text?.contains("Manche der Server stehen aber in Mitgliedsländern") == true }, "DNS4EU: Server auch in Eyes-Ländern"); shell("input keyevent KEYCODE_BACK"); pause(500) }
        tap("Informationen zu …"); pause(700); shot("angaben_hilfe"); tap("OK"); pause(500)
        expect(nodes().any { it.text?.toString() == "Sitz USA · 5 Eyes · CLOUD Act · Logs 25 Std." }, "Cloudflare: Sitz, Eyes und Logs in einer Zeile")
        scrollTo("Quad9"); expect(nodes().any { it.text?.contains("Sitz Schweiz · No-Log") == true }, "Quad9: Sitz Schweiz, No-Log")
        tap("Quad9"); pause(700); shot("angaben_quad9"); shell("input keyevent KEYCODE_BACK"); pause(500)
        scrollTo("BlahDNS (DE)"); tap("BlahDNS (DE)"); pause(700); shot("angaben_blahdns"); shell("input keyevent KEYCODE_BACK"); pause(500)
        scrollTo("HaGeZi juuri (Helsinki)"); tap("HaGeZi juuri (Helsinki)"); pause(700); shot("angaben_juuri")
        expect(nodes().any { it.text?.contains("In welchem Land der Anbieter sitzt") == true }, "Unbekanntes bleibt als unbekannt gekennzeichnet"); shell("input keyevent KEYCODE_BACK"); pause(500)
        open(SettingsActivity.page(app, "server"))
        tap("Speedtest")
        await("Messung läuft", 3000) { core.speed.running }
        pause(1500); shot("messung_laeuft")
        await("Messung fertig", 60_000) { !core.speed.running }
        pause(900); shot("messung_fertig")
        note("Messwerte: " + core.speed.results.entries.sortedBy { it.value.millis ?: 9999 }.joinToString { "${it.key} ${it.value.millis} ms ${it.value.via}" })
        expect(core.speed.results.size == Servers.PRESETS.size && core.speed.results.values.all { it.millis != null }, "Jeder Server hat einen Messwert")
        expect(nodes().any { it.text?.startsWith("Am schnellsten: ") == true }, "Der schnellste steht oben")
        val line = nodes().first { it.text?.startsWith("Am schnellsten: ") == true }.text.toString()
        expect(core.speed.best().all { id -> Servers.PRESETS.first { it.id == id }.name in line }, "Bei Gleichstand stehen alle da: $line")
        tap("Messwerte löschen"); pause(700); shot("messung_geloescht")
        expect(core.speed.results.isEmpty() && titles() == titles().sortedBy { it.lowercase() } && find("Messwerte löschen") == null, "Messwerte weg, wieder nach Alphabet")
        expect(nodes().any { it.contentDescription?.toString() == "Weltweit" } && nodes().any { it.contentDescription?.toString() == "Europäische Union" }, "Weltkugel und Flaggen sind da")
    }

    private fun fallback() {
        // Einstellungen aus Version 1.0
        core.prefs.import(mapOf("dns" to 2))
        expect(core.server().id == "cloudflare" && core.backup() == null, "Alte Einstellung wird übernommen: ${core.server().name}")
        core.prefs.dnsOwn = "gibt-es-nicht.example.com"
        core.prefs.dnsId = Servers.OWN
        core.prefs.backupId = "adguard"
        core.prefs.backupWay = Way.DOH
        Waechter.serverChanged()
        pause(500)
        val t = SystemClock.elapsedRealtime()
        expect(!closed(lookup("www.freebsd.org")), "Ersatz springt ein nach ${SystemClock.elapsedRealtime() - t} ms")
        expect(Waechter.engine?.upstream?.onBackup == true && Waechter.engine?.upstream?.via == "DoH", "Antwort kam vom Ersatz über ${Waechter.engine?.upstream?.via}")
        open(Intent(app, MainActivity::class.java))
        shot("ersatz_aktiv")
        // Einmal mit dem Finger: Hauptserver und Verbindung wählen
        open(SettingsActivity.page(app, "server"))
        scrollTo("HaGeZi wurzn (Nürnberg)")
        tap("HaGeZi wurzn (Nürnberg)")
        pause(500)
        shot("verbindung_waehlen")
        expect(nodes().count { it.stateDescription?.toString() == "An" && it.isClickable } == 1, "Genau eine Verbindung ist vorgewählt")
        tap("DoH"); pause(400); shot("verbindung_gewaehlt")
        expect(core.prefs.dnsId != "hagezi-wurzn", "Erst der Knopf übernimmt die Wahl")
        tap("Verwenden")
        pause(700)
        expect(core.prefs.dnsId == "hagezi-wurzn" && core.prefs.dnsWay == Way.DOH, "Server und Verbindung gespeichert")
        shot("server_gewaehlt")
        expect(!closed(lookup("www.netbsd.org")) && Waechter.engine?.upstream?.via == "DoH" && Waechter.engine?.upstream?.onBackup == false, "Neuer Server antwortet über DoH")
        core.prefs.backupId = ""; core.prefs.backupWay = Way.AUTO
        // Der Kreis links nimmt den Server sofort und mit „Automatisch“
        open(SettingsActivity.page(app, "server")); scrollTo("Quad9"); tap("Quad9 mit „Automatisch“ verwenden"); pause(700)
        shot("kreis_gewaehlt")
        expect(core.prefs.dnsId == "quad9" && core.prefs.dnsWay == Way.AUTO && find("Verwenden") == null, "Der Kreis wählt direkt Quad9 mit Automatisch")
        expect(!closed(lookup("www.openbsd.org")) && Waechter.engine?.upstream?.via == "DoT", "Zurück auf Quad9 über DoT")
    }

    private fun lists() {
        val before = core.lists.total()
        for (id in listOf("adguard", "stevenblack", "lowe")) core.store.setList(core.store.lists.first { it.id == id }.copy(on = true))
        core.background.execute { core.lists.loadAll(true) }
        await("Klassiker geladen", 60_000) { core.lists.missing().isEmpty() }
        pause(800)
        core.store.lists.filter { it.on }.forEach { note("   ${it.name}: ${it.size} ${it.error}") }
        val total = core.lists.total()
        expect(total > before && total < core.store.lists.filter { it.on }.sumOf { it.size }, "Doppelte zählen einmal: vorher $before, jetzt $total")
        for (id in listOf("adguard", "stevenblack", "lowe")) core.store.setList(core.store.lists.first { it.id == id }.copy(on = false))
        pause(500)
        expect(core.lists.total() == before, "Nach dem Ausschalten wieder $before")
    }

    /** HaGeZi legt seine Listen an mehreren Stellen ab. Alle müssen dasselbe liefern, und fällt die erste aus, springt die nächste ein. */
    private fun sources() {
        val fetch = { u: java.net.URL, h: Map<String, String> -> core.https.get(u, h) }
        val all = io.github.cs1o.kaiki.data.Store.PRESETS.filter { "hagezi" in it.url }
        expect(all.size == 14 && all.all { io.github.cs1o.kaiki.net.Sources.of(it.url).size == 4 }, "Vier Quellen für jede der ${all.size} Listen")
        val bad = ArrayList<String>()
        for (e in all) {
            val sizes = io.github.cs1o.kaiki.net.Sources.of(e.url).map { u ->
                val host = java.net.URL(u).host
                try { fetch(java.net.URL(u), mapOf("Accept-Encoding" to "gzip")).use { r ->
                    if (r.code != 200) "$host HTTP ${r.code}" else {
                        val n = io.github.cs1o.kaiki.net.Lists.parse(if (r["Content-Encoding"] == "gzip") java.util.zip.GZIPInputStream(r.body) else r.body).block.size
                        "$host $n ${r["Content-Type"]} ETag=${r["ETag"].isNotEmpty()}"
                    } } } catch (x: Exception) { "$host $x" }
            }
            note("   ${e.name}: " + sizes.joinToString(" | "))
            sizes.take(3).forEach { if ("ETag" !in it || it.split(' ')[1].toInt() < 3) bad += "${e.name} $it" }
        }
        expect(bad.isEmpty(), "Alle Listen sind bei den drei Ersatzquellen da: $bad")
        // Erste Quelle tot
        val asked = ArrayList<String>()
        val broken = io.github.cs1o.kaiki.data.ListStore(app, core.store) { u, h -> asked += u.host; if (u.host == "hagezi-mirror.dnsbunker.org") throw java.io.IOException("tot"); fetch(u, h) }
        expect(broken.load("pro", true) && core.store.lists.first { it.id == "pro" }.let { it.error.isEmpty() && it.size > 100_000 }, "Fällt die erste Quelle aus, kommt die Liste von der nächsten: $asked")
        val dead = io.github.cs1o.kaiki.data.ListStore(app, core.store) { _, _ -> throw java.io.IOException("tot") }
        expect(!dead.load("pro", true) && core.store.lists.first { it.id == "pro" }.error == "tot" && core.lists.active().any { it.id == "pro" }, "Sind alle weg, bleibt die alte Liste in Betrieb")
        expect(core.lists.load("pro", true), "Und lädt danach wieder normal")
        core.lists.load("pro"); note("   Zweite Prüfung ohne Änderung: ${core.store.lists.first { it.id == "pro" }.error.ifEmpty { "in Ordnung" }}")
        // Wer von 2.0 kommt, hat noch die alte Adresse gespeichert
        val pro = core.store.lists.first { it.id == "pro" }
        core.store.setList(pro.copy(url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro-onlydomains.txt"))
        expect(io.github.cs1o.kaiki.data.Store(app).lists.first { it.id == "pro" }.url.startsWith("https://hagezi-mirror.dnsbunker.org/"), "Nach dem Update gilt die neue Adresse")
        core.store.setList(pro)
        open(SettingsActivity.page(app, "places")); shot("quellen_verbindet"); swipeUp(); shot("quellen_verbindet_unten")
    }

    private fun updates() {
        val z = java.time.ZoneId.of("Europe/Berlin")
        fun t(s: String) = java.time.LocalDateTime.parse(s).atZone(z)
        expect(Updates.next(t("2026-12-25T01:38:00"), 24) == t("2026-12-26T00:00:00"), "Täglich: nächste Mitternacht")
        expect(Updates.next(t("2026-12-25T01:38:00"), 8) == t("2026-12-25T08:00:00") && Updates.next(t("2026-12-25T20:00:00"), 4) == t("2026-12-26T00:00:00"), "Alle 8 und alle 4 Stunden ab 0 Uhr")
        expect(Updates.next(t("2027-03-27T23:30:00"), 4) == t("2027-03-28T00:00:00") && Updates.next(t("2027-03-28T00:30:00"), 4) == t("2027-03-28T04:00:00"), "Auch in der Nacht der Zeitumstellung")
        core.prefs.updateEvery = 4
        Updates.schedule(app)
        note(shell("dumpsys alarm").lines().filter { "kaiki" in it }.take(3).joinToString("\n"))
        expect("ListAlarm" in shell("dumpsys alarm"), "Wecker ist gestellt")
        // War das Handy zur letzten Zeit aus, wird nachgeholt
        val was = System.currentTimeMillis() - 3 * 86_400_000L
        core.prefs.lastUpdate = was
        Updates.schedule(app)
        await("Verpasste Prüfung wird nachgeholt", 40_000) { core.prefs.lastUpdate > was }
        // Der Wecker selbst, so wie ihn Android auslöst
        core.prefs.lastUpdate = was
        app.sendBroadcast(Intent(app, ListAlarm::class.java))
        await("Wecker lädt die Listen", 40_000) { core.prefs.lastUpdate > was }
        // Unterwegs warten, im WLAN nachholen
        shell("svc wifi disable")
        await("Jetzt im Mobilfunk", 20_000) { Waechter.state?.outside?.mobile == true }
        pause(1500)
        core.prefs.lastUpdate = was
        Updates.schedule(app)
        pause(8000)
        expect(core.prefs.lastUpdate == was, "Nur im WLAN: unterwegs wird gewartet")
        shell("svc wifi enable")
        await("Zurück im WLAN wird nachgeholt", 60_000) { core.prefs.lastUpdate > was }
        expect("kaiki:listen" !in shell("dumpsys power").substringAfter("Wake Locks:").substringBefore("Suspend Blockers"), "Handy darf wieder schlafen")
        // Ist der Schutz aus, übernimmt Androids Aufgabenplaner
        Waechter.stop(app)
        await("Schutz ist aus", 5000) { !Waechter.on }
        core.prefs.lastUpdate = was
        Updates.schedule(app)
        await("Auch ohne laufenden Schutz", 60_000) { core.prefs.lastUpdate > was }
        Waechter.start(app)
        await("Schutz ist wieder an", 8000) { Waechter.state != null }
        expect(core.store.lists.filter { it.on }.all { it.error.isEmpty() && System.currentTimeMillis() - it.updated < 60_000 }, "Alle Listen sind frisch geprüft")
        core.prefs.updateEvery = 0; Updates.schedule(app); pause(300)
        // Wartende Wecker stehen im Bericht als „RTC_WAKEUP #n: Alarm{…}“, danach folgt nur noch der Verlauf
        val report = shell("dumpsys alarm").lines()
        report.forEachIndexed { n, l -> if ("ListAlarm" in l) note("   " + report.subList(0, n).lastOrNull { it.startsWith("  ") && it.getOrNull(2) != ' ' }.orEmpty().trim().take(80) + " > " + l.trim().take(120)) }
        val waiting = report.withIndex().filter { Regex("RTC_WAKEUP #\\d+: Alarm\\{.*kaiki").containsMatchIn(it.value) && "ListAlarm" in report.getOrElse(it.index + 1) { "" } }
        expect(waiting.isEmpty(), "Ausgeschaltet: kein Wecker mehr")
        core.prefs.updateEvery = 24; Updates.schedule(app)
    }

    private fun overview() {
        // Alte Einträge, als liefe die App schon länger
        core.journal.flush()
        android.database.sqlite.SQLiteDatabase.openDatabase(app.getDatabasePath("protokoll.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { d ->
            val now = System.currentTimeMillis()
            for ((days, count) in listOf(1 to 700, 2 to 5, 6 to 4, 9 to 3)) for (i in 1..count) d.execSQL("INSERT INTO log(t, uid, name, ok, reason, detail, n) VALUES(?, 2000, ?, ?, ?, ?, 1)", arrayOf<Any>(now - days * 86_400_000L - i * 20_000L, "tag$days-$i.example", i % 3, if (i % 3 == 0) "LIST" else "ALLOWED", if (i % 3 == 0) "HaGeZi Pro" else ""))
        }
        open(Intent(app, MainActivity::class.java))
        pause(1500)
        shot("start")
        tap("davon gesperrt")
        pause(1200)
        shot("protokoll_gesperrt")
        expect(find("Früher")?.isEnabled != true, "24 Stunden: kein Blättern")
        tap("Filter"); pause(700); shot("zeitraum"); tap("Nach Tagen"); pause(900)
        shot("protokoll_heute")
        tap("Früher"); pause(1000)
        shot("protokoll_gestern")
        expect(nodes().any { it.text?.startsWith("Gestern, ") == true }, "Datum steht dabei")
        tap("Alle"); pause(900)
        fun listView(): android.widget.ListView = findList(resumed()!!.window.decorView)!!
        var shown = 0
        var later = 0
        val l = listView()
        main { shown = l.count; l.setSelection(l.count - 1) }
        pause(1500)
        main { later = l.count }
        expect(shown == 300 && later > shown, "Beim Scrollen wird nachgeladen: $shown, dann $later")
        expect(nodes().any { it.text?.startsWith("Gestern, ") == true }, "Datum bleibt sichtbar")
        shot("weit_unten")
        tap("Filter"); pause(600); tap("Nach Wochen"); pause(900); shot("protokoll_woche")
        nodes().firstOrNull { it.text?.startsWith("Diese Woche") == true }?.let { tap(it.text.toString()); pause(800); shot("woche_waehlen"); ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pause(500) }
        tap("Übersicht"); pause(800)
        note("Filterlisten: " + nodes().firstOrNull { it.text?.contains("geblockt") == true }?.text)
        expect(nodes().any { Regex("2 Listen · [0-9.]+ Domains geblockt").matches(it.text ?: "") }, "Übersicht nennt Listen und Domains")
        tap("Filterlisten"); pause(1000)
        shot("filterlisten")
        expect(find("Klassiker") != null || find("HaGeZi") != null, "Zeile führt zu den Filterlisten")
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pause(700)
        tap("Anfragen in 24 Std."); pause(900)
        expect(find("Letzte 24 Stunden") != null, "Kachel führt zum Protokoll")
        // Suche auf- und mit „Zurück“ wieder zuklappen
        lookup("www.ietf.org"); lookup("www.w3.org"); pause(2500)
        tap("Domain oder Regel suchen"); pause(900)
        shell("input text ietf"); pause(1200)
        shot("suche")
        expect(nodes().any { it.text?.toString() == "www.ietf.org" } && nodes().none { it.text?.toString() == "www.w3.org" }, "Suche findet nur Passendes")
        shell("input keyevent KEYCODE_BACK"); pause(900)
        if (find("Suche schließen") != null) { shell("input keyevent KEYCODE_BACK"); pause(900) }
        expect(find("Suche schließen") == null && resumed() is MainActivity && find("Gesperrtes") != null, "Zurück schließt die Suche und nicht die App")
    }

    private fun appsTab() {
        val all = core.apps.sorted
        note("Apps: ${all.count { !it.hidden }} normale, ${all.count { it.hidden }} System, ohne Netzrecht ${all.count { it.net == NetRight.NEVER }}, entzogen ${all.count { it.net == NetRight.REVOKED }}")
        open(Intent(app, MainActivity::class.java).putExtra("tab", 1)); pause(900)
        shot("apps_normal")
        val normal = findList(resumed()!!.window.decorView)!!.count
        tap("System-Apps"); pause(1200)
        shot("apps_system")
        val system = findList(resumed()!!.window.decorView)!!.count
        expect(normal == all.count { !it.hidden } && system == all.count { it.hidden } && find("Normale Apps") != null, "Umschalten zwischen $normal normalen und $system System-Apps")
        tap("Ohne Netz"); pause(1000)
        shot("apps_ohne_netz")
        expect(find("Keine Netzwerk-Berechtigung") != null, "Apps ohne Netzwerk-Berechtigung sind gekennzeichnet")
        tap("Keine Netzwerk-Berechtigung"); pause(1200)
        shot("app_ohne_netz")
        expect(find("Isoliert") == null, "Dort gibt es nichts einzustellen")
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pause(900)
        tap("Normale Apps"); pause(900)
        expect(find("System-Apps") != null, "Und wieder zurück")
        // Netzrecht entziehen, während die Liste schon geladen ist. Das Netzrecht selbst kann nur GrapheneOS entziehen, Kamera verhält sich gleich
        core.apps.permission = android.Manifest.permission.CAMERA
        try {
            shell("pm grant $CHROME android.permission.CAMERA"); core.apps.refresh()
            expect(core.apps.find(CHROME)!!.net == NetRight.YES, "Chrome hat das Recht")
            home()
            // Der Text direkt unter dem Namen Chrome, andere Apps zählen nicht
            fun below() = nodes().mapNotNull { it.text?.toString() }.let { t -> t.getOrNull(t.indexOf("Chrome") + 1) }
            open(Intent(app, MainActivity::class.java).putExtra("tab", 1)); pause(1200)
            expect(below() == "Erlaubt", "Vorher steht bei Chrome: ${below()}")
            home()
            shell("pm revoke $CHROME android.permission.CAMERA")
            app.startActivity(app.packageManager.getLaunchIntentForPackage(app.packageName)!!)
            await("Entzogenes Recht steht in der Liste", 2500) { below() == "Netzwerk-Berechtigung entzogen" }
            shot("recht_entzogen")
            open(AppActivity.intent(app, CHROME)); shot("recht_entzogen_app")
            tap("Netzwerk-Berechtigung entzogen"); pause(2000); shot("recht_android")
            shell("pm grant $CHROME android.permission.CAMERA")
            shell("input keyevent KEYCODE_BACK"); pause(1800)
            expect(resumed() is AppActivity && find("Netzwerk-Berechtigung entzogen") == null, "Nach dem Erlauben verschwindet der Hinweis von selbst")
        } finally { core.apps.permission = android.Manifest.permission.INTERNET; core.apps.refresh() }
    }

    private fun blocking() {
        open(AppActivity.intent(app, SHELL))
        tap("Isoliert")
        pause(600)
        expect(core.store.app(SHELL).blocked, "App ist gesperrt")
        expect(closed(lookup("www.wikipedia.org")), "Gesperrte App bekommt keine Adresse")
        pause(2500)
        scrollTo("www.wikipedia.org")
        shot("gesperrte_app")
        tap("www.wikipedia.org")
        pause(500)
        shot("domain_auswahl")
        tap("Immer erlauben")
        pause(800)
        expect(core.store.app(SHELL).domains["www.wikipedia.org"] == true, "Regel gespeichert")
        expect(!closed(lookup("www.wikipedia.org")), "Freigegebene Domain geht")
        expect(closed(lookup("www.example.net")), "Andere Domain bleibt zu")
        pause(1800)
        shot("domain_frei")
        val others = core.journal.count(0).first
        scrollTo("Alle löschen")
        tap("Alle löschen"); pause(700); shot("alle_loeschen")
        tap("Nur die Anfragen"); pause(1200)
        expect(core.journal.domains(2000).isEmpty() && core.store.app(SHELL).domains["www.wikipedia.org"] == true, "Anfragen der App gelöscht, Regel bleibt ($others vorher, ${core.journal.count(0).first} nachher)")
        shot("anfragen_geloescht")
        // Auch ohne DNS-Anfrage darf nichts durch
        core.store.setApp(SHELL, core.store.app(SHELL).copy(strict = true))
        await("Vollbetrieb wegen strenger Sperre", 5000) { Waechter.state?.full == true }
        pause(1200)
        val code = http(FIX)
        expect("HTTP/" !in code.head, "Feste Adresse ist zu: $code")
        val ok = http("www.wikipedia.org")
        expect("HTTP/" in ok.head, "Freigegebene Seite antwortet im Vollbetrieb: $ok")
        core.store.setApp(SHELL, AppSetting.DEFAULT)
        await("zurück im Sparbetrieb", 5000) { Waechter.state?.full == false }
    }

    private fun full() {
        core.prefs.mode = Mode.FULL
        Waechter.refresh()
        await("Vollbetrieb", 5000) { Waechter.state?.full == true }
        pause(1200)
        val big = BIG.firstOrNull { (h, p) -> http(h, 80, p, 4000).also { note("$h: $it") }.bytes > 100_000 }
        expect(big != null, "Testdatei erreichbar")
        val r = http(big!!.first, 80, big.second, 40_000)
        expect("200 OK" in r.head && r.bytes > 9_000_000, "Großer Download über die eigene Umleitung: $r")
        val p = shell("ping -c 2 -W 3 9.9.9.9").lines().filter { "packets" in it || "time=" in it }
        note("Ping im Vollbetrieb: $p")
        core.prefs.mode = Mode.AUTO
        Waechter.refresh()
        await("Sparbetrieb", 5000) { Waechter.state?.full == false }
        pause(1200)
        note("Zum Vergleich ohne Umleitung: " + http(big.first, 80, big.second, 40_000))
    }

    private fun homeNet() {
        val z = Zuhause()
        home = z
        open(Intent(app, HomeActivity::class.java))
        shot("heim_leer")
        open(Intent(app, HomeActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, z.profile))
        shot("profil_verwenden")
        tap("Verwenden")
        pause(1500)
        shot("heim_apps_waehlen")
        expect(core.vpns.active?.apps.isNullOrEmpty() && nodes().none { it.stateDescription?.toString() == "An" }, "Keine App ist vorausgewählt")
        tap("Apps suchen"); pause(500)
        shell("input text shell"); pause(900)
        shot("app_auswahl_suche")
        // Das Suchfeld enthält dasselbe Wort, nur klein geschrieben
        tap(nodes().first { it.text?.toString() == "Shell" }); pause(500)
        tap("Fertig"); pause(1200)
        expect(core.vpns.active?.apps == mapOf(SHELL to HomeAccess.HOME), "Über die Suche gewählt und gespeichert: ${core.vpns.active?.apps}")
        expect(core.vpns.all.size == 1 && core.vpnName() == "Zuhause", "Verbindung heißt ${core.vpnName()} und ist an")
        await("Tunnel ist eingerichtet", 6000) { Waechter.engine?.wireGuard != null }
        pause(1000)
        val p = shell("ping -c 5 -i 0.3 -W 3 192.168.178.20")
        note(p.lines().filter { "time=" in it || "packets" in it }.joinToString("\n"))
        expect(" 0% packet loss" in p, "Ping nach Hause ohne Verlust")
        expect(lookup("nas.fritz.box") == "192.168.178.20", "Heimname kommt aus dem Heimnetz (${z.asked} Anfragen)")
        val r = http("nas.fritz.box", 8096)
        expect(Zuhause.HELLO in r.head, "Server zu Hause antwortet: $r")
        val before = threads()
        val s = http("192.168.178.20", 8096, "/film", 60_000)
        note("Rechenzeit je Faden für 60 MB: " + threads().mapNotNull { (k, v) -> (v - (before[k] ?: 0)).takeIf { it > 100 }?.let { "$k $it ms" } })
        note("Derselbe Film ohne Tunnel: " + http("127.0.0.1", 8096, "/film", 60_000))
        expect(s.bytes >= 60_000_000, "Film komplett durch den Tunnel: $s")
        pause(1500)
        shot("heim_verbunden")
        note("Status: " + HomeActivity.short(app))
        val old = Waechter.engine!!.wireGuard!!.peers[0].lastHandshake
        note("Letzter Handschlag vor ${SystemClock.elapsedRealtime() - old} ms")
        give(HomeAccess.OFF)
        pause(800)
        val no = http("192.168.178.20", 8096)
        expect(Zuhause.HELLO !in no.head, "App ohne Heimzugang kommt nicht hin: $no")
        expect(!closed(lookup("example.com")), "Internet geht daneben normal")
        // Isoliert und Heimnetz zusammen: nur noch nach Hause
        core.store.setApp(SHELL, AppSetting(blockWifi = true, blockMobile = true)); give(HomeAccess.HOME)
        pause(800)
        expect(Zuhause.HELLO in http("nas.fritz.box", 8096).head, "Isolierte App erreicht weiter das Heimnetz, auch per Namen")
        // Schon bekannte Namen kennt Android selbst noch bis zu eine Minute, deshalb ein neuer
        val fresh = lookup("www.python.org")
        expect(closed(fresh), "Isolierte App kommt sonst nirgends hin: $fresh")
        core.store.setApp(SHELL, AppSetting.DEFAULT)
        pause(800)
        // Im Vollbetrieb muss das Heimnetz genauso gehen
        core.prefs.mode = Mode.FULL; Waechter.refresh()
        await("Vollbetrieb", 5000) { Waechter.state?.full == true }
        pause(1200)
        expect(Zuhause.HELLO in http("nas.fritz.box", 8096).head, "Heimnetz geht auch im Vollbetrieb")
        core.prefs.mode = Mode.AUTO; Waechter.refresh()
        await("Sparbetrieb", 5000) { Waechter.state?.full == false }
    }

    /** Zwei Verbindungen, von denen immer nur eine an ist. */
    private fun connections() {
        val z = home!!
        val first = core.vpns.active!!
        // Die zweite zeigt auf einen Server, den es nicht gibt
        open(Intent(app, HomeActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, z.profile.replace(Regex("Endpoint *= *.*"), "Endpoint = 127.0.0.1:9")))
        tap("Verwenden"); pause(1200)
        expect(core.vpns.all.size == 2 && core.vpns.active?.id == first.id, "Zweite gespeichert, die erste bleibt an")
        val second = core.vpns.all.first { it.id != first.id }
        core.vpns.change(second.id) { it.copy(name = "zuhause") }
        expect(core.vpns.find(second.id)!!.name == "zuhause 2", "Doppelte Namen bekommen eine Nummer")
        open(VpnActivity.intent(app, second.id)); shot("vpn_einzeln_aus")
        tap("Name"); pause(700)
        shell("input keyevent KEYCODE_MOVE_END"); repeat(9) { shell("input keyevent KEYCODE_DEL") }
        shell("input text Eltern"); pause(500); shot("vpn_umbenennen"); tap("OK"); pause(1200)
        expect(core.vpns.find(second.id)!!.name == "Eltern" && find("Eltern") != null, "Umbenannt in ${core.vpns.find(second.id)!!.name}")
        open(Intent(app, HomeActivity::class.java)); shot("vpn_liste")
        fun switch(name: String) { val n = nodes().first { it.contentDescription?.toString() == name }; tap(n); pause(1500) }
        switch("Eltern")
        shot("vpn_gewechselt")
        expect(core.vpns.active?.id == second.id && nodes().count { it.stateDescription?.toString() == "An" } == 1, "Eltern ist an, sonst keine")
        expect(Zuhause.HELLO !in http("192.168.178.20", 8096, max = 5000).head, "Über Eltern ist das erste Heimnetz nicht erreichbar")
        fun line() = Texts.app(app, core.apps.find(SHELL)!!)
        expect(line() == "Erlaubt · Heimnetz über Zuhause (aus)", "Eltern hat eigene Apps, Shell gehört nicht dazu: ${line()}")
        give(HomeAccess.ALL, second.id)
        expect(line() == "Erlaubt · Heimnetz über Zuhause (aus) · Nur über Eltern", "Je Verbindung ein eigener Zugriff: ${line()}")
        open(AppActivity.intent(app, SHELL)); scrollTo("Eltern · An"); shot("app_zwei_vpns")
        expect(find("Nur über „Eltern“ ins Internet") != null, "Der Name steht in der Auswahl")
        tap("Eltern · An"); pause(700); shot("app_vpn_wahl"); tap("Kein Zugriff"); pause(700)
        expect(core.vpns.find(second.id)!!.access(SHELL) == HomeAccess.OFF && core.vpns.find(first.id)!!.access(SHELL) == HomeAccess.HOME, "Nur für Eltern entzogen")
        // Übernahme aus Version 1.2: eine Auswahl für alle Verbindungen
        core.store.setApp(CHROME, AppSetting(blockMobile = true, oldHome = HomeAccess.ALL)); core.vpns.takeOldApps()
        expect(core.vpns.all.all { it.access(CHROME) == HomeAccess.ALL } && core.store.app(CHROME) == AppSetting(blockMobile = true), "App-Auswahl aus 1.2 wird übernommen")
        core.store.setApp(CHROME, AppSetting.DEFAULT); for (v in core.vpns.all) give(HomeAccess.OFF, v.id, CHROME)
        open(Intent(app, MainActivity::class.java)); shot("uebersicht_eltern")
        expect(nodes().any { it.text?.startsWith("Eltern · ") == true }, "Übersicht nennt Eltern")
        open(Intent(app, HomeActivity::class.java))
        switch("Eltern")
        expect(core.vpns.active == null && !core.prefs.homeOn, "Alle aus")
        await("Kein Tunnel mehr", 5000) { Waechter.state?.home == false }
        open(Intent(app, MainActivity::class.java)); expect(find("Keine VPN-Verbindung an") != null, "Übersicht sagt, dass keine an ist")
        open(Intent(app, HomeActivity::class.java))
        switch("Zuhause")
        await("Zuhause ist wieder an", 5000) { core.vpns.active?.id == first.id && Waechter.state?.home == true }
        pause(800)
        val back = http("192.168.178.20", 8096)
        note("Server zu Hause hat ${z.wechsel} mal den Kanal gewechselt, Zustand ${HomeActivity.short(app)}")
        expect(Zuhause.HELLO in back.head, "Heimnetz geht nach dem Zurückwechseln: $back")
        // Löschen der eingeschalteten darf keine andere einschalten
        core.vpns.turn(second.id, true); core.vpns.remove(second.id)
        expect(core.vpns.all.size == 1 && core.vpns.active == null, "Nach dem Löschen springt keine andere ein")
        core.vpns.turn(first.id, true)
        await("Wieder verbunden", 5000) { Waechter.state?.home == true }
        // Übernahme aus Version 1.1: ein Profil ohne Namen, verteilt auf mehrere Angaben
        val saved = core.vpns.json()
        val raw = app.getSharedPreferences("settings", 0)
        val sealed = core.prefs.run { vpns = first.profile; raw.getString("vpns", "")!! }
        raw.edit().remove("vpns").putString("profile", sealed).putString("homeNet", "10.9.8.0/24").putString("homeDomains", "alt.example").putBoolean("keepaliveAlways", true).commit()
        core.store.setHomes(listOf(HomePrint("192.168.178.1", "", "", "", "")))
        val old = Vpns(app, core.prefs, core.store)
        val v = old.all.singleOrNull()
        expect(v != null && v.name == "Zuhause" && v.profile == first.profile && v.nets.joinToString() == "10.9.8.0/24" && "alt.example" in v.names && v.keepalive && v.homes.size == 1 && old.active?.id == v.id, "Profil aus 1.1 wird mit allen Angaben übernommen")
        expect(!raw.contains("profile") && core.store.homes.isEmpty() && Vpns(app, core.prefs, core.store).all.size == 1, "Und nur einmal")
        core.vpns.restore(Vpns.read(saved)); core.vpns.turn(first.id, true)
        pause(1500)
    }

    /** „Nur über …“ darf nie am VPN vorbei: nicht bei ausgeschaltetem, falschem oder totem VPN und nicht im Sparbetrieb. */
    private fun killswitch() {
        val z = home!!
        val before = core.vpns.active!!
        val id = before.id
        core.vpns.change(id) { it.copy(profile = z.profile.replace(Regex("AllowedIPs *= *.*"), "AllowedIPs = 0.0.0.0/0"), net = "192.168.178.0/24") }
        fun offline(why: String, name: String) {
            val a = lookup(name)
            val h = http(FIX, max = 5000)
            expect("HTTP/" !in h.head && Zuhause.HELLO !in http("198.51.100.20", 8096, max = 5000).head, "$why: kein Internet (Name '$a', feste Adresse $h)")
            if (core.vpns.active?.id != id || core.prefs.mode == Mode.SAVE) expect(closed(a), "$why: auch keine Namen")
        }
        try {
            expect("HTTP/" in http(FIX).head, "Vorher geht es direkt ins Internet")
            give(HomeAccess.ALL)
            await("Vollbetrieb", 5000) { Waechter.state?.full == true }
            pause(1200)
            val far = http("198.51.100.20", 8096)
            expect(Zuhause.HELLO in far.head, "Internet läuft durch den Tunnel: $far")
            expect(Zuhause.HELLO in http("192.168.178.20", 8096).head, "Heimnetz auch")
            expect("HTTP/" !in http(FIX, max = 5000).head, "Nichts geht am Tunnel vorbei")
            core.vpns.turn(id, false); pause(1500)
            offline("VPN aus", "www.perl.org")
            val other = core.vpns.put(before.copy(id = "zweite", name = "Eltern", apps = emptyMap(), profile = z.profile.replace(Regex("Endpoint *= *.*"), "Endpoint = 127.0.0.1:9")))
            core.vpns.turn(other.id, true); pause(1500)
            offline("Anderes VPN an", "www.ruby-lang.org")
            core.vpns.remove(other.id)
            core.vpns.turn(id, true); pause(1000)
            core.prefs.mode = Mode.SAVE; Waechter.refresh()
            await("Sparbetrieb erzwungen", 5000) { Waechter.state?.full == false }
            pause(1200)
            // Hier greift nur die Namenssperre, deshalb warnt die Übersicht
            expect(closed(lookup("www.rust-lang.org")), "Sparbetrieb: keine Namen")
            open(Intent(app, MainActivity::class.java)); shot("warnung_sparbetrieb")
            expect(find("Sparbetrieb schwächt deine Regeln") != null, "Übersicht warnt")
            core.prefs.mode = Mode.AUTO; Waechter.refresh()
            await("Wieder Vollbetrieb", 5000) { Waechter.state?.full == true }
            core.vpns.change(id) { it.copy(homes = listOf(Waechter.print()!!)) }
            await("Zu Hause reicht der Sparbetrieb", 5000) { Waechter.state?.outside?.atHome == true && Waechter.state?.full == false }
            pause(1200)
            expect(!closed(lookup("www.haskell.org")) && "HTTP/" in http(FIX).head, "Zu Hause geht die App direkt")
            core.vpns.change(id) { it.copy(homeDirect = false) }
            await("Schalter aus: zu Hause gesperrt", 5000) { Waechter.state?.full == true && Waechter.state?.outside?.atHome == true }
            pause(1200)
            expect(closed(lookup("www.clojure.org")) && "HTTP/" !in http(FIX, max = 5000).head, "Dann bleibt sie auch zu Hause offline")
            open(VpnActivity.intent(app, id)); scrollTo("Zu Hause direkt ins Internet"); shot("zu_hause_schalter")
            val mine = HomePrint("192.168.178.1", "fe80::1", "192.168.178.1", "fritz.box", "192.168.178.0/24")
            expect(mine.matches(mine) && !mine.matches(mine.copy(gateway6 = "")) && !mine.matches(mine.copy(gateway6 = "fe80::2")), "Fremde FRITZ!Box gilt nicht als Zuhause")
        } finally {
            core.prefs.mode = Mode.AUTO
            core.vpns.change(id) { before }
            core.vpns.turn(id, true)
            pause(1500)
        }
        expect(!closed(lookup("www.netfilter.org")), "Ohne die Regel ist alles wie vorher")
    }

    /** Sucht Lücken: Während umgeschaltet wird, klopft die Shell ohne Pause an. Kommt auch nur eine Antwort zurück, ist das ein Leck. */
    private fun leaks() {
        val z = home!!
        val before = core.vpns.active!!
        val id = before.id
        val uid = core.apps.find(SHELL)!!.uid
        await("Sparbetrieb", 5000) { Waechter.state?.full == false }
        // 1. Bekannte öffentliche DNS-Server, direkt und unverschlüsselt gefragt
        fun raw(name: String): List<String>? {
            val q = Dns.query(name, Dns.A).joinToString("") { "\\%03o".format(it.toInt() and 0xff) }
            val hex = script("printf '$q' | timeout 4 nc -u 8.8.8.8 53 | xxd -p").finish(6000).filter { !it.isWhitespace() }
            if (hex.length < 24) return null
            return Dns.answer(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })?.addresses?.map { java.net.InetAddress.getByAddress(it).hostAddress!! }
        }
        raw("ads.yahoo.com").let { expect(it == listOf("0.0.0.0"), "Werbung bleibt auch bei Frage an 8.8.8.8 gesperrt: $it") }
        raw("www.nic.de").let { expect(!it.isNullOrEmpty() && it[0] != "0.0.0.0", "Normale Namen gehen auch so, nur verschlüsselt über unseren Server: $it") }
        for ((host, port) in listOf("8.8.8.8" to 53, "1.1.1.1" to 80, "1.1.1.1" to 853, "8.8.8.8" to 443)) {
            val t = SystemClock.uptimeMillis()
            val open = connects(host, port)
            expect(!open, "$host:$port ist zu (${SystemClock.uptimeMillis() - t} ms)")
        }
        core.journal.flush()
        expect(core.journal.entries(uid).any { it.reason == Reason.BYPASS }, "Umgehungsversuche stehen im Protokoll")
        core.prefs.stopBypass = false; Waechter.refresh(); pause(1200)
        expect(connects("1.1.1.1", 80), "Mit ausgeschaltetem Schutz vor Umgehung ist er offen")
        core.prefs.stopBypass = true; Waechter.refresh(); pause(1200)
        expect(!connects("1.1.1.1", 80), "Und danach wieder zu")
        // 2. Offene Verbindung einer App, die mittendrin gesperrt wird. Die Shell taugt dafür nicht, ihre Verbindungen verschont Android
        core.apps.refresh()
        note("   Testpaket: ${core.apps.find(OTHER)?.uid}")
        val held = Hold(FIX, 80, other = true)
        pause(1500)
        expect(held.alive(), "Verbindung steht: $held")
        core.store.setApp(OTHER, AppSetting(blockWifi = true, blockMobile = true))
        await("Isolieren trennt offene Verbindungen", 3000) { !held.alive() }
        core.store.setApp(OTHER, AppSetting.DEFAULT); pause(800)
        // Andere Änderungen dürfen nichts trennen
        val kept = Hold(FIX, 80, other = true)
        pause(1200)
        core.store.setRule(null, "irgendwas.example", false); core.prefs.dnsId = "adguard"; Waechter.serverChanged(); pause(1500)
        expect(kept.alive(), "Regeln und DNS-Wechsel trennen keine Verbindungen")
        core.store.setRule(null, "irgendwas.example", null); core.prefs.dnsId = "quad9"; Waechter.serverChanged()
        // 3. „Nur über …“ beim Umschalten von allem, was es gibt
        core.vpns.change(id) { it.copy(profile = z.profile.replace(Regex("AllowedIPs *= *.*"), "AllowedIPs = 0.0.0.0/0"), net = "192.168.178.0/24") }
        try {
            // Schon offene Verbindung, die erst nach dem Umschalten etwas schicken will. Bei der Shell trennt Android nicht von selbst, das ist der härteste Fall
            fun late(s: Int) = script("{ sleep $s; printf 'GET / HTTP/1.1\\r\\nHost: upload.wikimedia.org\\r\\nConnection: close\\r\\n\\r\\n'; sleep 3; } | nc -w 8 $FIX 80 2>&1 | head -c 60")
            late(1).finish(8000).let { expect("HTTP" in it, "Vorher geht es direkt, auch mit später Anfrage: '${it.trim()}'") }
            val direct = late(5)
            // Erst zeigen, dass das Klopfen offene Türen überhaupt bemerkt
            for (c in listOf("timeout 3 nc -w 1 $FIX 80 </dev/null", "timeout 3 nc -w 1 $FIX 81 </dev/null", "timeout 3 nc -w 1 1.1.1.1 80 </dev/null")) note("   Klopfprobe $c: " + script("a=\$(date +%s%3N); \$($c >/dev/null 2>&1); echo Ergebnis \$? nach \$((\$(date +%s%3N)-a)) ms").finish(5000).trim())
            val arm = script("end=\$((\$(date +%s)+5)); while [ \$(date +%s) -lt \$end ]; do timeout 3 nc -w 1 $FIX 80 </dev/null >/dev/null 2>&1 && echo \$(date +%s%3N); done; echo ENDE")
            pause(1500)
            val t0 = System.currentTimeMillis()
            give(HomeAccess.ALL, pkg = OTHER); give(HomeAccess.ALL)
            await("Vollbetrieb", 5000) { Waechter.state?.full == true }
            direct.finish(12_000).let { expect("HTTP" !in it, "Die alte direkte Verbindung bekommt nichts mehr: '$it'") }
            val hit = arm.finish(8000).lines().mapNotNull { it.trim().toLongOrNull() }.map { it - t0 }
            expect(hit.any { it < 0 } && hit.all { it < 700 }, "Die Regel greift sofort, letzte direkte Antwort ${hit.lastOrNull()} ms nach dem Antippen")
            // Vier klopfen gleichzeitig, damit auch wenige Millisekunden auffallen
            val knock = script("k() { end=\$((\$(date +%s)+34)); n=0; while [ \$(date +%s) -lt \$end ]; do timeout 3 nc -w 1 $FIX 80 </dev/null >/dev/null 2>&1 && echo LECK \$(date +%s%3N); n=\$((n+1)); done; echo VERSUCHE \$n; }; k & k & k & k & wait")
            val other = core.vpns.put(before.copy(id = "zweite", name = "Eltern", apps = emptyMap(), profile = z.profile.replace(Regex("Endpoint *= *.*"), "Endpoint = 127.0.0.1:9")))
            val marks = ArrayList<String>()
            fun step(name: String, wait: Long = 1300, run: () -> Unit) { marks += "$name ${System.currentTimeMillis()}"; run(); pause(wait) }
            repeat(3) {
                step("anderes VPN") { core.vpns.turn(other.id, true) }
                step("erstes VPN") { core.vpns.turn(id, true) }
                step("VPN aus") { core.vpns.turn(id, false) }
                step("DNS AdGuard", 400) { core.prefs.dnsId = "adguard"; Waechter.serverChanged() }
                step("VPN an") { core.vpns.turn(id, true) }
                step("DNS Quad9", 400) { core.prefs.dnsId = "quad9"; Waechter.serverChanged() }
                step("Regeln", 400) { core.store.setRule(null, "irgendwas.example", if (it % 2 == 0) false else null) }
            }
            step("WLAN aus", 5000) { shell("svc wifi disable") }
            step("WLAN an", 6000) { shell("svc wifi enable") }
            val log = knock.finish(40_000)
            note("   Klopfen: ${log.trim().lines().filter { "VERS" in it }}")
            // Zeiten relativ zur letzten Umschaltung davor
            val at = marks.map { it.substringBeforeLast(' ') to it.substringAfterLast(' ').toLong() }
            Regex("LECK (\\d+)").findAll(log).map { it.groupValues[1].toLong() }.map { h -> at.last { it.second <= h }.let { "${it.first} +${h - it.second}" } }.toList().let { if (it.isNotEmpty()) note("   Lücken: $it") }
            expect("LECK" !in log && (Regex("VERSUCHE (\\d+)").find(log)?.groupValues?.get(1)?.toInt() ?: 0) > 20, "Bei keinem Wechsel kam etwas am VPN vorbei")
            core.vpns.remove(other.id); core.vpns.turn(id, true)
            await("WLAN ist zurück", 40_000) { Waechter.state?.outside?.mobile == false && Waechter.print() != null }
            pause(1500)
            expect(Zuhause.HELLO in http("198.51.100.20", 8096).head, "Danach läuft das Internet wieder durch den Tunnel")
            // 4. Zu Hause direkt erlaubt, dann aus dem Haus: Ab dem Mobilfunk darf nichts mehr direkt gehen
            core.vpns.change(id) { it.copy(homes = listOf(Waechter.print()!!)) }
            await("zu Hause", 5000) { Waechter.state?.outside?.atHome == true && Waechter.state?.full == false }
            pause(1200)
            val walk = script("end=\$((\$(date +%s)+9)); while [ \$(date +%s) -lt \$end ]; do timeout 3 nc -w 1 $FIX 80 </dev/null >/dev/null 2>&1 && echo \$(date +%s%3N); done; echo ENDE")
            pause(2500)
            shell("svc wifi disable")
            await("Weg von zu Hause", 8000) { Waechter.state?.outside?.atHome == false && Waechter.state?.full == true }
            val gone = System.currentTimeMillis()
            val hits = walk.finish(14_000).lines().mapNotNull { it.trim().toLongOrNull() }
            note("   Direkt zu Hause: ${hits.count { it <= gone }} mal, danach ${hits.filter { it > gone }.map { it - gone }} ms")
            expect(hits.any { it < gone } && hits.none { it > gone + 250 }, "Ab dem Verlassen des WLANs geht nichts mehr direkt")
        } finally {
            shell("svc wifi enable")
            core.store.setRule(null, "irgendwas.example", null); core.prefs.dnsId = "quad9"; Waechter.serverChanged()
            core.store.setApp(OTHER, AppSetting.DEFAULT)
            core.vpns.find("zweite")?.let { core.vpns.remove(it.id) }
            core.vpns.change(id) { before }; core.vpns.turn(id, true)
            await("WLAN ist wieder da", 40_000) { Waechter.state?.outside?.mobile == false && Waechter.print() != null }
            pause(1500)
        }
        // 5. Die eigenen Abrufe
        core.lists.load(core.store.lists.first { it.on }.id, true)
        expect(core.store.lists.first { it.on }.error.isEmpty(), "Listen laden über den eigenen Abruf mit verschlüsseltem DNS")
        val bad = try { core.https.get(java.net.URL("https://wrong.host.badssl.com/")).use { "HTTP ${it.code}" } } catch (e: Exception) { e.javaClass.simpleName }
        val self = try { core.https.get(java.net.URL("https://self-signed.badssl.com/")).use { "HTTP ${it.code}" } } catch (e: Exception) { e.javaClass.simpleName }
        expect("HTTP" !in bad && "HTTP" !in self, "Falsche Zertifikate werden abgelehnt: $bad, $self")
    }

    /** Hält eine Verbindung offen, ohne etwas zu senden. */
    private inner class Hold(host: String, port: Int, seconds: Int = 25, other: Boolean = false) {
        private val s = script("sleep $seconds | { ${if (other) "run-as $OTHER " else ""}nc -w 8 $host $port 2>&1; echo WEG; }")
        fun alive() = "WEG" !in s.text()
        override fun toString() = s.text().trim()
    }
    private fun connects(host: String, port: Int): Boolean { val c = Hold(host, port, 3); pause(1500); return c.alive() }

    /** Ein ganzes Skript als Shell, das nebenher läuft. */
    private inner class Script(text: String) {
        private val got = StringBuffer()
        private val f = ui.executeShellCommandRwe("sh")
        private val reader = Thread { try { ParcelFileDescriptor.AutoCloseInputStream(f[0]).use { i -> val b = ByteArray(8192); while (true) { val n = i.read(b); if (n < 0) break; got.append(String(b, 0, n)) } } } catch (_: Exception) {} }.apply { start() }
        init { Thread { try { ParcelFileDescriptor.AutoCloseInputStream(f[2]).use { it.readBytes() } } catch (_: Exception) {} }.start(); ParcelFileDescriptor.AutoCloseOutputStream(f[1]).use { it.write((text + "\nexit\n").toByteArray()) } }
        fun text() = got.toString()
        fun finish(max: Long): String { reader.join(max); return got.toString() }
    }
    private fun script(text: String) = Script(text)

    private fun give(a: HomeAccess, id: String = core.vpns.chosen!!.id, pkg: String = SHELL) = core.vpns.setAccess(id, pkg, a)

    private fun atHome() {
        val print = Waechter.print()
        note("Merkmale des WLANs: ${print?.json()}")
        expect(print != null, "WLAN wird erkannt")
        val id = core.vpns.active!!.id
        core.vpns.change(id) { it.copy(homes = listOf(print!!)) }
        await("zu Hause erkannt", 5000) { Waechter.state?.outside?.atHome == true && Waechter.state?.home == false }
        pause(700)
        val routes = shell("ip route show table all")
        expect("192.168.178.0/24" !in routes, "Zu Hause führt kein Heimnetz-Weg durch den Tunnel")
        expect(!closed(lookup("example.net")), "DNS geht zu Hause weiter")
        open(VpnActivity.intent(app, id))
        shot("zu_hause")
        core.vpns.change(id) { it.copy(homes = emptyList()) }
        await("wieder unterwegs", 5000) { Waechter.state?.home == true }
        pause(800)
        expect(Zuhause.HELLO in http("192.168.178.20", 8096).head, "Tunnel ist sofort wieder da")
    }

    private fun network() {
        shell("svc wifi disable")
        pause(5000)
        note("Ohne WLAN: mobil=${Waechter.state?.outside?.mobile}")
        val a = lookup("www.iana.org")
        expect(!closed(a), "DNS geht im Mobilfunk: $a")
        expect(Zuhause.HELLO in http("192.168.178.20", 8096).head, "Heimnetz geht im Mobilfunk")
        core.store.setApp(SHELL, AppSetting(blockMobile = true))
        pause(700)
        expect(closed(lookup("www.debian.org")), "Nur im Mobilfunk gesperrt wirkt")
        shell("svc wifi enable")
        await("WLAN ist zurück", 40_000) { Waechter.state?.outside?.mobile == false && Waechter.print() != null }
        pause(1500)
        expect(!closed(lookup("www.debian.org")), "Im WLAN ist sie wieder frei")
        core.store.setApp(SHELL, AppSetting.DEFAULT)
        pause(700)
        expect(Zuhause.HELLO in http("192.168.178.20", 8096).head, "Heimnetz geht nach dem Wechsel")
    }

    private fun direct() {
        core.store.setApp(SHELL, AppSetting(direct = true))
        pause(1500)
        val a = lookup("analytics.adjust.com")
        expect(!closed(a), "Direkte App umgeht den Filter: $a")
        core.store.setApp(SHELL, AppSetting.DEFAULT)
        pause(800)
        expect(closed(lookup("analytics.adjust.com")), "Danach filtert er wieder")
    }

    private fun tiles() {
        val a = "${app.packageName}/io.github.cs1o.kaiki.vpn.ProtectTile"
        val b = "${app.packageName}/io.github.cs1o.kaiki.vpn.HomeTile"
        shell("cmd statusbar add-tile $a"); shell("cmd statusbar add-tile $b")
        pause(1500)
        shell("cmd statusbar expand-settings")
        pause(1500)
        shot("kacheln")
        shell("cmd statusbar click-tile $a")
        await("Kachel schaltet aus", 8000) { !Waechter.on }
        shell("cmd statusbar click-tile $a")
        await("Kachel schaltet ein", 8000) { Waechter.on && Waechter.engine != null }
        val was = core.prefs.homeOn
        shell("cmd statusbar click-tile $b")
        await("Heim-Kachel schaltet um", 8000) { core.prefs.homeOn != was }
        shell("cmd statusbar click-tile $b")
        await("und zurück", 8000) { core.prefs.homeOn == was }
        shell("cmd statusbar collapse")
        pause(800)
        expect(!closed(lookup("example.com")), "DNS geht nach dem Einschalten")
        Waechter.pause(app)
        await("Pause", 5000) { !Waechter.on && core.prefs.pausedUntil > System.currentTimeMillis() }
        open(Intent(app, MainActivity::class.java))
        shot("pause")
        tap("Fortsetzen")
        await("läuft weiter", 8000) { Waechter.on && Waechter.engine != null }
    }

    private fun backup() {
        core.store.setRule(SHELL, "sicherung.example", true)
        core.store.setRule(null, "alle.example", false)
        val profile = core.vpns.all.single()
        expect("PrivateKey" in profile.profile, "Profil lesbar")
        expect("PrivateKey" !in File(app.dataDir, "shared_prefs/settings.xml").readText(), "Profil liegt nur verschlüsselt im Speicher")
        val b = Backup.write(core, "geheim123")
        core.store.setRule(SHELL, "sicherung.example", null)
        core.store.setRule(null, "alle.example", null)
        core.vpns.remove(profile.id)
        expect(runCatching { Backup.read(core, b, "falsch123") }.isFailure, "Falsches Kennwort wird abgelehnt")
        Backup.read(core, b, "geheim123")
        expect(core.store.app(SHELL).domains["sicherung.example"] == true && core.store.global["alle.example"] == false && core.vpns.active == profile, "Alles ist wieder da")
        core.store.setRule(null, "alle.example", null)
    }

    /** „Zurück“ führt aus jedem Bereich zuerst zur Übersicht. Und die Übersicht passt ohne Schieben auf den Bildschirm. */
    private fun goBack() {
        fun back() { ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pause(900) }
        fun at(name: String) = resumed() is MainActivity && nodes().any { it.text?.toString() == name && it.parent?.isSelected == true }
        fun move() = nodes().any { it.isScrollable }
        open(Intent(app, MainActivity::class.java)); pause(1200)
        expect(at("Übersicht") && find("Kaiki") == null, "Kein Name mehr über der Übersicht")
        for (t in listOf("Apps", "Protokoll", "Einstellungen")) {
            tap(t); pause(900)
            val there = at(t)
            back()
            expect(there && at("Übersicht"), "$t: Zurück führt zur Übersicht")
        }
        tap("davon gesperrt"); pause(900); back()
        expect(at("Übersicht"), "Auch nach dem Weg über die Kachel")
        tap("Apps"); pause(700); tap("Apps suchen"); pause(900)
        back(); if (find("Suche schließen") != null) back()
        expect(at("Apps") && find("Suche schließen") == null, "Suche offen: Zurück schließt erst die Suche")
        back()
        expect(at("Übersicht"), "Dann kommt die Übersicht")
        tap("Einstellungen"); pause(700); shot("leiste_einstellungen"); tap("Aussehen"); pause(900); back()
        expect(at("Einstellungen"), "Von einer Unterseite zurück in die Einstellungen")
        // Farben ändern baut das Fenster neu auf, „Zurück“ muss danach weiter stimmen
        open(Intent(app, MainActivity::class.java).putExtra("tab", 3)); pause(600)
        main { resumedNow()!!.recreate() }; pause(1200)
        expect(at("Einstellungen"), "Nach dem Neuaufbau noch in den Einstellungen")
        back()
        expect(at("Übersicht"), "Und Zurück geht weiter")
        back()
        expect(resumed() == null, "Von der Übersicht aus verlässt Zurück die App")

        for ((name, set, undo) in listOf(
            Triple("Gesten", "", ""),
            Triple("drei Knöpfe", "cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton", "cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural"),
            Triple("kleines Handy", "wm density 480 -> wm size 1080x2280", "wm size reset -> wm density reset"),
        )) {
            set.split(" -> ").filter { it.isNotEmpty() }.forEach { shell(it) }
            if (set.isNotEmpty()) pause(3000)
            open(Intent(app, MainActivity::class.java)); pause(1500)
            shot("passt_" + name.replace(' ', '_').replace('ö', 'o'))
            val moves = move()
            undo.split(" -> ").filter { it.isNotEmpty() }.forEach { shell(it) }
            if (undo.isNotEmpty()) pause(3000)
            expect(!moves, "$name: Übersicht passt ohne Schieben")
        }
    }

    /** Ab Werk gilt die Sprache des Systems. Kann die App sie nicht, kommt alles auf Englisch, auch Datum und Mehrzahl. */
    private fun language() {
        fun use(tag: String) { app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags(tag); pause(1200); open(Intent(app, MainActivity::class.java)); pause(1200) }
        fun seen(t: String) = nodes().any { it.text?.contains(t) == true }
        val before = Languages.current(app)
        use("")
        expect(seen("Overview") && Languages.current(app) == "", "Ohne Auswahl gilt die Systemsprache, hier Englisch")
        use("sv-SE")
        expect(seen("Overview") && !seen("Übersicht"), "Schwedisches System: Texte auf Englisch")
        tap("Log"); pause(800); shot("sprache_sv")
        val month = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("MMMM", java.util.Locale.UK))
        expect(seen("Today") && seen(month), "Schwedisches System: Datum auch auf Englisch ($month)")
        // Oben hilft Android selbst mit, weil Englisch die zweite Sprache des Geräts ist. Hier gibt es nur Schwedisch
        val only = app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration).apply { setLocales(android.os.LocaleList.forLanguageTags("sv-SE")) })
        use("")
        for ((what, c) in listOf("Fenster" to Languages.wrap(only), "Dienst" to Languages.of(only)))
            expect(c.getString(R.string.tab_home) == "Overview" && c.resources.configuration.locales[0].toLanguageTag() == "en-GB" && Texts.date(c, java.time.LocalDate.now()).contains(month), "$what, Gerät nur auf Schwedisch: ${Texts.date(c, java.time.LocalDate.now())}, ${Texts.clock(c, System.currentTimeMillis())}")
        use("de-AT")
        expect(seen("Übersicht"), "Österreichisches System: Deutsch")
        use(before)
        expect(seen("Übersicht") || before != "de", "Eigene Auswahl gilt wieder")
    }

    /** Geht durch alle Sprachen und sucht Texte, die nicht in ihr Feld passen. */
    private fun languages() {
        val before = Languages.current(app)
        val cut = ArrayList<String>()
        try {
            for (tag in Languages.TAGS) {
                app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags(tag); pause(900)
                expect(Languages.current(app) == tag, "$tag: ${Languages.name(tag)}")
                fun page(name: String, i: Intent) {
                    open(i); pause(300); shot("spr_${tag}_$name")
                    main { resumedNow()?.let { a -> truncated(a.window.decorView).forEach { cut += "$tag $name: $it" } } }
                }
                for (i in 0..3) page("$i", Intent(app, MainActivity::class.java).putExtra("tab", i))
                page("app", AppActivity.intent(app, SHELL))
                page("heim", Intent(app, HomeActivity::class.java))
                core.vpns.chosen?.let { page("vpn", VpnActivity.intent(app, it.id)) }
                for (x in listOf("dns", "server", "mode", "look")) page(x, SettingsActivity.page(app, x))
                page("filter", Intent(app, FilterActivity::class.java))
            }
        } finally { app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags(before) }
        pause(900)
        note("Abgeschnitten (${cut.size}):\n" + cut.joinToString("\n"))
    }
    /** Texte, die enden, bevor sie zu Ende sind. */
    private fun truncated(v: android.view.View): List<String> {
        if (!v.isShown) return emptyList()
        if (v is android.view.ViewGroup) return (0 until v.childCount).flatMap { truncated(v.getChildAt(it)) }
        val l = (v as? android.widget.TextView)?.layout ?: return emptyList()
        val short = (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 } || l.height > v.height - v.compoundPaddingTop - v.compoundPaddingBottom + 4 || (0 until l.lineCount).any { l.getLineMax(it) > l.width + 2 }
        return if (short) listOf("„${v.text}“") else emptyList()
    }

    private fun data() {
        shell("appops set ${app.packageName} GET_USAGE_STATS ignore"); pause(400)
        fun page() { open(Intent(app, MainActivity::class.java).putExtra("tab", 2)); tap("Daten"); pause(1200) }
        page(); shot("daten_frage")
        expect(!core.usage.allowed && find("Einstellungen öffnen") != null, "Ohne Erlaubnis erklärt die Seite, was fehlt")
        tap("Einstellungen öffnen"); pause(1800); shot("daten_android")
        expect(resumed() == null, "Der Knopf führt zu den Einstellungen von Android")
        shell("appops set ${app.packageName} GET_USAGE_STATS allow"); pause(400)
        expect(core.usage.allowed, "Erlaubnis erkannt")
        val r = BIG.firstNotNullOfOrNull { (h, f) -> http(h, 80, f, 60_000).takeIf { it.bytes > 5_000_000 } }
        note("Zum Zählen geladen: $r")
        val uid = core.apps.find(SHELL)!!.uid
        val day = System.currentTimeMillis() - 86_400_000L
        pause(3000)
        val t = core.usage.app(uid, day)
        note("Android zählt für die Shell: ${Texts.flow(app, t)}, in der Summe ${core.usage.all(day, Long.MAX_VALUE, io.github.cs1o.kaiki.data.Usage.Net.ALL).size} Apps")
        expect(t.down > 5_000_000, "Der Download steht bei der richtigen App")
        page(); shot("daten")
        expect(find("Shell") != null, "Shell steht in der Liste")
        val list = core.usage.all(day, Long.MAX_VALUE, io.github.cs1o.kaiki.data.Usage.Net.ALL).sortedByDescending { it.total }
        val shown = nodes().mapNotNull { it.text?.toString() }
        expect(core.apps.name(list[0].uid) in shown, "Oben steht die App mit dem meisten Verkehr: ${core.apps.name(list[0].uid)}")
        tap("Mobil"); pause(900); shot("daten_mobil"); tap("WLAN"); pause(900); shot("daten_wlan"); tap(nodes().last { it.text?.toString() == "Alle" }); pause(900)
        nodes().first { it.text?.toString() == "↓ Gesamt" }.let { tap(it) }; pause(700); shot("daten_sortieren"); tap("Gesendet"); pause(900); shot("daten_gesendet")
        tap("Filter"); pause(700); shot("daten_zeitraum"); tap("Nach Monaten"); pause(1000); shot("daten_monat")
        expect(nodes().any { it.text?.contains(java.time.LocalDate.now().year.toString()) == true }, "Monat steht oben")
        tap("Gesperrtes"); pause(900); shot("daten_zurueck_im_protokoll")
        expect(find("Letzte 24 Stunden") != null, "Monate gibt es nur bei den Daten")
        open(AppActivity.intent(app, SHELL)); pause(900); repeat(2) { if (nodes().none { it.text?.contains("Letzte 30 Tage") == true }) swipeUp() }; shot("daten_app")
        expect(nodes().any { it.text?.contains("Letzte 30 Tage") == true }, "Verbrauch steht auch auf der Seite der App")
    }

    /** Dasselbe Zuhause, aber mit AmneziaWG. */
    private fun amnezia() {
        val old = core.vpns.active!!
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 1).toByte() })
        val lines = listOf("Jc = 4", "Jmin = 30", "Jmax = 90", "S1 = 20", "S2 = 21", "S3 = 22", "S4 = 16", "H1 = 100-200", "H2 = 300-400", "H3 = 500-600", "H4 = 700-900", "I1 = <b 0xc000000001><r 40><t>", "HeaderProtectionKey = $key")
        Zuhause(lines.joinToString("\n"), 8097).use { z ->
            open(Intent(app, HomeActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, z.profile))
            shot("amnezia_profil"); tap("Verwenden"); pause(1200)
            val v = core.vpns.all.first { it.id != old.id }
            give(HomeAccess.HOME, v.id); core.vpns.turn(v.id, true); pause(1500)
            expect(core.vpns.active?.id == v.id && Waechter.engine?.wireGuard != null, "Verbindung mit AmneziaWG ist an")
            val p = shell("ping -c 5 -i 0.3 -W 3 192.168.178.20")
            expect(" 0% packet loss" in p, "Ping nach Hause ohne Verlust")
            expect(Zuhause.HELLO in http("nas.fritz.box", 8097).head, "Server zu Hause antwortet")
            val f = http("192.168.178.20", 8097, "/film", 60_000)
            expect(f.bytes >= 60_000_000, "Film komplett: $f")
            open(VpnActivity.intent(app, v.id)); scrollTo("Tarnung"); shot("amnezia_an")
            expect(find("Tarnung") != null, "Die Seite zeigt die Tarnung")
            core.vpns.turn(old.id, true); pause(1200)
            core.vpns.remove(v.id); pause(500)
        }
        await("Die erste Verbindung ist wieder an", 6000) { core.vpns.active?.id == old.id && Waechter.engine?.wireGuard != null }
        pause(800)
        expect(Zuhause.HELLO in http("nas.fritz.box", 8096).head, "Und sie trägt wieder")
    }

    /** Breites Bild wie am Fernseher, bedient nur mit den Tasten der Fernbedienung. */
    private fun television() {
        fun key(k: String, times: Int = 1) { repeat(times) { shell("input keyevent KEYCODE_DPAD_$k"); pause(180) }; pause(350) }
        fun words(v: android.view.View): String = (v as? android.widget.TextView)?.text?.toString() ?: v.contentDescription?.toString() ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).joinToString(" ") { words(g.getChildAt(it)) }.trim() } ?: ""
        fun focus(): String { var r = ""; main { r = resumedNow()?.currentFocus?.let { (it as? android.widget.ListView)?.selectedView ?: it }?.let(::words) ?: "nichts" }; return r }
        shell("wm size 1920x1080"); shell("wm density 320"); pause(3500)
        try {
            open(Intent(app, MainActivity::class.java)); pause(1500); shot("tv_uebersicht")
            note("Breite ${app.resources.configuration.screenWidthDp} dp")
            // Reihum durch die Leiste
            key("DOWN"); note("Auswahl nach Unten: ${focus()}")
            key("LEFT", 4); shot("tv_leiste"); note("Auswahl ganz links: ${focus()}")
            for (n in listOf("Apps", "Protokoll", "Einstellungen")) {
                var tries = 0
                while (focus() != n && tries++ < 6) key("DOWN")
                expect(focus() == n, "Leiste: $n ist mit den Tasten erreichbar")
                key("CENTER"); pause(900); key("RIGHT"); shot("tv_$n"); note("$n, nach rechts: ${focus()}")
                val from = focus(); key("DOWN", 3); shot("tv_${n}_unten"); note("$n, dreimal nach unten: ${focus()}")
                expect(focus() != from, "$n: die Auswahl kommt voran")
                expect(focus() != "nichts", "$n: die Auswahl geht nicht verloren")
                key("LEFT", 5)
                expect(focus() == n, "$n: zurück nach links führt zum gleichen Eintrag der Leiste")
            }
            open(AppActivity.intent(app, SHELL)); key("DOWN", 3); shot("tv_app"); note("App: ${focus()}")
            open(Intent(app, HomeActivity::class.java)); key("DOWN", 2); shot("tv_heim"); note("VPN: ${focus()}")
            open(SettingsActivity.page(app, "server")); key("DOWN", 4); shot("tv_server"); note("DNS-Server: ${focus()}")
            key("CENTER"); pause(900); shot("tv_fenster"); key("DOWN", 2); shot("tv_fenster_unten"); shell("input keyevent KEYCODE_BACK"); pause(600)
            open(Intent(app, FilterActivity::class.java)); key("DOWN", 6); shot("tv_filter"); note("Listen: ${focus()}")
            core.vpns.chosen?.let { open(PickActivity.intent(app, it.id)); key("DOWN", 4); shot("tv_auswahl"); note("Auswahl: ${focus()}") }
        } finally { shell("wm size reset"); shell("wm density reset"); pause(3500) }
        val tv = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(app.packageName)
        expect(app.packageManager.queryIntentActivities(tv, 0).size == 1, "Android TV findet den Eintrag für seine Startseite")
        expect(app.packageManager.getActivityBanner(android.content.ComponentName(app, MainActivity::class.java)) != null || app.packageManager.getApplicationBanner(app.packageName) != null, "Das breite Bild dafür ist da")
    }

    /** Das große Logo bewegt sich nur, solange man es sieht und der Schutz läuft. */
    private fun logo() {
        fun frames() = Regex("Total frames rendered: (\\d+)").find(shell("dumpsys gfxinfo ${app.packageName}"))?.groupValues?.get(1)?.toInt() ?: 0
        fun measure(millis: Long): Pair<Int, Long> {
            val f = frames(); val t = android.os.Process.getElapsedCpuTime()
            pause(millis)
            return frames() - f to android.os.Process.getElapsedCpuTime() - t
        }
        core.prefs.dynamicColors = false
        open(Intent(app, MainActivity::class.java)); pause(1500)
        for (i in 1..4) { shot("logo_an$i"); pause(1500) }
        val on = measure(10_000)
        note("Logo in Bewegung, 10 s: ${on.first} Bilder, ${on.second} ms Rechenzeit")
        expect(on.first in 150..420, "Logo bewegt sich mit rund 30 Bildern je Sekunde")
        tap("Apps"); pause(1500)
        val away = measure(5_000)
        expect(away.first < 20, "Anderer Bereich: keine Bewegung (${away.first} Bilder)")
        tap("Übersicht"); pause(500)
        tap("Ausschalten"); for (i in 1..3) { pause(120); shot("logo_geht_aus$i") }
        pause(1500); shot("logo_aus")
        val off = measure(5_000)
        expect(off.first < 20, "Schutz aus: keine Bewegung (${off.first} Bilder)")
        tap("Einschalten"); for (i in 1..5) { pause(150); shot("logo_geht_an$i") }
        await("Schutz ist nach dem Einschalten wieder an", 8000) { Waechter.on && Waechter.state != null }
        pause(1500)
        shell("settings put global animator_duration_scale 0")
        pause(500)
        val still = measure(4_000)
        expect(still.first < 20, "Animationen in Android aus: Logo steht still (${still.first} Bilder)")
        shell("settings put global animator_duration_scale 1")
        core.prefs.dynamicColors = true
        open(Intent(app, MainActivity::class.java)); pause(1000); shot("logo_dynamisch")
        shell("cmd statusbar expand-notifications"); pause(1500); shot("mitteilung_an"); shell("cmd statusbar collapse"); pause(500)
        open(Intent(app, MainActivity::class.java).putExtra("tab", 3)); nodes().firstOrNull { it.text?.startsWith("Über Kaiki") == true }?.let { tap(it); pause(700); shot("ueber"); ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pause(400) }
    }

    private fun screens() {
        fun round(name: String) {
            for (i in 0..2) { open(Intent(app, MainActivity::class.java).putExtra("tab", i)); pause(900); shot("${name}_bereich$i") }
            open(AppActivity.intent(app, SHELL)); pause(600); shot("${name}_app")
            swipeUp(); shot("${name}_app_unten")
            open(Intent(app, HomeActivity::class.java)); shot("${name}_heim")
            swipeUp(); shot("${name}_heim_unten")
            core.vpns.chosen?.let { open(VpnActivity.intent(app, it.id)); shot("${name}_vpn"); swipeUp(); shot("${name}_vpn_unten"); open(PickActivity.intent(app, it.id)); shot("${name}_auswahl") }
            open(Intent(app, RulesActivity::class.java)); shot("${name}_regeln")
            open(Intent(app, MainActivity::class.java).putExtra("tab", 3)); shot("${name}_einstellungen")
            open(Intent(app, FilterActivity::class.java)); shot("${name}_filter"); swipeUp(); shot("${name}_filter_mitte"); swipeUp(); swipeUp(); shot("${name}_filter_unten")
            for (p in listOf("dns", "server", "backup", "mode", "log", "look", "system", "places")) { open(SettingsActivity.page(app, p)); shot("${name}_$p") }
        }
        core.store.setApp(SHELL, AppSetting(true))
        core.store.setApp(SHELL, AppSetting(domains = mapOf("www.wikipedia.org" to true, "*.example.net" to false)))
        app.packageManager.getApplicationIcon(app.packageName).let { icon ->
            val b = android.graphics.Bitmap.createBitmap(432, 432, android.graphics.Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, 432, 432); icon.draw(android.graphics.Canvas(b))
            File(out, "symbol.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        // Die eigenen Farben sieht man nur ohne die dynamischen
        core.prefs.dynamicColors = false
        round("hell")
        core.prefs.theme = 2; core.applyTheme(); core.prefs.oled = true
        pause(800)
        open(Intent(app, MainActivity::class.java)); shot("oled")
        open(AppActivity.intent(app, SHELL)); shot("oled_app")
        core.prefs.oled = false
        shell("cmd locale set-app-locales ${app.packageName} --user 0 --locales en-US")
        pause(800)
        core.vpns.chosen?.let { v -> core.vpns.change(v.id) { it.copy(name = "Home") } }
        round("dunkel_en")
        shell("settings put system font_scale 1.5")
        pause(1500)
        for (i in 0..3) { open(Intent(app, MainActivity::class.java).putExtra("tab", i)); pause(700); shot("grosse_schrift$i") }
        shell("settings put system font_scale 1.0")
        shell("cmd locale set-app-locales ${app.packageName} --user 0 --locales de-DE")
        core.prefs.dynamicColors = true
        open(Intent(app, MainActivity::class.java)); shot("dunkel_dynamisch")
        core.prefs.theme = 0; core.applyTheme()
        pause(1200)
    }

    /** Die Bilder für GitHub: Englisch, dunkel, eigene Farben und eine aufgeräumte Statusleiste. */
    private fun showcase() {
        fun demo(what: String) = shell("am broadcast -a com.android.systemui.demo -e command $what")
        val before = Languages.current(app)
        app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags("en")
        core.prefs.dynamicColors = false; core.prefs.theme = 2; core.applyTheme(); pause(900)
        core.store.setApp(CHROME, AppSetting.DEFAULT)
        val name = core.vpns.chosen!!.let { v -> core.vpns.change(v.id) { it.copy(name = "Home") }; give(HomeAccess.HOME, v.id, CHROME); v.name }
        shell("settings put global sysui_demo_allowed 1"); demo("enter"); demo("clock -e hhmm 1200"); demo("notifications -e visible false"); demo("battery -e level 100 -e plugged false"); demo("network -e wifi show -e level 4 -e fully true"); demo("network -e mobile hide")
        shell("appops set ${app.packageName} GET_USAGE_STATS allow"); shell("dumpsys netstats --poll")
        fun big(n: String) { pause(500); ui.takeScreenshot().let { b -> File(out, "store_$n.png").outputStream().use { b.copy(Bitmap.Config.ARGB_8888, false).compress(Bitmap.CompressFormat.PNG, 100, it) } } }
        try {
            // Nach den Tasten der Fernbedienung zurück zum Finger, sonst ist der Rahmen um die Auswahl zu sehen
            open(Intent(app, MainActivity::class.java)); SystemClock.uptimeMillis().let { send(it, MotionEvent.ACTION_DOWN, w * 0.5f, h * 0.05f); send(it, MotionEvent.ACTION_UP, w * 0.5f, h * 0.05f) }
            open(Intent(app, MainActivity::class.java)); pause(4000); big("1_overview")
            open(AppActivity.intent(app, CHROME)); pause(900); big("2_app")
            open(Intent(app, MainActivity::class.java).putExtra("tab", 2)); tap("Data"); pause(700); tap("Filter"); pause(600); tap("By month"); pause(900); tap(nodes().first { it.text?.toString() == "↓ Total" }); pause(600); tap("Received"); pause(1500); big("3_data")
            open(VpnActivity.intent(app, core.vpns.chosen!!.id)); big("4_vpn")
            open(SettingsActivity.page(app, "server")); big("5_dns")
            open(Intent(app, FilterActivity::class.java)); big("6_lists")
            open(Intent(app, MainActivity::class.java).putExtra("tab", 1)); big("7_apps")
            // Status- und Navigationsleiste gibt es am Fernseher nicht, sie werden später abgeschnitten
            shell("wm size 1920x1176"); shell("wm density 320"); pause(3500)
            open(Intent(app, MainActivity::class.java)); pause(4000); big("tv_overview")
            open(Intent(app, MainActivity::class.java).putExtra("tab", 2)); tap("Data"); pause(1200); big("tv_data")
        } finally {
            shell("wm size reset"); shell("wm density reset"); demo("exit"); pause(3000)
            core.vpns.chosen?.let { v -> core.vpns.change(v.id) { it.copy(name = name) }; give(HomeAccess.OFF, v.id, CHROME) }
            core.prefs.dynamicColors = true; core.prefs.theme = 0; core.applyTheme()
            app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags(before); pause(900)
        }
    }

    private fun threads(): Map<String, Long> = File("/proc/self/task").listFiles().orEmpty().mapNotNull { t ->
        try { val l = File(t, "stat").readText(); val f = l.substringAfterLast(')').trim().split(' '); "${l.substringAfter('(').substringBeforeLast(')')}/${t.name}" to (f[11].toLong() + f[12].toLong()) * 10 } catch (_: Exception) { null }
    }.toMap()

    /** Geräte im WLAN müssen Apps weiter erreichen können, sonst findet LocalSend niemanden. */
    private fun reachable() {
        fun check(where: String) {
            val t = shell("dumpsys connectivity trafficcontroller")
            note("$where: ${t.lines().size} Zeilen vom Netzdienst")
            // Eine 0 steht für „von überall“. Erst eine andere Zahl hieße: nur noch Pakete aus dem Tunnel
            val bound = t.lines().filter { "IIF_MATCH" in it && Regex("^\\s*\\d+ .* [1-9]\\d*\\s*$").matches(it) }
            expect(bound.isEmpty(), "$where: Android sperrt keine Pakete aus dem WLAN")
            val way = shell("ip -4 route show table all")
            expect(way.lines().none { "tun" in it && ("default" in it || "0.0.0.0/1 " in it || "192.168.0.0/16" in it || "224.0.0.0" in it) }, "$where: keine Standardroute, kein Multicast im Tunnel")
        }
        check("Sparbetrieb")
        core.prefs.mode = Mode.FULL; Waechter.refresh()
        await("Vollbetrieb", 5000) { Waechter.state?.full == true }
        pause(1200)
        check("Vollbetrieb")
        core.prefs.mode = Mode.AUTO; Waechter.refresh()
        await("Sparbetrieb", 5000) { Waechter.state?.full == false }
    }

    /** Die Sperre von Android selbst: „Verbindungen ohne VPN blockieren“. */
    private fun lockdown() {
        app.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        pause(2500)
        shot("android_vpn")
        tap("Settings")
        pause(1500)
        tap("Always-on VPN")
        pause(1200)
        tap("Block connections without VPN")
        pause(1200)
        shot("android_sperre")
        find("Turn on")?.let { tap("Turn on") }
        pause(2500)
        await("Sperre erkannt, Vollbetrieb", 10_000) { Waechter.state?.locked == true && Waechter.state?.full == true }
        pause(1200)
        expect(!closed(lookup("example.com")), "DNS geht trotz Sperre")
        expect("HTTP/" in http("example.com").head, "Internet geht trotz Sperre")
        if (home != null) expect(Zuhause.HELLO in http("192.168.178.20", 8096).head, "Heimnetz geht trotz Sperre")
        open(Intent(app, MainActivity::class.java))
        shot("sperre_warnung")
        app.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        pause(2000)
        tap("Settings"); pause(1200); tap("Always-on VPN"); pause(2500)
        // Android nimmt der App damit auch das VPN-Recht
        await("Android hat das VPN beendet", 5000) { !Waechter.on }
        shell("cmd statusbar expand-notifications"); pause(1500)
        shot("mitteilung_beendet")
        expect(find("Der Schutz ist aus") != null, "Mitteilung ist da")
        shell("cmd statusbar collapse"); pause(800)
        open(Intent(app, MainActivity::class.java).putExtra("start", true))
        pause(1000)
        find("OK")?.let { tap("OK") }
        await("läuft wieder ohne Sperre", 8000) { Waechter.on && Waechter.state?.locked == false }
        // Ein zweiter Aufruf von außen darf nicht ausschalten
        open(Intent(app, MainActivity::class.java).putExtra("start", true))
        expect(Waechter.on, "Von außen nicht abschaltbar")
        home()
    }

    /** Wie viel tut die App, wenn das Handy in der Tasche liegt? */
    private fun idle() {
        home()
        shell("input keyevent KEYCODE_SLEEP")
        pause(8000)
        fun cpu() = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ').let { it[11].toLong() + it[12].toLong() } * 1000 / Os.sysconf(OsConstants._SC_CLK_TCK)
        val c = cpu()
        val v = switches()
        pause(60_000)
        note("60 s mit dunklem Bildschirm: ${cpu() - c} ms Rechenzeit, ${switches() - v} Aufwachvorgänge")
        note("Speicher: ${android.os.Debug.getPss() / 1024} MB, Fäden: ${Thread.getAllStackTraces().keys.map { it.name }.sorted()}")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        pause(1000)
        expect(!closed(lookup("www.kernel.org")), "Nach der Ruhe geht alles sofort")
    }
    private fun switches() = File("/proc/self/task").listFiles().orEmpty().sumOf { t -> try { File(t, "status").readLines().first { it.startsWith("voluntary") }.substringAfter(':').trim().toLong() } catch (_: Exception) { 0L } }

    private fun monkey() {
        home()
        val r = shell("monkey -p ${app.packageName} -c android.intent.category.LAUNCHER --pct-syskeys 0 --pct-appswitch 5 --throttle 15 --ignore-security-exceptions -s 7 3000")
        pause(1500)
        shot("affe_danach")
        note(r.lines().takeLast(6).joinToString("\n"))
        expect("// CRASH" !in r && "// NOT RESPONDING" !in r, "Kein Absturz bei 3000 Zufallseingaben")
        home()
        if (!Waechter.on) { Waechter.start(app); await("läuft wieder", 8000) { Waechter.on } }
    }

    // --- Netz aus Sicht einer anderen App ------------------------------------------------------

    /** Löst einen Namen als Shell auf, liefert die Adresse oder nichts. */
    private fun lookup(name: String): String {
        val r = shell("ping -n -c 1 -W 1 $name")
        lastPing = r
        return Regex("PING [^ ]+ \\(([0-9.]+)\\)").find(r)?.groupValues?.get(1).orEmpty()
    }
    /** Für Gesperrtes antwortet Kaiki mit 0.0.0.0, was ping als das eigene Gerät versteht. */
    private fun closed(a: String) = a.isEmpty() || a == "0.0.0.0" || a == "127.0.0.1"
    private var lastPing = ""

    private class Reply(val head: String, val bytes: Long, val ms: Long) {
        override fun toString() = "${head.lineSequence().firstOrNull()?.trim()}, $bytes Byte in $ms ms" + if (bytes > 1_000_000) ", ${bytes * 8 / 1000 / maxOf(1, ms)} Mbit/s" else ""
    }
    /** Ruft eine Seite mit dem Netzwerkzeug der Shell ab, also mit deren Rechten. */
    private fun http(host: String, port: Int = 80, path: String = "/", max: Long = 12_000): Reply {
        val t = SystemClock.uptimeMillis()
        val f = ui.executeShellCommandRwe("nc -w 8 $host $port")
        val to = ParcelFileDescriptor.AutoCloseOutputStream(f[1])
        var n = 0L
        var last = 0L
        val head = StringBuilder()
        val reader = Thread {
            try { ParcelFileDescriptor.AutoCloseInputStream(f[0]).use { i -> val b = ByteArray(65536); while (true) { val k = i.read(b); if (k < 0) break; if (n < 2000) head.append(String(b, 0, minOf(k, 2000))); n += k; last = SystemClock.uptimeMillis() } } } catch (_: Exception) {}
        }.apply { start() }
        val errors = Thread { try { ParcelFileDescriptor.AutoCloseInputStream(f[2]).use { val e = String(it.readBytes()); if (n == 0L) head.append(e) } } catch (_: Exception) {} }.apply { start() }
        try { to.write("GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: test\r\nConnection: close\r\n\r\n".toByteArray()); to.flush() } catch (_: Exception) {}
        // Das Werkzeug beendet sich nicht selbst, wenn die Gegenseite fertig ist: Stille nach den Daten heißt fertig
        while (reader.isAlive && SystemClock.uptimeMillis() - t < max && !(last > 0 && SystemClock.uptimeMillis() - last > 1500)) pause(30)
        val ms = (if (last > 0) last else SystemClock.uptimeMillis()) - t
        try { to.close() } catch (_: Exception) {}
        reader.join(1000)
        errors.join(500)
        return Reply(head.toString(), n, ms)
    }

    // --- Werkzeug ------------------------------------------------------------------------------

    private fun note(s: String) = log.appendText(s + "\n")
    private fun pause(ms: Long) = SystemClock.sleep(ms)
    private fun main(block: () -> Unit) = ins.runOnMainSync(block)
    private fun expect(ok: Boolean, what: String) { note((if (ok) "   ja    " else "   NEIN  ") + what); if (!ok) error("Erwartet: $what") }
    private fun await(what: String, max: Long, ok: () -> Boolean) {
        val t = SystemClock.uptimeMillis()
        while (!ok()) { if (SystemClock.uptimeMillis() - t > max) return expect(false, what); pause(50) }
        note("   ja    $what (${SystemClock.uptimeMillis() - t} ms)")
    }

    /** Standard- und Fehlerausgabe zusammen. */
    private fun shell(cmd: String): String {
        val f = ui.executeShellCommandRwe(cmd)
        f[1].close()
        val err = StringBuilder()
        val t = Thread { ParcelFileDescriptor.AutoCloseInputStream(f[2]).use { err.append(String(it.readBytes())) } }.apply { start() }
        val o = ParcelFileDescriptor.AutoCloseInputStream(f[0]).use { String(it.readBytes()) }
        t.join(2000)
        return o + err
    }

    private fun shot(name: String) {
        val b = ui.takeScreenshot() ?: return note("kein Bild: $name")
        // Die möglichen Bilder für die Store-Seite in voller Größe, der Rest nur zum Ansehen
        val part = if (Regex("(hell|dunkel_en)_(bereich.|app|vpn|server|filter|look|oled)").matches(name) || name.startsWith("oled")) 1 else 2
        val s = Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), b.width / part, b.height / part, true)
        File(out, "%02d_%s.png".format(++shots, name)).outputStream().use { s.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(i: Intent) { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); pause(1100) }
    private fun home() { ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); pause(900) }
    @Suppress("unused") private fun resumed(): Activity? { var r: Activity? = null; main { r = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }; return r }

    private fun resumedNow(): Activity? = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    private fun nodes(): List<AccessibilityNodeInfo> {
        val all = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) { if (n == null) return; all += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        walk(ui.rootInActiveWindow)
        return all.filter { it.isVisibleToUser }
    }
    private fun find(text: String) = nodes().firstOrNull { it.text?.toString().equals(text, true) || it.contentDescription?.toString().equals(text, true) }

    private fun tap(n: AccessibilityNodeInfo) {
        val r = Rect().also { n.getBoundsInScreen(it) }
        val t = SystemClock.uptimeMillis()
        send(t, MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY()); pause(40); send(t, MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY()); pause(200)
    }
    private fun tap(text: String) {
        var n: AccessibilityNodeInfo? = null
        for (i in 0..19) { n = find(text); if (n != null) break; pause(200) }
        val r = Rect()
        (n ?: error("Nicht auf dem Bildschirm: $text. Zu sehen: " + nodes().mapNotNull { it.text ?: it.contentDescription }.take(40))).getBoundsInScreen(r)
        val t = SystemClock.uptimeMillis()
        send(t, MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY())
        pause(40)
        send(t, MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY())
        pause(200)
    }

    private fun swipeUp() {
        val t = SystemClock.uptimeMillis()
        send(t, MotionEvent.ACTION_DOWN, w * 0.5f, h * 0.75f)
        for (i in 1..20) { send(t, MotionEvent.ACTION_MOVE, w * 0.5f, h * (0.75f - 0.5f * i / 20)); pause(10) }
        // Kurz halten, damit die Liste nicht weiterschießt
        pause(150); send(t, MotionEvent.ACTION_MOVE, w * 0.5f, h * 0.25f - 1); pause(50)
        send(t, MotionEvent.ACTION_UP, w * 0.5f, h * 0.25f - 1)
        pause(700)
    }
    private fun scrollTo(text: String) { for (i in 0..14) { if (find(text) != null) return; swipeUp() } }

    private fun send(down: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        ui.injectInputEvent(e, true)
        e.recycle()
    }

    companion object {
        /** Zum schnellen Prüfen einzelner Schritte, leer heißt alle. */
        private val ONLY = emptySet<String>()
        /** Die Kommandozeile ist für Android eine eigene App mit Internetrecht und damit die ideale Versuchsperson. */
        const val CHROME = "com.android.chrome"
        const val SHELL = "com.android.shell"
        /** Das Testpaket selbst. */
        val OTHER: String get() = InstrumentationRegistry.getInstrumentation().context.packageName
        /** Feste Adresse eines schnellen Webservers, der kein DNS anbietet: upload.wikimedia.org. */
        const val FIX = "185.15.59.240"
        val BIG = listOf("proof.ovh.net" to "/files/10Mb.dat", "speedtest.tele2.net" to "/10MB.zip", "speedtest.belwue.net" to "/100M", "ipv4.download.thinkbroadband.com" to "/10MB.zip")
        val ADS = listOf("ad.doubleclick.net", "pagead2.googlesyndication.com", "static.ads-twitter.com", "ads.yahoo.com")
        val NAMES = listOf("www.heise.de", "www.golem.de", "www.tagesschau.de", "www.mozilla.org", "www.python.org", "www.kotlinlang.org", "www.gnu.org", "www.ietf.org", "www.w3.org", "www.openssl.org")
    }
}

/** Sucht die erste Liste unterhalb einer Ansicht. */
private fun findList(v: android.view.View): android.widget.ListView? {
    if (v is android.widget.ListView) return v
    if (v !is android.view.ViewGroup) return null
    for (i in 0 until v.childCount) {
        val hit = findList(v.getChildAt(i))
        if (hit != null) return hit
    }
    return null
}
