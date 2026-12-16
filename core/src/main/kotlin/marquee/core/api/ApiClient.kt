package marquee.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import marquee.core.Pairing
import marquee.core.Redact
import marquee.core.SavedServer
import marquee.core.ServerAddress
import marquee.core.Watch
import marquee.core.dlna.Dlna
import marquee.core.net.Http
import marquee.core.net.HttpResponse
import marquee.core.net.NetLog
import java.net.URLEncoder

/** A /api/v1 server as requests address it: [url] may carry a tunnel's path prefix; [tok] "" before pairing. */
data class ApiServer(val url: String, val tok: String, val profile: String = "") {
    override fun toString() = "ApiServer(url=$url, tok=${if (tok.isEmpty()) "" else "[redacted]"}, profile=$profile)"
}

class ApiResponse(val code: Int, val json: JsonElement?, val ms: Long, val body: ByteArray) {
    val reached get() = code > 0
}

/**
 * The network side of Marquee's media API: requests with the device token,
 * pairing, the connection test, stream tickets, subtitles and watch state.
 * Every call blocks; callers run it on an IO dispatcher. The token travels
 * only in the Authorization header. Log lines carry the method, the path
 * without its query, the status and the time; never a token or a ticket.
 * Ported from marquee-roku `components/Api.brs`.
 */
class ApiClient(private val http: Http, private val log: NetLog = NetLog.NONE) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
    }

    fun call(srv: ApiServer, method: String, path: String, body: JsonElement? = null, timeoutMs: Int = 15_000): ApiResponse {
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        if (srv.tok.isNotEmpty()) headers["Authorization"] = "Bearer " + srv.tok
        if (srv.profile.isNotEmpty()) headers["X-Marquee-Profile"] = srv.profile
        var bytes: ByteArray? = null
        if (body != null) {
            headers["Content-Type"] = "application/json"
            bytes = body.toString().toByteArray(Charsets.UTF_8)
        } else if (method == "POST" || method == "PUT") {
            headers["Content-Type"] = "application/json"
            bytes = "{}".toByteArray()
        }
        val r = http.request(srv.url + "/api/v1" + path, method, bytes, headers, timeoutMs)
        log.line("API: $method ${Redact.url(path)} -> ${r.code} ms=${r.ms}")
        val text = r.text.trim()
        val parsed = if (text.startsWith("{") || text.startsWith("[")) runCatching { json.parseToJsonElement(text) }.getOrNull() else null
        // A gateway's error without the API's own answer (a tunnel whose server is down) is "could not reach".
        val code = if ((r.code == 502 || r.code == 503 || r.code == 504) && parsed !is JsonObject) HttpResponse.UNREACHABLE else r.code
        return ApiResponse(code, parsed, r.ms, r.body)
    }

    /** The server's own sentence for an error, without anything secret in it. */
    fun errorText(r: ApiResponse, secrets: Collection<String> = emptyList()): String {
        val o = r.json.obj() ?: return ""
        val err = o["error"]
        val msg = err.obj()?.let { it["message"].str().ifEmpty { it["code"].str() } }
            ?: o["message"].str().ifEmpty { err.str() }
        return Redact.text(msg, secrets)
    }

    // ---------- the connection test ----------

    data class Probe(
        val reach: Boolean = false,
        /** "api", "dlna" or "". */
        val kind: String = "",
        val server: String = "",
        val name: String = "",
        val version: String = "",
        /** "ok", "needed", "refused" or "". */
        val auth: String = "",
        val scope: String = "",
        val cloud: Boolean = false,
        val hls: Boolean = false,
        val movies: Int = -1,
        val shows: Int = -1,
        val episodes: Int = -1,
        val ms: Long = -1,
        val error: String = "",
    )

    /** Can the TV reach the server, what is it, is the TV paired, how big is its library, how quickly it answered. */
    fun probe(rec: SavedServer): Probe {
        var out = Probe()
        val srv = ApiServer(rec.url, rec.tok)
        if (!rec.url.lowercase().endsWith(".xml")) {
            val h = call(ApiServer(rec.url, ""), "GET", "/health", timeoutMs = 8000)
            if (h.reached) out = out.copy(reach = true, ms = h.ms)
            val kind = Remote.serverKind(h.json)
            if (h.code == 200 && kind.isNotEmpty()) {
                out = out.copy(kind = "api", server = kind, version = h.json.obj()?.get("version").str())
                if (rec.tok.isEmpty()) return out.copy(auth = "needed")
                val c = call(srv, "GET", "/capabilities", timeoutMs = 8000)
                if (c.code == 401) return out.copy(auth = "refused")
                if (c.code != 200) return out.copy(error = errorText(c).ifEmpty { "The server answered ${c.code}." })
                val co = c.json.obj()
                out = out.copy(
                    auth = "ok", name = co?.get("name").str(), scope = Remote.scope(co?.get("scope")),
                    version = co?.get("version").str().ifEmpty { out.version },
                    cloud = co?.get("cloud_library").bool() == true, hls = co?.get("hls").bool() == true,
                )
                val cat = call(srv, "GET", "/catalog", timeoutMs = 30_000)
                if (cat.code == 200) {
                    val n = Remote.counts(cat.json)
                    out = out.copy(movies = n.movies, shows = n.shows, episodes = n.episodes)
                } else if (cat.code == 503) {
                    out = out.copy(error = "The server is still reading its library.")
                }
                return out
            }
        }
        // Not /api/v1: a DLNA server reached by its address?
        val started = System.nanoTime()
        val d = Dlna.describe(http, ServerAddress.dlnaLocation(rec.url))
        if (d != null) {
            return out.copy(reach = true, kind = "dlna", server = "dlna", name = d.name, ms = (System.nanoTime() - started) / 1_000_000, auth = "ok")
        }
        val host = ServerAddress.hostLabel(rec.url)
        return if (!out.reach) out.copy(error = "No answer from $host.")
        else out.copy(error = "$host answered, but it is not a Marquee or DLNA media server.")
    }

    // ---------- pairing ----------

    data class PairStart(val started: Boolean, val pairingId: String, val code: Int)

    /** Asks the server for a pairing code (Marquee's server shows it on its console; Tape Machine's owner makes one). */
    fun pairStart(url: String, device: String): PairStart {
        val r = call(ApiServer(url, ""), "POST", "/pair/start", buildJsonObject { put("device_name", device); put("scope", "full") }, 10_000)
        if (r.code == 200 && r.json is JsonObject) return PairStart(true, r.json["pairing_id"].str(), r.code)
        return PairStart(false, "", r.code)
    }

    data class PairClaim(val ok: Boolean, val tok: String, val scope: String, val error: String) {
        override fun toString() = "PairClaim(ok=$ok, tok=${if (tok.isEmpty()) "" else "[redacted]"}, scope=$scope, error=$error)"
    }

    /** Trades a 6-digit code for the device token. */
    fun pairClaim(url: String, code: String, pairingId: String, device: String): PairClaim {
        val body = buildJsonObject {
            put("code", code)
            put("device_name", device)
            if (pairingId.isNotEmpty()) put("pairing_id", pairingId)
        }
        val r = call(ApiServer(url, ""), "POST", "/pair/claim", body, 10_000)
        val o = r.json.obj()
        val tok = o?.get("token").str()
        if (r.code == 200 && Pairing.tokenOk(tok)) return PairClaim(true, tok, Remote.scope(o?.get("scope")), "")
        val msg = when {
            !r.reached -> "No answer from ${ServerAddress.hostLabel(url)}."
            r.code == 401 || r.code == 400 -> "That code is wrong or has expired."
            r.code == 410 -> "That code has expired. Start pairing again."
            r.code == 429 -> "Too many tries. Wait a minute, then try again."
            else -> "That code did not work."
        }
        return PairClaim(false, "", "", msg)
    }

    // ---------- catalog ----------

    sealed class CatalogFetch {
        data class Full(val json: JsonElement) : CatalogFetch()
        object Unchanged : CatalogFetch()
        object Loading : CatalogFetch()
        object Unauthorized : CatalogFetch()
        object Unreachable : CatalogFetch()
        data class Failed(val code: Int) : CatalogFetch()
    }

    /** The catalog: "what changed since [cursor]" when given, read whole again when something did. */
    fun catalog(srv: ApiServer, cursor: String): CatalogFetch {
        var r = call(srv, "GET", if (cursor.isNotEmpty()) "/catalog?cursor=" + URLEncoder.encode(cursor, "UTF-8") else "/catalog", timeoutMs = 60_000)
        if (r.code == 200 && Remote.unchanged(r.json)) return CatalogFetch.Unchanged
        if (r.code == 200 && r.json.obj()?.get("full").bool() == false) r = call(srv, "GET", "/catalog", timeoutMs = 60_000)
        return when {
            !r.reached -> CatalogFetch.Unreachable
            r.code == 401 || r.code == 403 -> CatalogFetch.Unauthorized
            r.code == 503 -> CatalogFetch.Loading
            r.code != 200 || r.json !is JsonObject -> CatalogFetch.Failed(r.code)
            else -> CatalogFetch.Full(r.json)
        }
    }

    // ---------- playback ----------

    data class Ticket(val ok: Boolean, val direct: String, val hls: String, val code: Int) {
        override fun toString() = "Ticket(ok=$ok, direct=${Redact.text(direct)}, hls=${Redact.text(hls)}, code=$code)"
    }

    /** What the server at [srv] is ("tape-machine", "marquee-server"), from its unauthenticated health check; "" unknown. */
    fun serverKind(srv: ApiServer): String {
        val h = call(ApiServer(srv.url, ""), "GET", "/health", timeoutMs = 8000)
        return if (h.code == 200) Remote.serverKind(h.json) else ""
    }

    /** A signed stream ticket, for the server's converted (HLS) stream, whose playlists carry it in their URLs. */
    fun ticket(srv: ApiServer, rid: String): Ticket {
        val r = call(srv, "POST", "/stream/$rid/ticket", JsonObject(emptyMap()), 10_000)
        val o = r.json.obj()
        val ticket = o?.get("ticket").str()
        if (r.code != 200 || ticket.isEmpty()) return Ticket(false, "", "", r.code)
        val enc = URLEncoder.encode(ticket, "UTF-8")
        val direct = o?.get("direct_url").str().ifEmpty { o?.get("stream_url").str() }.ifEmpty { "/api/v1/stream/$rid?ticket=$enc" }
        val hls = o?.get("hls_url").str().ifEmpty { "/api/v1/stream/$rid/hls/master.m3u8?ticket=$enc" }
        return Ticket(true, absolute(srv.url, direct), absolute(srv.url, hls), r.code)
    }

    /** A path the server handed out ("/api/v1/...") on the configured address, which may carry a tunnel's prefix. */
    fun absolute(base: String, path: String): String {
        if (path.startsWith("http://", true) || path.startsWith("https://", true)) return path
        val at = path.indexOf("/api/v1/")
        return base + if (at > 0) path.substring(at) else path
    }

    data class Subtitle(val track: String, val language: String, val label: String, val forced: Boolean, val vtt: Boolean)

    /** A title's subtitles, English first, then the rest; forced-only tracks last. */
    fun subtitles(srv: ApiServer, rid: String): List<Subtitle> {
        val r = call(srv, "GET", "/subtitles/$rid", timeoutMs = 10_000)
        if (r.code != 200) return emptyList()
        val list = r.json.obj()?.get("subtitles").arr() ?: return emptyList()
        return list.mapNotNull { el ->
            val s = el.obj() ?: return@mapNotNull null
            val track = s["id"].str().ifEmpty { s["index"].int().toString() }
            Subtitle(track, s["language"].str(), s["label"].str(), s["forced"].bool() == true, s["vtt"].isPresent() || s["format"].str() == "vtt")
        }.sortedWith(compareBy({ it.forced }, { !isEnglish(it.language) }))
    }

    private fun isEnglish(lang: String) = lang.lowercase().let { it == "en" || it == "eng" || it.startsWith("en-") }

    /** Where a subtitle track is delivered: WebVTT when the server converts, else its .srt. */
    fun subtitleUrl(srv: ApiServer, rid: String, s: Subtitle): String =
        srv.url + "/api/v1/subtitles/$rid/${s.track}." + if (s.vtt) "vtt" else "srt"

    // ---------- profiles and watch state ----------

    fun profileId(srv: ApiServer, profileName: String): String {
        val r = call(srv, "GET", "/profiles", timeoutMs = 10_000)
        return if (r.code == 200) Remote.profileFor(r.json, profileName) else ""
    }

    fun watchGet(srv: ApiServer, profileId: String): JsonElement? {
        val r = call(srv, "GET", "/profiles/$profileId/watch-state", timeoutMs = 15_000)
        return if (r.code == 200) r.json else null
    }

    fun watchPut(srv: ApiServer, profileId: String, entries: List<JsonObject>): Boolean {
        val r = call(srv, "PUT", "/profiles/$profileId/watch-state", buildJsonObject { put("entries", JsonArray(entries)) }, 15_000)
        return r.code == 200
    }

    /** The server's watch entries for a profile under the TV's ids, or null when it could not be read. */
    fun pullWatch(srv: ApiServer, profileId: String, byRid: Map<String, String>): Map<String, Watch>? =
        watchGet(srv, profileId)?.let { Remote.watchIn(it, byRid) }
}
