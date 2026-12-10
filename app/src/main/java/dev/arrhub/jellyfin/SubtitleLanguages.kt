package dev.arrhub.jellyfin

/**
 * Languages offered for automatic subtitles. [code] is the ISO 639-2 code Jellyfin and its subtitle
 * providers use; [aliases] are other spellings found in files (bibliographic vs terminology codes, 2-letter codes).
 */
data class SubLanguage(val code: String, val name: String, val aliases: Set<String> = emptySet()) {
    fun matches(tag: String?): Boolean {
        val t = tag?.trim()?.lowercase() ?: return false
        return t == code || t in aliases || t == name.lowercase()
    }
}

object SubtitleLanguages {
    val all: List<SubLanguage> = listOf(
        SubLanguage("eng", "English", setOf("en", "en-us", "en-gb")),
        SubLanguage("spa", "Spanish", setOf("es", "es-es", "es-mx", "es-419")),
        SubLanguage("fre", "French", setOf("fra", "fr", "fr-fr", "fr-ca")),
        SubLanguage("ger", "German", setOf("deu", "de")),
        SubLanguage("ita", "Italian", setOf("it")),
        SubLanguage("por", "Portuguese", setOf("pt", "pt-br", "pt-pt", "pob")),
        SubLanguage("dut", "Dutch", setOf("nld", "nl")),
        SubLanguage("swe", "Swedish", setOf("sv")),
        SubLanguage("nor", "Norwegian", setOf("nob", "nno", "no", "nb")),
        SubLanguage("dan", "Danish", setOf("da")),
        SubLanguage("fin", "Finnish", setOf("fi")),
        SubLanguage("pol", "Polish", setOf("pl")),
        SubLanguage("cze", "Czech", setOf("ces", "cs")),
        SubLanguage("hun", "Hungarian", setOf("hu")),
        SubLanguage("rum", "Romanian", setOf("ron", "ro")),
        SubLanguage("gre", "Greek", setOf("ell", "el")),
        SubLanguage("tur", "Turkish", setOf("tr")),
        SubLanguage("rus", "Russian", setOf("ru")),
        SubLanguage("ukr", "Ukrainian", setOf("uk")),
        SubLanguage("ara", "Arabic", setOf("ar")),
        SubLanguage("heb", "Hebrew", setOf("he")),
        SubLanguage("hin", "Hindi", setOf("hi")),
        SubLanguage("tha", "Thai", setOf("th")),
        SubLanguage("vie", "Vietnamese", setOf("vi")),
        SubLanguage("ind", "Indonesian", setOf("id")),
        SubLanguage("chi", "Chinese", setOf("zho", "zh", "zh-cn", "zh-tw", "chs", "cht")),
        SubLanguage("jpn", "Japanese", setOf("ja")),
        SubLanguage("kor", "Korean", setOf("ko")),
    )

    fun byCode(code: String?): SubLanguage = all.firstOrNull { it.matches(code) } ?: all.first()

    /** Display name for a stream's language tag, or null when it's unknown. */
    fun nameOf(tag: String?): String? = all.firstOrNull { it.matches(tag) }?.name
}
