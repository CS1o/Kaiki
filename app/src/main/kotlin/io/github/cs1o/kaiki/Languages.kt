package io.github.cs1o.kaiki

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** Sprache der App. Ab Android 13 verwaltet sie das System, davor merkt sie sich die App selbst. */
object Languages {
    /** Muss zu res/xml/locales.xml und den Ordnern values-… passen. */
    val TAGS = listOf("en", "de", "es", "fr", "it", "pt", "nl", "pl", "tr", "ru", "ar", "hi", "id", "ja", "ko", "zh-CN")

    /** Name in der Sprache selbst, damit man sie auch in einer fremden Oberfläche findet. */
    fun name(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        return (if (tag.contains('-')) l.getDisplayName(l) else l.getDisplayLanguage(l)).replaceFirstChar { it.titlecase(l) }
    }

    /** Leer bedeutet: wie das System. */
    fun current(c: Context): String {
        val tag = if (Build.VERSION.SDK_INT >= 33) c.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags() else c.core.prefs.language
        if (tag.isEmpty()) return ""
        val first = tag.substringBefore(',')
        return TAGS.firstOrNull { it == first } ?: TAGS.firstOrNull { it.substringBefore('-') == first.substringBefore('-') } ?: ""
    }

    /** Liefert true, wenn der Aufrufer seine Oberfläche selbst neu aufbauen muss. */
    fun choose(c: Context, tag: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            c.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
            return false
        }
        c.core.prefs.language = tag
        return true
    }

    /** Texte in der Sprache der App, auch in Diensten. Die laufen sonst in der Systemsprache. */
    fun of(c: Context): Context {
        val tag = current(c)
        return fit(if (tag.isEmpty()) c else speak(c, tag))
    }

    /**
     * Kann die App die Systemsprache nicht, zeigt Android die englischen Grundtexte. Datum, Uhrzeit und Mehrzahl kämen
     * aber weiter in der Systemsprache. Hier wird beides eins. en-GB, weil die meisten Länder 24 Stunden zählen.
     * Der Umweg über forLanguageTag gleicht Indonesisch an, das je nach Android-Version „id“ oder „in“ heißt.
     */
    private fun fit(c: Context) =
        if (c.resources.configuration.locales[0].language == Locale.forLanguageTag(c.getString(R.string.lang)).language) c else speak(c, "en-GB")
    private fun speak(c: Context, tag: String): Context = c.createConfigurationContext(Configuration(c.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) })

    /** Legt die Sprache über den Kontext eines Fensters. Eine gewählte Sprache kennt ab Android 13 schon das System. */
    fun wrap(base: Context): Context {
        val tag = if (Build.VERSION.SDK_INT >= 33) "" else base.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("language", "").orEmpty()
        return fit(if (tag.isEmpty()) base else speak(base, tag))
    }
}
