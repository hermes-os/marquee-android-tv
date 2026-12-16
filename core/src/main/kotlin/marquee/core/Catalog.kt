package marquee.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The catalog a library source publishes: what the DLNA scan reads from the
 * server's folders, or what a /api/v1 server reports, in one shape. It is
 * cached whole (SQLite on the TV) so a cold start shows it at once and an
 * unreachable server never empties the library.
 *
 * URL fields are paths on [Catalog.root] ("" when the title has no such
 * file), an absolute URL, or for a /api/v1 server's pictures
 * "mqart:<rid>:<kind>" (fetched with the device token). A /api/v1 title's
 * video is its stream path without credentials.
 */
@Serializable
data class Catalog(
    val v: Int = VERSION,
    /** "dlna" or "api". */
    val src: String = "dlna",
    val sig: String = "",
    val size: Int = 0,
    val root: String = "",
    val server: CatalogServer = CatalogServer(),
    val movies: List<CatalogMovie> = emptyList(),
    val shows: List<CatalogShow> = emptyList(),
    /** A /api/v1 server's delta cursor. */
    val cursor: String = "",
    /** The server said part of its library is offline right now. */
    val partial: Boolean = false,
) {
    companion object {
        const val VERSION = 5
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        fun decode(text: String?): Catalog? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.v == VERSION }
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    /** Changes whenever anything the screens show or play changes; independent of the server's address. */
    fun signature(): String = Identity.sha8(json.encodeToString(SigBody.serializer(), SigBody(movies, shows)))

    fun withSignature(): Catalog = copy(sig = signature())

    @Serializable
    private data class SigBody(val m: List<CatalogMovie>, val s: List<CatalogShow>)
}

@Serializable
data class CatalogServer(val udn: String = "", val name: String = "", val location: String = "")

/** What a source knows of a title beyond its files (a /api/v1 server reports these). */
@Serializable
data class Facts(
    val overview: String = "",
    val cast: List<String> = emptyList(),
    val director: String = "",
    /** Rating out of 10, -1 unknown. */
    val rating: Double = -1.0,
    val votes: Int = 0,
    /** Runtime in minutes, 0 unknown. */
    val runtime: Int = 0,
    val popularity: Double = 0.0,
    val keywords: List<String> = emptyList(),
    val collection: String = "",
)

@Serializable
data class CatalogMovie(
    val id: String,
    val title: String,
    val year: Int = 0,
    /** The genre folder under MOVIES/, or the server's category. */
    val genre: String = "",
    val video: String = "",
    val fmt: String = "mp4",
    val poster: String = "",
    val fanart: String = "",
    val srt: String = "",
    /** File date, epoch seconds; 0 unknown. */
    val mt: Long = 0,
    /** The server's own id ("" for DLNA). */
    val rid: String = "",
    /** The server's maturity, -1 none. */
    val smat: Int = -1,
    val cert: String = "",
    val gen: List<String> = emptyList(),
    val facts: Facts? = null,
    /** The file's length in seconds as the server measured it, 0 unknown. */
    val len: Int = 0,
)

@Serializable
data class CatalogShow(
    val id: String,
    val title: String,
    val year: Int = 0,
    val poster: String = "",
    val fanart: String = "",
    val seasons: List<CatalogSeason> = emptyList(),
    val rid: String = "",
    val smat: Int = -1,
    val gen: List<String> = emptyList(),
    val facts: Facts? = null,
)

@Serializable
data class CatalogSeason(val n: Int, val eps: List<CatalogEpisode>)

@Serializable
data class CatalogEpisode(
    val id: String,
    val s: Int,
    val e: Int,
    val title: String,
    val video: String = "",
    val fmt: String = "mp4",
    val thumb: String = "",
    val srt: String = "",
    val mt: Long = 0,
    val rid: String = "",
    val smat: Int = -1,
    val overview: String = "",
    /** The file's length in seconds as the server measured it, 0 unknown. */
    val len: Int = 0,
)

/** The one place catalog paths become URLs. */
object CatalogUrls {
    fun join(cat: Catalog, rel: String): String = when {
        rel.isEmpty() -> ""
        rel.startsWith("http://", true) || rel.startsWith("https://", true) -> rel
        rel.startsWith(ART_SCHEME) -> rel
        else -> cat.root + rel
    }

    const val ART_SCHEME = "mqart:"

    /** "mqart:<rid>:<kind>" -> "<server>/api/v1/artwork/<rid>/<kind>"; other URLs unchanged. */
    fun resolveArt(url: String, serverUrl: String): String {
        if (!url.startsWith(ART_SCHEME)) return url
        val parts = url.removePrefix(ART_SCHEME).split(':')
        if (parts.size != 2) return ""
        return "$serverUrl/api/v1/artwork/${parts[0]}/${parts[1]}"
    }
}
