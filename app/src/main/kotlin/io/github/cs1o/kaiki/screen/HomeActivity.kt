package io.github.cs1o.kaiki.screen

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.data.Vpn
import io.github.cs1o.kaiki.data.Vpns
import io.github.cs1o.kaiki.net.Cidr
import io.github.cs1o.kaiki.net.WgConfig
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.MATCH
import io.github.cs1o.kaiki.ui.Popup
import io.github.cs1o.kaiki.ui.Toggle
import io.github.cs1o.kaiki.ui.WRAP
import io.github.cs1o.kaiki.ui.ask
import io.github.cs1o.kaiki.ui.column
import io.github.cs1o.kaiki.ui.dp
import io.github.cs1o.kaiki.ui.field
import io.github.cs1o.kaiki.ui.isTv
import io.github.cs1o.kaiki.ui.label
import io.github.cs1o.kaiki.ui.toast
import io.github.cs1o.kaiki.vpn.Waechter

/** Gemeinsames Einlesen von WireGuard-Profilen: aus einer Datei, der Zwischenablage oder einem QR-Code. */
abstract class ImportScreen : Screen() {
    protected lateinit var cards: Cards
    protected lateinit var scroll: ScrollView

    protected fun frame(title: String) {
        header(title)
        val list = column { setPadding(dp(16), 0, dp(16), dp(32)) }
        cards = Cards(this, p, list)
        scroll = ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
        body.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    protected fun sources(title: Int) {
        cards.section(title)
        cards.entry(R.drawable.ic_folder, R.string.from_file, getString(R.string.from_file_text)) { result(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_FILE) }
        cards.entry(R.drawable.ic_paste, R.string.from_clipboard, getString(R.string.from_clipboard_text)) { paste() }
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) cards.entry(R.drawable.ic_qr, R.string.from_qr, getString(R.string.from_qr_text)) { scan() }
        // Fernseher haben oft weder Dateiauswahl noch Zwischenablage. Die Fernbedienung im Handy kann aber Text einfügen
        if (isTv) cards.entry(R.drawable.ic_paste, R.string.from_text, getString(R.string.from_text_text)) { ask(R.string.from_text, "[Interface]", "", 6) { if (it.isNotBlank()) import(it, "") } }
        cards.note(R.string.amnezia_hint)
    }

    /** Ein lesbares Profil ist da. [name] ist ein Vorschlag und kann leer sein. */
    protected abstract fun take(text: String, cfg: WgConfig, name: String)

    protected fun import(text: String, name: String) {
        val cfg = try { WgConfig.parse(text) } catch (e: WgConfig.Problem) {
            Popup(this).setTitle(R.string.profile_bad).setMessage(getString(R.string.profile_bad_text, e.text)).setPositiveButton(android.R.string.ok, null).show(); return
        }
        take(text, cfg, name)
    }
    protected fun summary(cfg: WgConfig) = getString(R.string.profile_use_text, cfg.peers.joinToString { "${it.host}:${it.port}" }, cfg.homeNets.joinToString().ifEmpty { "–" })

    /** Steht im Profil nur „alles“, hilft die eigene Adresse beim Raten. */
    protected fun guess(cfg: WgConfig): String = if (cfg.homeNets.isNotEmpty()) "" else
        (cfg.dns.map { Cidr(it, 24) } + cfg.addresses.filter { !it.v6 }.map { Cidr(it.address, 24) }).firstOrNull { !it.v6 && it.isPrivate() }?.network()?.toString().orEmpty()

    /** Aus „buero.conf“ wird „buero“. */
    private fun fileName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) { null }.orEmpty().substringBeforeLast('.')

    protected fun paste() {
        val t = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (t.isBlank()) toast(R.string.clipboard_empty) else import(t, "")
    }

    /** QR-Code-Apps, die ein Ergebnis zurückgeben, werden direkt benutzt. Sonst hilft die Kamera-App. */
    protected fun scan() {
        val i = Intent("com.google.zxing.client.android.SCAN").putExtra("SCAN_MODE", "QR_CODE_MODE")
        if (i.resolveActivity(packageManager) != null) return result(i, REQ_QR)
        Popup(this).setTitle(R.string.from_qr).setMessage(R.string.qr_help)
            .setPositiveButton(R.string.open_camera) { _, _ -> try { startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) } catch (_: ActivityNotFoundException) { toast(R.string.app_missing) } }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    @Suppress("DEPRECATION")
    private fun result(i: Intent, code: Int) = try { startActivityForResult(i, code) } catch (_: ActivityNotFoundException) {
        // Ohne die Dateiauswahl von Android hilft vielleicht ein Dateimanager
        try { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), code) } catch (_: ActivityNotFoundException) { toast(R.string.app_missing) }
    }

    @Deprecated("Ohne Zusatzbibliothek gibt es dafür keinen Ersatz")
    override fun onActivityResult(request: Int, code: Int, data: Intent?) {
        if (code != RESULT_OK || data == null) return
        if (request == REQ_QR) data.getStringExtra("SCAN_RESULT")?.let { import(it, "") } else data.data?.let { read(it) }
    }

    protected fun read(uri: Uri) = try {
        val b = contentResolver.openInputStream(uri)!!.use { s -> val o = ByteArray(65536); var n = 0; while (n < o.size) { val r = s.read(o, n, o.size - n); if (r < 0) break; n += r }; o.copyOf(n) }
        import(String(b), fileName(uri))
    } catch (_: Exception) { toast(R.string.read_failed) }

    companion object {
        private const val REQ_FILE = 1
        private const val REQ_QR = 2
    }
}

/** Alle VPN-Verbindungen. Höchstens eine ist eingeschaltet. */
class HomeActivity : ImportScreen() {
    private val refresh = { draw() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        frame(getString(R.string.vpns))
        if (state == null) incoming(intent)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); incoming(i) }
    override fun onResume() { super.onResume(); core.watch(refresh); draw() }
    override fun onPause() { super.onPause(); core.unwatch(refresh) }

    /** Eine andere App teilt ein Profil: als Text aus einer QR-Code-App oder als Datei. */
    private fun incoming(i: Intent) {
        if (i.action == Intent.ACTION_SEND) {
            val text = i.getStringExtra(Intent.EXTRA_TEXT)
            if (text != null) return import(text, "")
            @Suppress("DEPRECATION") (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { read(it) }
        } else if (i.action == Intent.ACTION_VIEW) i.data?.let { read(it) }
    }

    private fun draw() {
        val y = scroll.scrollY
        cards.clear()
        val all = core.vpns.all
        if (all.isEmpty()) cards.note(R.string.home_intro)
        else {
            cards.section()
            all.forEach(::row)
            cards.note(R.string.vpns_note)
        }
        sources(if (all.isEmpty()) R.string.read_profile else R.string.add_vpn)
        cards.shape()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun row(v: Vpn) {
        val on = core.vpns.active?.id == v.id
        val switch = Toggle(this, p, on)
        // Der Schalter schaltet, der Rest der Zeile öffnet die Einzelheiten
        val hold = FrameLayout(this).apply {
            setPadding(0, dp(8), 0, dp(8))
            addView(switch)
            contentDescription = v.name
            stateDescription = getString(if (on) R.string.on else R.string.off)
            setOnClickListener { switch.on = !switch.on; core.vpns.turn(v.id, switch.on) }
        }
        cards.line(v.name, (if (on) status(this) else getString(R.string.vpn_row_off, v.servers)) + if (v.apps.isEmpty()) "" else " · " + resources.getQuantityString(R.plurals.apps, v.apps.size, v.apps.size), cards.badge(R.drawable.ic_home, on), hold) { startActivity(VpnActivity.intent(this, v.id)) }
    }

    override fun take(text: String, cfg: WgConfig, name: String) {
        val f = field(p, getString(R.string.vpn_name)).apply { setText(name.ifEmpty { if (core.vpns.all.isEmpty()) getString(R.string.vpn_first_name) else cfg.peers[0].host }); setSelection(this.text.length) }
        val view = column {
            setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(label(getString(R.string.vpn_name), 13f, this@HomeActivity.p.textDim).apply { setPaddingRelative(dp(4), 0, 0, dp(4)) })
            addView(f, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        Popup(this).setTitle(R.string.profile_use).setMessage(summary(cfg)).setView(view)
            .setPositiveButton(R.string.use) { _, _ ->
                val busy = core.vpns.active != null
                val v = core.vpns.put(Vpn(Vpns.newId(), f.text.toString(), text, guess(cfg)))
                // Läuft schon eine andere, entscheidet der Nutzer, wann gewechselt wird
                if (busy) toast(R.string.vpn_added_off, v.name) else core.vpns.turn(v.id, true)
                draw()
                startActivity(PickActivity.intent(this, v.id))
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        /** Zustand der eingeschalteten Verbindung. */
        fun status(c: Context): String {
            if (c.core.vpns.all.isEmpty()) return c.getString(R.string.not_set_up)
            if (!Waechter.on || c.core.vpns.active == null) return c.getString(R.string.off)
            if (Waechter.state?.outside?.atHome == true) return c.getString(R.string.at_home)
            val p = Waechter.engine?.wireGuard?.peers?.firstOrNull() ?: return c.getString(R.string.starting)
            return c.getString(if (p.alive) R.string.connected else if (p.connecting) R.string.connecting else R.string.sleeping)
        }
        /** Für die Übersicht: Name und Zustand in einer Zeile. */
        fun short(c: Context): String = c.core.vpnName()?.let { "$it · ${status(c)}" } ?: c.getString(if (c.core.vpns.all.isEmpty()) R.string.not_set_up else R.string.vpn_none_on)
    }
}
