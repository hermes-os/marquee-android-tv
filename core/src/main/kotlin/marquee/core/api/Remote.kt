package marquee.core.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import marquee.core.Catalog
import marquee.core.CatalogEpisode
import marquee.core.CatalogMovie
import marquee.core.CatalogSeason
import marquee.core.CatalogServer
import marquee.core.CatalogShow
import marquee.core.Facts
import marquee.core.Identity
import marquee.core.Library
import marquee.core.Watch
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.str(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
internal fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
internal fun JsonElement?.int(): Int = num()?.toInt() ?: 0
internal fun JsonElement?.long(): Long = num()?.toLong() ?: 0
internal fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
internal fun JsonElement?.isPresent(): Boolean = this != null && this !is JsonNull

/**
 * Marquee's media API (/api/v1) as the TV reads it: a server's catalog turned
 * into the TV's own catalog, and watch state both ways. Two servers speak it
 * and differ in places; both are read:
 *   marquee-server  health { server, api }, capabilities { kind, scope },
 *                   titles with show_id/show_title and a shows list,
 *                   added_at, unavailable_sources, watch entries keyed "id".
 *   tape-machine    health { server, api_version }, capabilities { server,
 *                   scope: { restricted } }, titles with identity (the
 *                   library folders) and show { id, name, year, folder },
 *                   modified_at, library_available, watch entries keyed "title_id".
 * Every title gets the TV's own path-free id from its folder names, so watch
 * progress follows it between the home DLNA server and the same library over
 * Tailscale; the server's own id stays as `rid`.
 * Ported from marquee-roku `components/lib/Remote.brs`.
 */
object Remote {
    /** "marquee-server", "tape-machine", or "" (not /api/v1). */
    fun serverKind(json: JsonElement?): String {
        val o = json.obj() ?: return ""
        val kind = o["kind"].str().ifEmpty { o["server"].str() }
        if (kind == "marquee-server" || kind == "tape-machine") return kind
        if (o["api"].int() == 1 || o["api_version"].int() == 1) return "marquee-server"
        return ""
    }

    fun serverTitle(kind: String) = when (kind) {
        "tape-machine" -> "Tape Machine"
        "marquee-server" -> "Marquee server"
        else -> "Media server"
    }

    /** "kids" when the server limits the device to Kids titles. */
    fun scope(scope: JsonElement?): String {
        if (scope.str() == "kids") return "kids"
        if (scope.obj()?.get("restricted").bool() == true) return "kids"
        return "full"
    }

    /** ISO 8601 / RFC 3339 -> epoch seconds; 0 when absent or unreadable. */
    fun isoSecs(text: String?): Long {
        val s = text?.trim() ?: return 0
        if (s.length < 19) return 0
        val v = runCatching { OffsetDateTime.parse(s).toEpochSecond() }.getOrNull()
            ?: runCatching { Instant.parse(s).epochSecond }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s.substring(0, 19)).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
            ?: 0
        return v.coerceAtLeast(0)
    }

    fun isoText(secs: Long): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").format(Instant.ofEpochSecond(secs).atOffset(ZoneOffset.UTC))

    /** A title's maturity as the server judges it: 0 kids .. 3 adult, -1 unknown. */
    fun maturity(t: JsonObject): Int {
        if (t["maturity_level"].isPresent()) {
            val lvl = t["maturity_level"].int()
            if (lvl in 0..3) return lvl
        }
        return when (t["maturity"].str()) {
            "kids" -> 0
            "family" -> 1
            "teen" -> 2
            "adult" -> 3
            else -> -1
        }
    }

    /** How the TV opens a container: as it is, or through the server's conversion ("hls"). */
    fun format(container: String): String = when (container.lowercase()) {
        "mkv" -> "mkv"
        "mp4", "m4v", "mov", "", "webm" -> "mp4"
        else -> "hls"
    }

    private fun art(t: JsonObject, rid: String, kind: String): String =
        if (t["artwork"].obj()?.get(kind).bool() == true) "mqart:$rid:$kind" else ""

    private fun subs(t: JsonObject, rid: String): String =
        if (t["subtitles"].arr()?.isEmpty() == true) "" else "/api/v1/subtitles/$rid"

    private fun genres(list: JsonElement?): List<String> = list.arr()?.map { it.str() }?.filter { it.isNotEmpty() }?.take(8) ?: emptyList()

    private fun modified(t: JsonObject): String = t["added_at"].str().ifEmpty { t["modified_at"].str() }

    /** The file's length in seconds, 0 unknown. */
    private fun length(t: JsonObject): Int = (t["duration_ms"].long() / 1000).toInt().coerceAtLeast(0)

    private fun facts(t: JsonObject): Facts? {
        val cast = t["cast"].arr()?.mapNotNull { c -> c.obj()?.get("name")?.str() ?: c.str().takeIf { it.isNotEmpty() } }?.filter { it.isNotEmpty() } ?: emptyList()
        val f = Facts(
            overview = t["overview"].str(),
            cast = cast,
            director = t["director"].str(),
            rating = t["rating"].num() ?: -1.0,
            votes = t["vote_count"].int(),
            runtime = (t["duration_ms"].long() / 60000).toInt(),
            popularity = t["popularity"].num() ?: 0.0,
            keywords = genres(t["keywords"]),
            collection = t["collection"].str(),
        )
        return if (f == Facts()) null else f
    }

    /** A /api/v1 catalog response -> the TV's catalog (signed). */
    fun catalog(json: JsonElement?, serverUrl: String, serverName: String): Catalog {
        val o = json.obj()
        val showInfo = HashMap<String, JsonObject>()
        o?.get("shows").arr()?.forEach { sh -> sh.obj()?.let { showInfo[it["id"].str()] = it } }
        var partial = o?.get("library_available").bool() == false || o?.get("unavailable_sources").int() > 0
        val movies = ArrayList<CatalogMovie>()
        val seenMovies = HashSet<String>()
        class ShowRec(val id: String, val rid: String, val title: String, val year: Int, val poster: String, val fanart: String, val gen: List<String>) {
            var smat = -1
            val bySeason = sortedMapOf<Int, MutableList<CatalogEpisode>>()
            val seen = HashSet<String>()
        }
        val shows = LinkedHashMap<String, ShowRec>()
        for (el in o?.get("titles").arr() ?: emptyList()) {
            val t = el.obj() ?: continue
            val rid = t["id"].str()
            if (rid.isEmpty()) continue
            if (t["available"].bool() == false) partial = true
            val ident = t["identity"].obj() ?: JsonObject(emptyMap())
            when (t["kind"].str()) {
                "movie" -> {
                    val folder = ident["movie_folder"].str().ifEmpty { Identity.folderName(t["title"].str(), t["year"].int()) }
                    var ty = Identity.parseTitleYear(folder)
                    if (ty.year == 0 && t["year"].int() > 0) ty = Identity.TitleYear(t["title"].str(), t["year"].int())
                    val id = Identity.movieId(folder)
                    if (!seenMovies.add(id)) continue
                    val genre = t["category"].str().ifEmpty { t["genres"].arr()?.firstOrNull().str() }
                    movies += CatalogMovie(
                        id = id, rid = rid, title = ty.title, year = ty.year, genre = genre,
                        video = "/api/v1/stream/$rid", fmt = format(t["container"].str()),
                        poster = art(t, rid, "poster"), fanart = art(t, rid, "fanart"), srt = subs(t, rid),
                        mt = isoSecs(modified(t)), smat = maturity(t), cert = t["certification"].str(),
                        gen = genres(t["genres"]), facts = facts(t), len = length(t),
                    )
                }
                "episode" -> {
                    val show = t["show"].obj() ?: JsonObject(emptyMap())
                    val showRid = show["id"].str().ifEmpty { t["show_id"].str() }
                    val info = showInfo[showRid]
                    var folder = show["folder"].str().ifEmpty { ident["show_folder"].str() }
                    if (folder.isEmpty()) {
                        val name = t["show_title"].str().ifEmpty { show["name"].str() }
                        var year = t["year"].int()
                        if (info != null && info["year"].int() > 0) year = info["year"].int()
                        if (show["year"].int() > 0) year = show["year"].int()
                        folder = Identity.folderName(name, year)
                    }
                    val s = if (t["season"].isPresent()) t["season"].int() else ident["season"].int()
                    val e = if (t["episode"].isPresent()) t["episode"].int() else ident["episode"].int()
                    val sid = Identity.showId(folder)
                    val rec = shows.getOrPut(sid) {
                        val ty = Identity.parseTitleYear(folder)
                        val (poster, fanart) = when {
                            showRid.isEmpty() -> "" to ""
                            info != null -> art(info, showRid, "poster") to art(info, showRid, "fanart")
                            else -> "mqart:$showRid:poster" to "mqart:$showRid:fanart"
                        }
                        ShowRec(sid, showRid, ty.title, ty.year, poster, fanart, genres(info?.get("genres")))
                    }
                    val smat = maturity(t)
                    if (smat > rec.smat) rec.smat = smat
                    val id = Identity.episodeId(folder, s, e)
                    if (!rec.seen.add(id)) continue
                    rec.bySeason.getOrPut(s) { ArrayList() } += CatalogEpisode(
                        id = id, rid = rid, s = s, e = e, title = t["episode_title"].str().ifEmpty { "Episode $e" },
                        video = "/api/v1/stream/$rid", fmt = format(t["container"].str()), thumb = art(t, rid, "thumb"),
                        srt = subs(t, rid), mt = isoSecs(modified(t)), smat = smat, overview = t["episode_overview"].str(),
                        len = length(t),
                    )
                }
            }
        }
        val showList = shows.values.map { r ->
            CatalogShow(
                id = r.id, rid = r.rid, title = r.title, year = r.year, poster = r.poster, fanart = r.fanart, smat = r.smat, gen = r.gen,
                seasons = r.bySeason.map { (n, eps) -> CatalogSeason(n, eps.sortedBy { it.e }) },
            )
        }.sortedBy { it.title.lowercase() }
        val size = movies.size + showList.sumOf { sh -> sh.seasons.sumOf { it.eps.size } }
        return Catalog(
            src = "api", size = size, root = serverUrl, server = CatalogServer("api:$serverUrl", serverName, serverUrl),
            movies = movies.sortedBy { it.title.lowercase() }, shows = showList, cursor = o?.get("cursor").str(),
            partial = partial,
        ).withSignature()
    }

    /** A delta (full: false) that changes nothing. */
    fun unchanged(json: JsonElement?): Boolean {
        val o = json.obj() ?: return false
        if (o["full"].bool() != false) return false
        return (o["titles"].arr()?.isEmpty() ?: true) && (o["removed"].arr()?.isEmpty() ?: true)
    }

    data class Counts(val movies: Int, val shows: Int, val episodes: Int)

    fun counts(json: JsonElement?): Counts {
        var movies = 0
        var episodes = 0
        val shows = HashSet<String>()
        for (el in json.obj()?.get("titles").arr() ?: emptyList()) {
            val t = el.obj() ?: continue
            when (t["kind"].str()) {
                "movie" -> movies++
                "episode" -> {
                    episodes++
                    shows += t["show"].obj()?.get("id").str().ifEmpty { t["show_id"].str() }
                }
            }
        }
        return Counts(movies, shows.size, episodes)
    }

    // ---------- watch state ----------

    /** The server's watch entries under the TV's ids; titles the TV does not hold are left out. */
    fun watchIn(json: JsonElement?, byRid: Map<String, String>): Map<String, Watch> {
        val out = HashMap<String, Watch>()
        for (el in json.obj()?.get("entries").arr() ?: emptyList()) {
            val e = el.obj() ?: continue
            val rid = e["id"].str().ifEmpty { e["title_id"].str() }
            val id = byRid[rid] ?: continue
            val t = isoSecs(e["updated_at"].str())
            if (t <= 0) continue
            val w = e["watched"].bool() == true
            out[id] = Watch(if (w) 0 else (e["position_ms"].long() / 1000).toInt(), (e["duration_ms"].long() / 1000).toInt(), w, t)
        }
        return out
    }

    /** Records as server entries, keyed both ways (Tape Machine's title_id and Marquee's id). */
    fun watchOut(records: Map<String, Watch>, rids: Map<String, String>): List<JsonObject> =
        records.mapNotNull { (id, v) ->
            val rid = rids[id] ?: return@mapNotNull null
            if (v.t <= 0) return@mapNotNull null
            buildJsonObject {
                put("id", rid)
                put("title_id", rid)
                put("position_ms", v.p.toLong() * 1000)
                put("duration_ms", v.d.toLong() * 1000)
                put("watched", v.w)
                put("updated_at", isoText(v.t))
            }
        }

    class PushBatch(val records: Map<String, Watch>, val rids: Map<String, String>)

    /**
     * What the TV has to send: records of titles the server holds and the
     * profile may see ([visible]), changed since last sent ([sent]: id -> time
     * sent, updated here), at most [limit]. A title above the profile's level
     * stays out: Tape Machine refuses a restricted profile's whole batch for one.
     */
    fun pushBatch(ws: Map<String, Watch>, lib: Library, visible: Set<String>, sent: MutableMap<String, Long>, limit: Int): PushBatch {
        val records = LinkedHashMap<String, Watch>()
        val rids = HashMap<String, String>()
        for ((id, v) in ws) {
            val it = lib.byId[id] ?: continue
            if (id !in visible || it.rid.isEmpty() || v.t <= 0) continue
            val prev = sent[id]
            if (prev != null && prev >= v.t) continue
            records[id] = v
            rids[id] = it.rid
            sent[id] = v.t
            if (records.size >= limit) break
        }
        return PushBatch(records, rids)
    }

    /** Which of a server's profiles keeps a TV profile's progress: the one of the same name (any case). */
    fun profileFor(json: JsonElement?, name: String): String {
        for (el in json.obj()?.get("profiles").arr() ?: emptyList()) {
            val p = el.obj() ?: continue
            if (p["name"].str().trim().equals(name.trim(), ignoreCase = true)) return p["id"].str()
        }
        return ""
    }
}
