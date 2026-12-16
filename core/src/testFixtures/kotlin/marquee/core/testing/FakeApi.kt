package marquee.core.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Collections

/**
 * A stand-in for Marquee's media API (/api/v1), in the two dialects the real
 * servers speak, serving the fixture library:
 *   "marquee"  marquee-server: ids "m-"/"e-"/"s-" + 16 hex, show_id/show_title
 *              and a shows list, added_at, unavailable_sources, watch entries
 *              keyed "id"; pairing starts without a token.
 *   "tape"     tape-machined: ids "m_"/"e_"/"s_" + 24 hex, `identity` (the
 *              library folders), show {id, name, year, folder}, category,
 *              modified_at, library_available, watch entries keyed
 *              "title_id" (a PUT with an entry without one is refused whole);
 *              only the owner makes pairing codes.
 * Ported from marquee-roku `tests/mock_api.py`.
 */
class FakeApiServer(private val lib: FixtureLibrary, val dialect: String = "tape", val name: String = "Living Room") : AutoCloseable {
    companion object {
        val KIDS_GENRES = setOf("Family", "Kids")
        val KIDS_SHOWS = setOf("Bluey (2018)")
        /** The one title the Marquee dialect has a length for ([MOVIE_MS]): played on the desktop. */
        const val PLAYED_ON_DESKTOP = "The Matrix"
        const val MOVIE_MS = 5_400_000L
        private val rng = SecureRandom()
        fun token(prefix: String = "mq_") = prefix + (1..40).map { "abcdefghijklmnopqrstuvwxyz0123456789"[rng.nextInt(36)] }.joinToString("")
    }

    class Title(
        val id: String, val kind: String, val folder: String, val genre: String, val path: String, val size: Long, val date: String,
        val kids: Boolean, val poster: Boolean, val fanart: Boolean, val thumb: Boolean, val srt: Boolean,
        val showId: String = "", val season: Int = 0, val episode: Int = 0, val episodeTitle: String = "",
    )

    class ShowInfo(val id: String, val folder: String, val name: String, val year: Int, val poster: Boolean, val fanart: Boolean, val kids: Boolean)

    data class Request(val method: String, val pathAndQuery: String, val headers: Map<String, String>)

    val titles = LinkedHashMap<String, Title>()
    val shows = LinkedHashMap<String, ShowInfo>()
    val tokens = Collections.synchronizedMap(HashMap<String, String>())
    val codes = Collections.synchronizedMap(HashMap<String, Pair<String, String>>())
    private val tickets = Collections.synchronizedMap(HashMap<String, String>())
    val watch = mapOf("p1" to Collections.synchronizedMap(LinkedHashMap<String, JsonObject>()), "p2" to Collections.synchronizedMap(LinkedHashMap<String, JsonObject>()))
    val profiles = listOf("p1" to ("Main" to "adult"), "p2" to ("Kids" to "kids"))
    @Volatile var loading = false
    /** Half the library's disk is unplugged. */
    @Volatile var offlineHalf = false
    /** Answer every request as a gateway whose server is down (a tunnel). */
    @Volatile var gatewayDown = false
    val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
    var lastCode = ""
    private val epoch = token("")
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}"

    private fun hash(prefix: String, vararg parts: String): String {
        val sep = if (dialect == "tape") "\u0000" else "|"
        val hex = MessageDigest.getInstance("SHA-256").digest(parts.joinToString(sep).toByteArray()).joinToString("") { "%02x".format(it) }
        return if (dialect == "tape") "${prefix}_${hex.take(24)}" else "$prefix-${hex.take(16)}"
    }

    private fun titleYear(name: String): Pair<String, Int> {
        val m = Regex("^(.*) \\((\\d{4})\\)$").matchEntire(name) ?: return name to 0
        return m.groupValues[1] to m.groupValues[2].toInt()
    }

    init {
        val byDir = lib.files.groupBy { it.path.substringBeforeLast('/') }
        for (f in lib.files) {
            val parts = f.path.split('/')
            val ext = f.path.substringAfterLast('.')
            if (ext != "mp4" && ext != "mkv") continue
            val dirFiles = byDir[f.path.substringBeforeLast('/')]!!.map { it.path.substringAfterLast('/') }
            val base = parts.last().substringBeforeLast('.')
            val i = parts.indexOf("MOVIES")
            if (i >= 0 && parts.size == i + 4) {
                val genre = parts[i + 1]
                val folder = parts[i + 2]
                // The largest video in the folder is the movie.
                val biggest = byDir[f.path.substringBeforeLast('/')]!!.filter { it.path.endsWith(".mp4") || it.path.endsWith(".mkv") }.maxBy { it.size }
                if (biggest != f) continue
                val id = hash("m", "movie", folder.lowercase().replace(Regex("\\s+"), " "))
                titles[id] = Title(id, "movie", folder, genre, f.path, f.size, f.date, genre in KIDS_GENRES,
                    "poster.jpg" in dirFiles, "fanart.jpg" in dirFiles, false, "$base.srt" in dirFiles)
                continue
            }
            val t = parts.indexOf("TV")
            if (t >= 0 && parts.size == t + 4) {
                val show = parts[t + 1]
                val m = Regex("S(\\d+)\\s*E(\\d+)", RegexOption.IGNORE_CASE).find(base) ?: Regex("(\\d{1,2})x(\\d{2,3})").find(base) ?: continue
                val s = m.groupValues[1].toInt()
                val e = m.groupValues[2].toInt()
                if (!parts[t + 2].lowercase().startsWith("season")) continue
                val fold = show.lowercase()
                val sid = hash("s", "show", fold)
                val showFiles = byDir["${parts.take(t + 2).joinToString("/")}"]?.map { it.path.substringAfterLast('/') } ?: emptyList()
                val (sn, sy) = titleYear(show)
                if (sid !in shows) shows[sid] = (ShowInfo(sid, show, sn, sy, "poster.jpg" in showFiles, "fanart.jpg" in showFiles, show in KIDS_SHOWS))
                val id = hash("e", "episode", fold, s.toString(), e.toString())
                titles[id] = Title(id, "episode", show, "", f.path, f.size, f.date, show in KIDS_SHOWS, false, false, "$base.jpg" in dirFiles,
                    "$base.srt" in dirFiles, sid, s, e, "Episode title $e")
            }
        }
        server.createContext("/") { ex -> runCatching { handle(ex) }.onFailure { respond(ex, 500, "{}".toByteArray(), "application/json") } }
        server.start()
    }

    fun visible(scope: String): List<Title> {
        var items = titles.values.sortedBy { it.id }
        if (offlineHalf) items = items.take(items.size / 2)
        return items.filter { scope == "full" || it.kids }
    }

    private fun iso(date: String): String =
        Instant.ofEpochSecond(LocalDateTime.parse(date).toEpochSecond(ZoneOffset.UTC)).toString().replace("Z", ".000Z")

    private fun subs(t: Title): JsonArray = buildJsonArray {
        if (!t.srt) return@buildJsonArray
        add(
            if (dialect == "tape") buildJsonObject { put("id", "t0"); put("language", "en"); put("label", "English"); put("forced", false); put("format", "srt") }
            else buildJsonObject { put("index", 0); put("language", "en"); put("label", "English"); put("format", "srt"); put("vtt", "0.vtt") },
        )
    }

    fun titleJson(t: Title): JsonObject = buildJsonObject {
        val maturity = if (t.kids) "kids" else "adult"
        val container = t.path.substringAfterLast('.')
        put("id", t.id)
        put("kind", t.kind)
        put("container", container)
        // The file's length, as the real servers give it: Tape Machine's catalog
        // has none; Marquee's has one only for a file played on the desktop
        // (here The Matrix) and 0 for every other.
        if (dialect != "tape") put("duration_ms", if (t.kind == "movie" && titleYear(t.folder).first == PLAYED_ON_DESKTOP) MOVIE_MS else 0L)
        putJsonObject("artwork") { put("poster", t.poster); put("fanart", t.fanart); put("thumb", t.thumb) }
        if (t.kind == "movie") {
            val (title, year) = titleYear(t.folder)
            put("title", title)
            put("sort_title", title.lowercase())
            if (dialect == "tape") {
                put("year", if (year > 0) JsonPrimitive(year) else JsonNull)
                putJsonObject("identity") { put("movie_folder", t.folder) }
                put("category", t.genre)
                put("genres", buildJsonArray { add(JsonPrimitive(t.genre)) })
                put("certification", JsonNull)
                put("maturity", maturity)
                put("size_bytes", t.size)
                put("modified_at", iso(t.date))
                put("subtitles", subs(t))
            } else {
                put("year", year)
                put("added_at", iso(t.date))
                put("genres", buildJsonArray { add(JsonPrimitive(t.genre)) })
                put("maturity", maturity)
                put("maturity_level", if (t.kids) 0 else 3)
                put("available", true)
                put("overview", "A film from the fixture library.")
                put("rating", 7.1)
            }
        } else {
            val show = shows[t.showId]!!
            put("season", t.season)
            put("episode", t.episode)
            put("episode_title", t.episodeTitle)
            put("title", show.name)
            if (dialect == "tape") {
                put("year", if (show.year > 0) JsonPrimitive(show.year) else JsonNull)
                putJsonObject("identity") { put("show_folder", show.folder); put("season", t.season); put("episode", t.episode) }
                putJsonObject("show") { put("id", show.id); put("name", show.name); put("year", if (show.year > 0) JsonPrimitive(show.year) else JsonNull); put("folder", show.folder) }
                put("maturity", maturity)
                put("modified_at", iso(t.date))
                put("subtitles", subs(t))
            } else {
                put("year", show.year)
                put("added_at", iso(t.date))
                put("maturity", maturity)
                put("maturity_level", if (t.kids) 0 else 3)
                put("available", true)
                put("show_id", show.id)
                put("show_title", show.name)
            }
        }
    }

    fun catalog(scope: String, cursor: String?): JsonObject {
        val vis = visible(scope)
        val current = "$epoch.${vis.size}"
        if (cursor == current) return buildJsonObject { put("cursor", current); put("full", false); put("titles", JsonArray(emptyList())); put("removed", JsonArray(emptyList())) }
        return buildJsonObject {
            put("cursor", current)
            put("full", true)
            put("titles", JsonArray(vis.map { titleJson(it) }))
            put("removed", JsonArray(emptyList()))
            if (dialect == "tape") {
                put("library_available", !offlineHalf)
            } else {
                put("unavailable_sources", if (offlineHalf) 1 else 0)
                val seen = LinkedHashMap<String, JsonObject>()
                for (t in vis) if (t.kind == "episode") {
                    val s = shows[t.showId]!!
                    seen[s.id] = buildJsonObject {
                        put("id", s.id); put("title", s.name); put("year", s.year)
                        putJsonObject("artwork") { put("poster", s.poster); put("fanart", s.fanart) }
                    }
                }
                put("shows", JsonArray(seen.values.toList()))
            }
        }
    }

    fun makeCode(scope: String = "full"): String {
        val code = "%06d".format(rng.nextInt(1_000_000))
        codes[code] = token("") to scope
        lastCode = code
        return code
    }

    fun addToken(scope: String = "full"): String = token().also { tokens[it] = scope }

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, type: String, extra: Map<String, String> = emptyMap()) {
        ex.responseHeaders.add("Content-Type", type)
        extra.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        if (ex.requestMethod == "HEAD") ex.sendResponseHeaders(code, -1) else {
            ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
        }
        ex.close()
    }

    private fun send(ex: HttpExchange, code: Int, json: JsonElement, extra: Map<String, String> = emptyMap()) =
        respond(ex, code, json.toString().toByteArray(), "application/json", extra)

    private fun error(ex: HttpExchange, code: Int, what: String, message: String) =
        send(ex, code, buildJsonObject { put("error", what); put("message", message) })

    private fun handle(ex: HttpExchange) {
        val method = ex.requestMethod
        val uri = ex.requestURI
        requests += Request(method, uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: ""), ex.requestHeaders.mapValues { it.value.joinToString(",") })
        if (gatewayDown) {
            respond(ex, 502, "<html>Bad Gateway</html>".toByteArray(), "text/html")
            return
        }
        val q = (uri.rawQuery ?: "").split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        val raw = ex.requestBody.readBytes()
        val path = uri.path
        if (!path.startsWith("/api/v1/")) return error(ex, 404, "not_found", "No such route")
        val parts = path.removePrefix("/api/v1/").split('/').filter { it.isNotEmpty() }
        val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
        var scope = if (auth.startsWith("Bearer ")) tokens[auth.substring(7)] else null
        if (parts == listOf("health")) {
            return send(ex, 200, if (dialect == "tape") buildJsonObject { put("status", "ok"); put("server", "tape-machine"); put("api_version", 1) }
            else buildJsonObject { put("status", "ok"); put("server", "marquee-server"); put("api", 1); put("version", "3.9") })
        }
        val body = if (raw.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        if (parts == listOf("pair", "start") && method == "POST") {
            if (dialect == "tape" && scope != "full") return error(ex, 401, "unauthorized", "Sign in with a valid token")
            val code = makeCode((body["scope"] as? JsonPrimitive)?.content ?: "full")
            return send(ex, 200, buildJsonObject { put("pairing_id", codes[code]!!.first); put("expires_in", 300); put("code_length", 6); put("scope", "full"); put("approval", "server-console") })
        }
        if (parts == listOf("pair", "claim") && method == "POST") {
            val pair = codes.remove((body["code"] as? JsonPrimitive)?.content ?: "") ?: return error(ex, 401, "wrong_code", "That code is wrong or has expired")
            val tok = addToken(pair.second)
            return if (dialect == "tape") {
                val restricted = pair.second == "kids"
                send(ex, 200, buildJsonObject {
                    put("token", tok); put("device_id", "d_1")
                    putJsonObject("scope") { put("kind", if (restricted) "profile" else "admin"); put("restricted", restricted); put("cloud", !restricted) }
                })
            } else send(ex, 200, buildJsonObject { put("token", tok); put("token_type", "Bearer"); put("scope", pair.second); put("device_id", "d1") })
        }
        // Stream routes take a ticket in place of the header.
        if (parts.firstOrNull() == "stream" && parts.size >= 2 && (method == "GET" || method == "HEAD") && q.containsKey("ticket")) {
            if (tickets[q["ticket"]] != parts[1]) return error(ex, 401, "unauthorized", "Bad ticket")
            scope = "full"
        }
        if (scope == null) return error(ex, 401, "unauthorized", "Sign in with a valid token")
        if (loading && parts == listOf("catalog")) return send(ex, 503, buildJsonObject { put("error", "library_loading"); put("message", "Reading the library") }, mapOf("Retry-After" to "5"))
        if (parts == listOf("capabilities")) {
            return send(ex, 200, if (dialect == "tape") buildJsonObject {
                put("server", "tape-machine"); put("version", "0.9.0"); put("api_version", 1); put("direct_play", true); put("hls", true); put("cloud_library", true)
                putJsonObject("scope") { put("kind", "admin"); put("restricted", scope == "kids"); put("cloud", scope != "kids") }
            } else buildJsonObject {
                put("server", "marquee-server"); put("kind", "marquee-server"); put("name", name); put("api", 1); put("version", "3.9"); put("hls", true)
                put("cloud_library", false); put("scope", scope); put("library_ready", true)
            })
        }
        if (parts == listOf("catalog")) return send(ex, 200, catalog(scope, q["cursor"]))
        if (parts == listOf("profiles")) {
            return send(ex, 200, buildJsonObject {
                put("profiles", JsonArray(profiles.filter { scope == "full" || it.second.second == "kids" }.map { (id, p) ->
                    buildJsonObject { put("id", id); put("name", p.first); put("maturity", p.second) }
                }))
            })
        }
        if (parts.size == 3 && parts[0] == "profiles" && parts[2] == "watch-state") {
            val store = watch[parts[1]] ?: return error(ex, 404, "profile_not_found", "No such profile")
            val key = if (dialect == "tape") "title_id" else "id"
            if (method == "PUT") {
                val entries = body["entries"]!!.jsonArray.map { it.jsonObject }
                if (dialect == "tape" && entries.any { (it["title_id"] as? JsonPrimitive)?.isString != true }) return error(ex, 422, "bad_request", "missing field `title_id`")
                val kidsProfile = profiles.first { it.first == parts[1] }.second.second == "kids"
                if (dialect == "tape" && kidsProfile && entries.any { titles[it["title_id"]!!.jsonPrimitive.content]?.kids != true }) return error(ex, 404, "not_found", "Not found")
                for (e in entries) {
                    val tid = (e[key] as? JsonPrimitive)?.content ?: continue
                    if (tid !in titles) continue
                    val cur = store[tid]
                    val upd = e["updated_at"]!!.jsonPrimitive.content
                    if (cur == null || upd > cur["updated_at"]!!.jsonPrimitive.content) {
                        store[tid] = buildJsonObject {
                            put(key, tid)
                            put("position_ms", e["position_ms"]!!.jsonPrimitive.longOrNull ?: 0)
                            put("duration_ms", e["duration_ms"]!!.jsonPrimitive.longOrNull ?: 0)
                            put("watched", e["watched"]!!.jsonPrimitive.booleanOrNull ?: false)
                            put("updated_at", upd)
                        }
                    }
                }
            }
            return send(ex, 200, buildJsonObject { put("profile_id", parts[1]); put("entries", JsonArray(store.values.toList())) })
        }
        var title = if (parts.size > 1) titles[parts[1]] else null
        if (title != null && scope == "kids" && !title.kids) title = null
        var show = if (parts.size > 1) shows[parts[1]] else null
        if (show != null && scope == "kids" && !show.kids) show = null
        if (parts[0] == "artwork" && parts.size == 3) {
            val has = when (parts[2]) {
                "poster" -> title?.poster ?: show?.poster
                "fanart" -> title?.fanart ?: show?.fanart
                "thumb" -> title?.thumb
                else -> null
            }
            return if (has == true) respond(ex, 200, byteArrayOf(-1, -40, -1, -32) + "jpeg".toByteArray(), "image/jpeg") else error(ex, 404, "not_found", "No artwork")
        }
        if (parts[0] == "subtitles" && title != null) {
            if (parts.size == 2) return send(ex, 200, buildJsonObject { put("id", title.id); put("subtitles", subs(title)) })
            if (parts.size == 3 && title.srt && parts[2] in setOf("t0.srt", "0.srt")) return respond(ex, 200, "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray(), "application/x-subrip")
            if (parts.size == 3 && title.srt && parts[2] in setOf("t0.vtt", "0.vtt")) return respond(ex, 200, "WEBVTT\n\n00:01.000 --> 00:02.000\nHello\n".toByteArray(), "text/vtt")
        }
        if (parts[0] == "stream" && title != null) {
            if (parts.size == 3 && parts[2] == "ticket" && method == "POST") {
                val ticket = token("")
                tickets[ticket] = title.id
                return if (dialect == "tape") send(ex, 200, buildJsonObject {
                    put("ticket", ticket); put("expires_at", "1970-01-01T00:00:00.000Z")
                    put("direct_url", "/api/v1/stream/${title.id}?ticket=$ticket"); put("hls_url", "/api/v1/stream/${title.id}/hls/master.m3u8?ticket=$ticket")
                }) else send(ex, 200, buildJsonObject { put("ticket", ticket); put("expires_in", 21600); put("stream_url", "/api/v1/stream/${title.id}?ticket=$ticket") })
            }
            if (parts.size == 2) return file(ex, title)
            if (parts.size == 4 && parts[2] == "hls") return respond(ex, 200, "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray(), "application/vnd.apple.mpegurl")
        }
        error(ex, 404, "not_found", "Not found")
    }

    /** The "file": [size] bytes, served with ranges. */
    private fun file(ex: HttpExchange, t: Title) {
        val total = minOf(t.size, 64_000L).toInt()
        val data = ByteArray(total) { (it % 251).toByte() }
        val range = ex.requestHeaders.getFirst("Range")
        val m = range?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) }
        if (m != null) {
            val start = m.groupValues[1].toInt()
            val end = m.groupValues[2].toIntOrNull() ?: (total - 1)
            if (start >= total) return respond(ex, 416, ByteArray(0), "video/mp4", mapOf("Content-Range" to "bytes */$total"))
            return respond(ex, 206, data.copyOfRange(start, minOf(end, total - 1) + 1), "video/mp4",
                mapOf("Accept-Ranges" to "bytes", "Content-Range" to "bytes $start-${minOf(end, total - 1)}/$total"))
        }
        respond(ex, 200, data, "video/mp4", mapOf("Accept-Ranges" to "bytes"))
    }

    override fun close() = server.stop(0)
}
