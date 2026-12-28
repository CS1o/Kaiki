package io.github.cs1o.kaiki.screen

import android.app.Activity
import io.github.cs1o.kaiki.Languages
import io.github.cs1o.kaiki.R
import io.github.cs1o.kaiki.core
import io.github.cs1o.kaiki.ui.Cards
import io.github.cs1o.kaiki.ui.Popup

/** Die Liste der Einstellungen im Hauptfenster. Was dahinter liegt, zeigt SettingsActivity. */
class SettingsHome(private val a: Activity, private val c: Cards) {
    fun fill() {
        val prefs = a.core.prefs
        fun sub(icon: Int, id: String, text: CharSequence) = c.entry(icon, SettingsActivity.TITLES[id]!!, text) { a.startActivity(SettingsActivity.page(a, id)) }
        c.section()
        sub(R.drawable.ic_sliders, SettingsActivity.MODE, a.getString(listOf(R.string.mode_auto, R.string.mode_save, R.string.mode_full)[prefs.mode.ordinal]))
        sub(R.drawable.ic_list, SettingsActivity.LOG, SettingsActivity.days(a)[SettingsActivity.KEEP.indexOf(prefs.keepLog).coerceAtLeast(0)])
        c.section()
        sub(R.drawable.ic_palette, SettingsActivity.LOOK, a.getString(R.string.look_text))
        c.entry(R.drawable.ic_globe, R.string.language, Languages.current(a).let { if (it.isEmpty()) a.getString(R.string.language_system) else Languages.name(it) }) { language() }
        sub(R.drawable.ic_settings, SettingsActivity.SYSTEM, a.getString(R.string.system_text))
        c.section()
        sub(R.drawable.ic_link, SettingsActivity.PLACES, a.getString(R.string.places_text))
        c.entry(R.drawable.ic_info, R.string.about, a.getString(R.string.about_text, a.packageManager.getPackageInfo(a.packageName, 0).versionName)) { about() }
    }

    private fun language() {
        val tags = listOf("") + Languages.TAGS
        Popup(a).setTitle(R.string.language).setSingleChoiceItems(tags.map { if (it.isEmpty()) a.getString(R.string.language_system) else Languages.name(it) }.toTypedArray(), tags.indexOf(Languages.current(a))) { d, i ->
            d.dismiss()
            if (Languages.choose(a, tags[i])) a.recreate()
        }.show()
    }

    /** Wem was gehört. Die eigene Lizenz und die der Kotlin-Bibliothek müssen mitgeliefert werden. */
    private fun about() {
        Popup(a).setTitle(R.string.about).setMessage(a.getString(R.string.credits) + "\n\n" + a.getString(R.string.credits_amnezia)).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.licenses) { _, _ -> Popup(a).setTitle(R.string.licenses).setMessage(listOf("LICENSE.txt", "Apache-2.0.txt").joinToString("\n\n\n") { f -> a.assets.open(f).bufferedReader().use { it.readText() } }).setPositiveButton(android.R.string.ok, null).show() }.show()
    }
}
