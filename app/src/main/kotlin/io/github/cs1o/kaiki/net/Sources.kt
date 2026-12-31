package io.github.cs1o.kaiki.net

/**
 * Woher eine Filterliste kommt. HaGeZi legt seine Listen an mehreren Stellen ab, weil GitHub sein Konto schon mehrmals
 * gesperrt hat, zuletzt am 31.12.2026. Fällt eine Stelle aus, nimmt die App die nächste.
 */
object Sources {
    /** Die Stellen nennt HaGeZi selbst. Überall liegen dieselben Ordner. Die erste wird alle paar Stunden neu gebaut, die anderen täglich. */
    private val HAGEZI = listOf(
        "https://hagezi-mirror.dnsbunker.org/",
        "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/",
        "https://codeberg.org/hagezi/mirror2/raw/branch/main/dns-blocklists/",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/",
    )
    /** Frühere Adressen, die Nutzer selbst eingetragen haben können. */
    private val OLD = listOf("https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/", "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@main/")

    fun hagezi(path: String) = HAGEZI[0] + path

    /** Alle Adressen für dieselbe Liste, die beste zuerst. Bei anderen Listen nur die eine. */
    fun of(url: String): List<String> {
        val base = (HAGEZI + OLD).firstOrNull { url.startsWith(it) } ?: return listOf(url)
        return HAGEZI.map { it + url.removePrefix(base) }
    }
}
