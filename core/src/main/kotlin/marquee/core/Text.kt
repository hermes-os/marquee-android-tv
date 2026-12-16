package marquee.core

import java.security.MessageDigest

/**
 * Text rules every surface shares: the desktop's normalized text, its
 * franchise key and browse order, the holiday score, a stable hash and the
 * runtime label. Ported from marquee-roku `components/lib/Text.brs`.
 */
object Text {
    private val accentFold: Map<Char, String> = buildMap {
        "àáâãäåāÀÁÂÃÄÅ".forEach { put(it, "a") }
        "çć¢Ç".forEach { put(it, "c") }
        "èéêëēÈÉÊË".forEach { put(it, "e") }
        "ìíîïīÌÍÎÏ".forEach { put(it, "i") }
        "ñÑ".forEach { put(it, "n") }
        "òóôõöøōÒÓÔÕÖØ".forEach { put(it, "o") }
        "ùúûüūÙÚÛÜ".forEach { put(it, "u") }
        "ýÿÝ".forEach { put(it, "y") }
        "æÆ".forEach { put(it, "ae") }
        put('ß', "ss")
    }
    private val nonAlnum = Regex("[^a-z0-9]+")
    private val holidayWord = Regex("christmas|xmas|holiday|santa|claus|noel|hanukkah|chanukah|kwanzaa|thanksgiving|halloween")
    private val holidayFilm = Regex("home alone|elf|scrooged|polar express|miracle on 34th street|its a wonderful life|nightmare before christmas")
    private val familyRules = listOf(
        "kingsman" to "kingsman", "harrypotter" to "harry potter", "starwars" to "star wars",
        "missionimpossible" to "mission impossible", "fastfurious" to "fast furious",
        "jurassicpark" to "jurassic", "jurassicworld" to "jurassic",
        "lordoftherings" to "middle earth", "thehobbit" to "middle earth",
        "spiderman" to "spider man", "spiderverse" to "spider man", "darkknight" to "batman",
        "batman" to "batman", "xmen" to "x men", "avengers" to "avengers",
        "guardiansofthegalaxy" to "guardians of the galaxy",
    )

    /** Lowercase and fold the common Latin accents to their base letter. */
    fun fold(value: String): String {
        val s = value.lowercase()
        if (s.all { it.code < 0x80 }) return s
        val out = StringBuilder(s.length)
        for (ch in s) out.append(accentFold[ch] ?: ch.toString())
        return out.toString()
    }

    /** Folded, lowercased, every run of non-alphanumerics one space, trimmed. */
    fun norm(value: String?): String {
        if (value == null) return ""
        return nonAlnum.replace(fold(value), " ").trim()
    }

    fun tokens(normalized: String): List<String> =
        if (normalized.isEmpty()) emptyList() else normalized.split(' ').filter { it.isNotEmpty() }

    /** The franchise family of a normalized title; "" when it has none of its own. */
    fun franchiseKeyOf(normalizedTitle: String): String {
        val tokens = tokens(normalizedTitle)
        if (tokens.isEmpty()) return ""
        val compact = tokens.joinToString("")
        for ((needle, family) in familyRules) if (compact.contains(needle)) return family
        val meaningful = tokens.filter { it != "a" && it != "an" && it != "the" }
        if (meaningful.isEmpty()) return ""
        if (meaningful[0].length >= 5) return meaningful[0]
        if (meaningful.size >= 2) return meaningful[0] + " " + meaningful[1]
        return ""
    }

    fun franchiseKey(title: String): String = franchiseKeyOf(norm(title))

    fun pad(n: Long, width: Int): String = (if (n < 0) 0 else n).toString().padStart(width, '0')

    /**
     * The browse order (franchise family, then year with an unknown year last,
     * then title) as one string that sorts by code unit.
     */
    fun browseKeyOf(normalizedTitle: String, title: String, year: Int, franchise: String): String {
        val family = franchise.ifEmpty { normalizedTitle }
        val y = if (year <= 0 || year > 9999) 9999 else year
        return family + '\u0001' + pad(y.toLong(), 4) + '\u0001' + title.lowercase()
    }

    /** 32-bit FNV-1a over the string's UTF-8 bytes. */
    fun stableHash(value: String): Long {
        var h = 2166136261L
        for (b in value.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xFF)
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        return h
    }

    /** A value in (0, 1) fixed by the text. */
    fun stableUnit(value: String): Double = ((stableHash(value) % 1000000L).toDouble() + 1.0) / 1000001.0

    /** 100 for a holiday word in the haystack, 86 for a named holiday film in the title, else 0. */
    fun holidayScoreOf(normalizedTitle: String, hay: String): Int = when {
        holidayWord.containsMatchIn(hay) -> 100
        holidayFilm.containsMatchIn(normalizedTitle) -> 86
        else -> 0
    }

    /** "1h 52m" / "47m" from whole seconds; empty when unknown. */
    fun runtimeLabel(seconds: Int): String {
        if (seconds <= 0) return ""
        val total = seconds / 60
        return if (total >= 60) "${total / 60}h ${total % 60}m" else "${total}m"
    }

    /** "1:02:03" / "4:05" for a position in seconds. */
    fun clock(seconds: Long): String {
        val s = if (seconds < 0) 0 else seconds
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    fun sha1Hex(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** Catalog identity: a title's id never depends on where the files are or which server sent them. */
object Identity {
    private val titleYear = Regex("^(.*) \\((\\d{4})\\)$")

    fun sha8(s: String): String = Text.sha1Hex(s).substring(0, 8)
    fun movieId(folder: String): String = sha8("movie:" + folder.lowercase())
    fun showId(folder: String): String = sha8("TV/$folder")
    fun episodeId(showFolder: String, season: Int, episode: Int): String =
        sha8("ep:" + showFolder.lowercase() + ":" + season + ":" + episode)

    data class TitleYear(val title: String, val year: Int)

    /** "Title (1994)" -> ("Title", 1994). */
    fun parseTitleYear(name: String): TitleYear {
        val m = titleYear.matchEntire(name) ?: return TitleYear(name, 0)
        return TitleYear(m.groupValues[1], m.groupValues[2].toInt())
    }

    /** parseTitleYear backwards. */
    fun folderName(title: String, year: Int): String = if (year > 0) "$title ($year)" else title

    fun isJunkName(name: String): Boolean = name.startsWith(".")
}
