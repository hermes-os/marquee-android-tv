package marquee.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A server the TV has been told about: a /api/v1 server (Marquee's
 * marquee-server or Tape Machine's tape-machined) at a LAN, Tailscale
 * (100.x / MagicDNS) or HTTPS tunnel address, or a DLNA server by its address.
 *
 * [tok] is the device token from pairing (or typed once). It lives only in
 * app-private storage and travels only in the Authorization header;
 * [toString] never shows it.
 */
@Serializable
data class SavedServer(
    val url: String,
    val name: String = "",
    /** "api", "dlna" or "" (not known yet). */
    val kind: String = "",
    val tok: String = "",
    /** "full", "kids" or "". */
    val scope: String = "",
) {
    override fun toString(): String =
        "SavedServer(url=$url, name=$name, kind=$kind, tok=${if (tok.isEmpty()) "" else "[redacted]"}, scope=$scope)"
}

/**
 * Configuration settings: where the library comes from, how it plays, and the
 * servers the TV has paired with.
 *   mode   "auto": the home network's media server, found by itself (SSDP);
 *          "custom": the saved server [cur].
 *   cc     subtitles when a title opens: "on" (when it has some), "off", or
 *          "last": as the track menu last left them.
 *   audio  "original": the file's own audio, passed through to the TV or
 *          receiver when it takes it; "stereo": decoded to stereo on the TV,
 *          and a /api/v1 server converts surround to stereo AAC (HLS).
 */
@Serializable
data class Settings(
    val v: Int = 1,
    val mode: String = "auto",
    val cur: String = "",
    val servers: List<SavedServer> = emptyList(),
    val cc: String = "last",
    val audio: String = "original",
    /** The track menu's last caption choice, for cc "last". */
    val lastCc: Boolean = false,
) {
    val current: SavedServer? get() = if (mode == "custom") servers.firstOrNull { it.url == cur } else null

    fun find(url: String) = servers.firstOrNull { it.url == url }

    /** Adds or refreshes a saved server and makes it the one in use; the newest first. Its token stays unless [rec] brings one. */
    fun use(rec: SavedServer): Settings {
        val old = find(rec.url)
        var r = rec
        if (old != null) {
            if (r.tok.isEmpty()) r = r.copy(tok = old.tok, scope = old.scope)
            if (r.name.isEmpty()) r = r.copy(name = old.name)
            if (r.kind.isEmpty()) r = r.copy(kind = old.kind)
        }
        val kept = listOf(r) + servers.filter { it.url != r.url }.take(MAX_SERVERS - 1)
        return copy(servers = kept, cur = r.url, mode = "custom")
    }

    /** Updates a saved server in place (pairing, a test that learned its kind or name). */
    fun update(url: String, change: (SavedServer) -> SavedServer): Settings =
        copy(servers = servers.map { if (it.url == url) change(it) else it })

    /** Forgets a saved server and its token; automatic mode when it was in use. */
    fun forget(url: String): Settings {
        val kept = servers.filter { it.url != url }
        return if (cur == url) copy(servers = kept, cur = "", mode = "auto") else copy(servers = kept)
    }

    fun automatic(): Settings = copy(mode = "auto")

    /** Every token the settings hold, for [Redact]. */
    fun secrets(): List<String> = servers.map { it.tok }.filter { it.isNotEmpty() }

    fun encode(): String = json.encodeToString(serializer(), this)

    override fun toString(): String = "Settings(mode=$mode, cur=$cur, servers=$servers, cc=$cc, audio=$audio)"

    companion object {
        const val MAX_SERVERS = 8
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** A stored value -> settings; anything unreadable gives the defaults, field by field where it can. */
        fun parse(raw: String?): Settings {
            if (raw.isNullOrBlank()) return Settings()
            val s = runCatching { json.decodeFromString(serializer(), raw) }.getOrNull() ?: return Settings()
            val servers = s.servers.filter { ServerAddress.normalize(it.url).url == it.url }
                .map { if (it.tok.isNotEmpty() && !Pairing.tokenOk(it.tok)) it.copy(tok = "", scope = "") else it }
                .distinctBy { it.url }.take(MAX_SERVERS)
            var out = Settings(
                mode = if (s.mode == "custom") "custom" else "auto",
                cur = s.cur.takeIf { c -> servers.any { it.url == c } } ?: "",
                servers = servers,
                cc = s.cc.takeIf { it in setOf("on", "off", "last") } ?: "last",
                audio = s.audio.takeIf { it in setOf("original", "stereo") } ?: "original",
                lastCc = s.lastCc,
            )
            if (out.mode == "custom" && out.cur.isEmpty()) out = out.copy(mode = "auto")
            return out
        }
    }
}

object ServerAddress {
    data class Result(val url: String?, val error: String?)

    private val authorityRx = Regex("^([A-Za-z0-9.\\-]+|\\[[0-9A-Fa-f:.]+])(:([0-9]{1,5}))?$")
    private val space = Regex("\\s")

    /**
     * What a person types on the remote -> the address the TV keeps:
     *   "100.101.102.103:8420"            -> "http://100.101.102.103:8420"
     *   "HTTPS://Living.tail1234.ts.net/" -> "https://living.tail1234.ts.net"
     *   "https://example.com/marquee/api/v1/catalog" -> "https://example.com/marquee"
     *   "http://10.0.0.5:8200/rootDesc.xml" stays (a DLNA server's description)
     * An address with a user name or password, a query or a fragment is
     * refused: credentials go through pairing, never into an address.
     */
    fun normalize(text: String?): Result {
        val t = text?.trim() ?: ""
        if (t.isEmpty()) return Result(null, "Enter the server's address.")
        if (space.containsMatchIn(t)) return Result(null, "An address has no spaces.")
        var scheme = "http"
        var rest = t
        val sep = t.indexOf("://")
        if (sep >= 0) {
            scheme = t.substring(0, sep).lowercase()
            rest = t.substring(sep + 3)
            if (scheme != "http" && scheme != "https") return Result(null, "Use an http:// or https:// address.")
        }
        if (rest.contains('?') || rest.contains('#')) return Result(null, "Leave out anything after ? or #.")
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        var path = if (slash >= 0) rest.substring(slash) else ""
        if (authority.contains('@')) return Result(null, "Pair or enter a token instead of a name and password.")
        val m = authorityRx.matchEntire(authority) ?: return Result(null, "That is not a server address.")
        val host = m.groupValues[1].lowercase()
        var port = ""
        if (m.groupValues[3].isNotEmpty()) {
            val p = m.groupValues[3].toInt()
            if (p < 1 || p > 65535) return Result(null, "The port is 1 to 65535.")
            port = ":$p"
        }
        val api = path.lowercase().indexOf("/api/v1")
        if (api >= 0) path = path.substring(0, api)
        path = path.trimEnd('/')
        return Result("$scheme://$host$port$path", null)
    }

    /** "http://100.101.102.103:8420/x" -> "100.101.102.103:8420". */
    fun hostLabel(url: String): String {
        var rest = url
        val sep = url.indexOf("://")
        if (sep >= 0) rest = url.substring(sep + 3)
        val slash = rest.indexOf('/')
        return if (slash >= 0) rest.substring(0, slash) else rest
    }

    /** A DLNA server's description address: the one typed when it ends in .xml, else minidlna's /rootDesc.xml. */
    fun dlnaLocation(url: String): String {
        if (url.lowercase().endsWith(".xml")) return url
        val sep = url.indexOf("://")
        val slash = url.indexOf('/', sep + 3)
        return (if (slash >= 0) url.substring(0, slash) else url) + "/rootDesc.xml"
    }

    /** How the TV names a server: its own name and its address. */
    fun label(rec: SavedServer?): String {
        if (rec == null) return "the media server"
        val host = hostLabel(rec.url)
        return if (rec.name.isNotEmpty() && rec.name != host) "${rec.name} ($host)" else host
    }

    /** Where the address points, for the diagnostics: Tailscale, a tunnel, or the local network. */
    fun route(url: String): String {
        val host = hostLabel(url).substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        return when {
            host.endsWith(".ts.net") -> "Tailscale (MagicDNS)"
            octets.size == 4 && octets[0] == 100 && octets[1] in 64..127 -> "Tailscale"
            host.startsWith("fd7a:115c:a1e0") -> "Tailscale"
            octets.size == 4 && (octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) || (octets[0] == 172 && octets[1] in 16..31)) -> "Local network"
            !host.contains('.') && octets.isEmpty() -> "Local or MagicDNS name"
            url.startsWith("https://") -> "HTTPS tunnel or proxy"
            else -> "Remote server"
        }
    }
}

object Pairing {
    private val tokenRx = Regex("^[\\x21-\\x7e]+$")
    private val codeRx = Regex("^[0-9]{6}$")

    /** A device token as a server hands it out: printable ASCII with no spaces, 16 to 512 characters. */
    fun tokenOk(tok: String?): Boolean {
        if (tok == null) return false
        return tok.length in 16..512 && tokenRx.matches(tok)
    }

    /** A 6-digit pairing code as typed: spaces and dashes dropped; "" when it is not one. */
    fun code(text: String?): String {
        val c = text?.replace(" ", "")?.replace("-", "") ?: return ""
        return if (codeRx.matches(c)) c else ""
    }
}

/** Keeping secrets out of logs, exceptions and the screen. */
object Redact {
    private val bearer = Regex("(Bearer\\s+)[^\\s\"',;]+", RegexOption.IGNORE_CASE)
    private val query = Regex("((ticket|token)=)[^&\\s\"']+", RegexOption.IGNORE_CASE)
    private val jsonField = Regex("(\"(token|ticket)\"\\s*:\\s*\")[^\"]*", RegexOption.IGNORE_CASE)

    /** [text] with every credential replaced by "[redacted]": the given secrets, Bearer values, ticket=/token= values and JSON token fields. */
    fun text(text: String?, secrets: Collection<String> = emptyList()): String {
        if (text == null) return ""
        var out: String = text
        for (s in secrets) if (s.length >= 6) out = out.replace(s, "[redacted]")
        out = bearer.replace(out, "$1[redacted]")
        out = query.replace(out, "$1[redacted]")
        out = jsonField.replace(out, "$1[redacted]")
        return out
    }

    /** A URL as logs may show it: the path without its query. */
    fun url(url: String): String = url.substringBefore('?')
}
