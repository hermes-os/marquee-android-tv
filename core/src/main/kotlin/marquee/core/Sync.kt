package marquee.core

import marquee.core.api.ApiClient
import marquee.core.api.ApiServer
import marquee.core.api.Remote
import marquee.core.dlna.Dlna
import marquee.core.dlna.DlnaServer
import marquee.core.dlna.LibraryScan
import marquee.core.net.Http
import marquee.core.net.NetLog

/**
 * Where the library stands: "searching" (no answer yet), "ok", "offline"
 * (the chosen library cannot be reached), "unauthorized" (the server wants
 * pairing), "partial" (part of the server's library is offline; a smaller view
 * never replaces the cached catalog), or "empty" (the server answered with no
 * titles; nothing is replaced).
 */
enum class SourceState { SEARCHING, OK, OFFLINE, UNAUTHORIZED, PARTIAL, EMPTY }

data class SourceStatus(val state: SourceState, val name: String, val custom: Boolean) {
    /** The header's notice, or "" when all is well. */
    val notice: String
        get() = when (state) {
            SourceState.OFFLINE -> if (name.isNotEmpty()) "Can't reach $name" else "Can't reach the media server"
            SourceState.UNAUTHORIZED -> "Pair this TV with ${name.ifEmpty { "the server" }} in Settings"
            SourceState.PARTIAL -> "Part of ${name.ifEmpty { "the library" }} is offline"
            SourceState.EMPTY -> "${name.ifEmpty { "The server" }} has no titles yet"
            SourceState.SEARCHING -> if (custom && name.isNotEmpty()) "Connecting to $name..." else "Looking for your media server..."
            SourceState.OK -> ""
        }
}

/** The automatic mode's memory of the home server: by UPnP UDN, so a new DHCP address is found again. */
data class RememberedServer(val udn: String = "", val location: String = "")

/**
 * Keeps the catalog in step with the library, one pass at a time (the app
 * runs the passes on an IO dispatcher):
 *   automatic   find the home network's media servers (SSDP, plus the
 *               remembered address), scan each, choose the library to show;
 *   custom      the configured server: Marquee's media API (a Marquee server
 *               or Tape Machine over Tailscale or an HTTPS tunnel), or a DLNA
 *               server reached by its address.
 * A scan that does not finish publishes nothing. An unreachable, unpaired,
 * partial or empty server never replaces the catalog on screen, and nothing
 * here touches watch state.
 * Ported from marquee-roku `components/CatalogTask.brs`.
 */
class CatalogSync(
    private val http: Http,
    private val discover: () -> List<String>,
    private val log: NetLog = NetLog.NONE,
    private val pageSize: Int = 200,
) {
    private val api = ApiClient(http, log)
    private var cursor = ""
    private var cursorUrl = ""

    class Pass(
        /** The catalog to publish (and cache), or null: keep what is on screen. */
        val publish: Catalog?,
        val status: SourceStatus,
        /** The automatic mode's server to remember, when it changed. */
        val remember: RememberedServer? = null,
        /** The library changed this pass (look again soon: a server may still be indexing). */
        val changed: Boolean = false,
    )

    /** Forget the delta cursor: the next pass reads the whole catalog (Refresh). */
    fun resetCursor() {
        cursor = ""
        cursorUrl = ""
    }

    fun adoptCursor(shown: Catalog?) {
        if (shown != null && shown.src == "api" && shown.cursor.isNotEmpty()) {
            cursor = shown.cursor
            cursorUrl = shown.root
        }
    }

    fun pass(settings: Settings, shown: Catalog?, remembered: RememberedServer, force: Boolean): Pass {
        val rec = settings.current ?: return automatic(shown, remembered, force)
        return if (rec.kind == "dlna") dlnaAt(shown, rec, force) else apiPass(shown, rec, force)
    }

    private fun publishOrKeep(shown: Catalog?, cat: Catalog, force: Boolean): Catalog? {
        val changed = shown == null || cat.sig != shown.sig || cat.server.udn != shown.server.udn
        return if (changed || force || cat.root != shown.root) cat else null
    }

    private fun changed(shown: Catalog?, cat: Catalog) = shown == null || cat.sig != shown.sig || cat.server.udn != shown.server.udn

    // ---------- automatic: the home network's media server ----------

    private fun automatic(shown: Catalog?, remembered: RememberedServer, force: Boolean): Pass {
        // A library shown from a configured server never keeps the home network's own off the screen.
        val name = if (shown != null && shown.src != "api") shown.server.name else ""
        val cachedSize = if (shown != null && shown.src != "api") shown.size else 0
        val scans = HashMap<String, Catalog>()
        val results = ArrayList<LibraryScan.Scanned>()
        for (srv in findServers(remembered.location)) {
            val started = System.nanoTime()
            val r = LibraryScan.scan(http, srv, pageSize)
            log.line("CATALOG: scan ${srv.name} ${srv.location} -> ${r::class.simpleName} ms=${(System.nanoTime() - started) / 1_000_000}")
            if (r is LibraryScan.Result.Ok) {
                scans[srv.udn] = r.catalog
                results += LibraryScan.Scanned(srv.udn, r.catalog.size)
            }
        }
        val pick = LibraryScan.chooseServer(results, remembered.udn, cachedSize)
        if (pick.isEmpty()) return Pass(null, SourceStatus(SourceState.OFFLINE, name, false))
        val cat = scans[pick]!!
        val remember = RememberedServer(cat.server.udn, cat.server.location).takeIf { it != remembered }
        return Pass(publishOrKeep(shown, cat, force), SourceStatus(SourceState.OK, cat.server.name, false), remember, changed(shown, cat))
    }

    /** Media servers on the network, one per device; the remembered address is asked directly too. */
    private fun findServers(rememberedLocation: String): List<DlnaServer> {
        val locations = discover().toMutableList()
        if (rememberedLocation.isNotEmpty() && rememberedLocation !in locations) locations += rememberedLocation
        val seen = HashSet<String>()
        return locations.mapNotNull { Dlna.describe(http, it) }.filter { seen.add(it.udn) }
    }

    // ---------- custom: a DLNA server by its address ----------

    private fun dlnaAt(shown: Catalog?, rec: SavedServer, force: Boolean): Pass {
        val label = ServerAddress.label(rec)
        val d = Dlna.describe(http, ServerAddress.dlnaLocation(rec.url))
            ?: return Pass(null, SourceStatus(SourceState.OFFLINE, label, true))
        return when (val r = LibraryScan.scan(http, d, pageSize)) {
            is LibraryScan.Result.Ok -> Pass(publishOrKeep(shown, r.catalog, force), SourceStatus(SourceState.OK, label, true), changed = changed(shown, r.catalog))
            LibraryScan.Result.Error -> Pass(null, SourceStatus(SourceState.OFFLINE, label, true))
            LibraryScan.Result.None -> Pass(null, SourceStatus(SourceState.EMPTY, label, true))
        }
    }

    // ---------- custom: Marquee's media API ----------

    private fun apiPass(shown: Catalog?, rec: SavedServer, force: Boolean): Pass {
        val label = ServerAddress.label(rec)
        if (rec.kind != "api") {
            // Not known yet: a media API, or a DLNA server by its address?
            val h = api.call(ApiServer(rec.url, ""), "GET", "/health", timeoutMs = 10_000)
            if (!h.reached) return Pass(null, SourceStatus(SourceState.OFFLINE, label, true))
            if (h.code != 200 || Remote.serverKind(h.json).isEmpty()) return dlnaAt(shown, rec, force)
        }
        if (rec.tok.isEmpty()) return Pass(null, SourceStatus(SourceState.UNAUTHORIZED, label, true))
        val sameServer = shown != null && shown.src == "api" && shown.root == rec.url
        if (cursorUrl != rec.url) cursor = ""
        val useCursor = if (sameServer && !force) cursor else ""
        return when (val r = api.catalog(ApiServer(rec.url, rec.tok), useCursor)) {
            ApiClient.CatalogFetch.Unchanged -> Pass(null, SourceStatus(SourceState.OK, label, true))
            ApiClient.CatalogFetch.Unreachable -> Pass(null, SourceStatus(SourceState.OFFLINE, label, true))
            ApiClient.CatalogFetch.Unauthorized -> Pass(null, SourceStatus(SourceState.UNAUTHORIZED, label, true))
            ApiClient.CatalogFetch.Loading -> Pass(null, SourceStatus(SourceState.SEARCHING, label, true))
            is ApiClient.CatalogFetch.Failed -> {
                log.line("CATALOG: ${ServerAddress.hostLabel(rec.url)} answered ${r.code}")
                Pass(null, SourceStatus(SourceState.OFFLINE, label, true))
            }
            is ApiClient.CatalogFetch.Full -> {
                val cat = Remote.catalog(r.json, rec.url, rec.name.ifEmpty { ServerAddress.hostLabel(rec.url) })
                cursor = cat.cursor
                cursorUrl = rec.url
                log.line("CATALOG: api ${ServerAddress.hostLabel(rec.url)} movies=${cat.movies.size} shows=${cat.shows.size} size=${cat.size} partial=${cat.partial}")
                when {
                    // Nothing to show is never a reason to empty the screen.
                    cat.size == 0 -> Pass(null, SourceStatus(SourceState.EMPTY, label, true))
                    // Part of the library is offline: keep the fuller catalog.
                    cat.partial && shown != null && cat.size < shown.size -> Pass(null, SourceStatus(SourceState.PARTIAL, label, true))
                    else -> Pass(
                        publishOrKeep(shown, cat, force),
                        SourceStatus(if (cat.partial) SourceState.PARTIAL else SourceState.OK, label, true),
                        changed = changed(shown, cat),
                    )
                }
            }
        }
    }

    companion object {
        /** How long to rest after a pass: soon when offline, sooner after a change, else every few minutes. */
        fun restMs(pass: Pass, apiSource: Boolean): Long {
            val st = pass.status.state
            if (st != SourceState.OK && st != SourceState.PARTIAL && st != SourceState.EMPTY) return 20_000
            if (pass.changed) return 120_000
            return if (apiSource) 300_000 else 1_800_000
        }
    }
}

/** A viewer: each has their own watch progress and rows. [mat] is the maturity they may see. */
@kotlinx.serialization.Serializable
data class Profile(val id: String, val name: String, val mat: Int) {
    val kids get() = mat == Policy.KIDS
}

object Profiles {
    const val MAX = 5
    val defaults = listOf(Profile("a", "Main", Policy.ADULT), Profile("b", "Kids", Policy.KIDS))

    /** A new profile with the first free id; null past [MAX]. */
    fun add(list: List<Profile>, name: String, mat: Int): Profile? {
        if (list.size >= MAX) return null
        val used = list.map { it.id }.toSet()
        val id = "abcdefgh".map { it.toString() }.firstOrNull { it !in used } ?: return null
        return Profile(id, name.trim().ifEmpty { "Viewer" }.take(24), mat.coerceIn(Policy.KIDS, Policy.ADULT))
    }
}
