package app.marquee.tv.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.marquee.tv.data.Store
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import marquee.core.Catalog
import marquee.core.CatalogSync
import marquee.core.Clock
import marquee.core.Episode
import marquee.core.Hero
import marquee.core.Library
import marquee.core.Movie
import marquee.core.Pairing
import marquee.core.Policy
import marquee.core.Profile
import marquee.core.Profiles
import marquee.core.Redact
import marquee.core.Row
import marquee.core.Rows
import marquee.core.SavedServer
import marquee.core.Search
import marquee.core.ServerAddress
import marquee.core.Settings
import marquee.core.Show
import marquee.core.SourceState
import marquee.core.SourceStatus
import marquee.core.Spotlight
import marquee.core.StoryMap
import marquee.core.Story
import marquee.core.Title
import marquee.core.Visible
import marquee.core.Watch
import marquee.core.WatchRules
import marquee.core.api.ApiClient
import marquee.core.api.ApiServer
import marquee.core.api.Remote
import marquee.core.net.Http
import marquee.core.net.NetLog

/** How the player opens a title. Credentials are never in [uri] except a server's own HLS ticket. */
data class StreamSource(
    val uri: String,
    /** "hls" for the server's conversion, else null (the container decides). */
    val hls: Boolean,
    val subtitles: List<SubtitleSource>,
    /** The server's converted stream, for a file the TV cannot decode. */
    val canConvert: Boolean,
    /** Where in the film this stream begins (a conversion asked to start part-way): the player's 0 is here. */
    val startMs: Long = 0,
) {
    override fun toString() = "StreamSource(uri=${Redact.text(uri)}, hls=$hls, subtitles=${subtitles.size})"
}

data class SubtitleSource(val uri: String, val vtt: Boolean, val language: String, val label: String)

/**
 * The app's state and everything that changes it: the library from the
 * catalog sync, the profiles and their watch state, the settings, and the
 * work the screens ask for. Network work runs on [io]; the UI thread never
 * waits for it. Compose reads the `mutableStateOf` fields.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppState(
    private val store: Store,
    private val http: Http,
    private val discover: () -> List<String>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    val deviceName: String = "Android TV",
    private val log: NetLog = NetLog.NONE,
    val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val api = ApiClient(http, log)
    private val sync = CatalogSync(http, discover, log)
    private val kicks = Channel<Boolean>(Channel.CONFLATED)
    private val compute = Dispatchers.Default.limitedParallelism(1)
    private var syncJob: Job? = null

    var catalog by mutableStateOf<Catalog?>(null); private set
    var library by mutableStateOf(Library.EMPTY); private set
    var status by mutableStateOf(SourceStatus(SourceState.SEARCHING, "", false)); private set
    var settings by mutableStateOf(Settings()); private set
    var profiles by mutableStateOf<List<Profile>>(emptyList()); private set
    var profile by mutableStateOf<Profile?>(null); private set
    /** The active profile's watch state; replaced whole on every change. */
    var watch by mutableStateOf<Map<String, Watch>>(emptyMap()); private set
    /** Bumps whenever the library, profile or watch state changes: screens rebuild their rows on it. */
    var version by mutableIntStateOf(0); private set

    private var visibleCache: Visible? = null
    private val rowStates = HashMap<String, Rows.State>()

    fun nowSecs() = nowMs() / 1000

    // ---------- starting ----------

    /** Cold start: the cached catalog on screen before any network work, then the sync loop. */
    fun start(runSync: Boolean = true) {
        settings = store.loadSettings()
        profiles = store.loadProfiles()
        store.loadCatalog()?.let { showCatalog(it) }
        sync.adoptCursor(catalog)
        status = SourceStatus(SourceState.SEARCHING, settings.current?.let { ServerAddress.label(it) } ?: catalog?.server?.name ?: "", settings.current != null)
        // A TV left on a Kids profile starts on it; otherwise "Who's watching?".
        val active = profiles.firstOrNull { it.id == store.activeProfile() }
        if (active != null && active.kids) selectProfile(active.id)
        if (runSync) syncJob = scope.launch { syncLoop() }
    }

    fun stop() {
        syncJob?.cancel()
        syncJob = null
    }

    /** The app is back on screen: keep the library in step again, looking at once. */
    fun resumeSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch { syncLoop() }
    }

    private suspend fun syncLoop() {
        var force = false
        while (true) {
            val cfg = settings
            val shown = catalog
            val remembered = store.remembered()
            val pass = withContext(io) { sync.pass(cfg, shown, remembered, force) }
            force = false
            pass.remember?.let { r -> withContext(io) { store.setRemembered(r) } }
            pass.publish?.let { cat ->
                // Saved and indexed off the main thread; on screen in one step.
                val lib = withContext(io) {
                    store.saveCatalog(cat)
                    Library.build(cat)
                }
                showCatalog(cat, lib)
            }
            status = pass.status
            if (pass.status.state == SourceState.OK || pass.status.state == SourceState.PARTIAL) syncWatch()
            val rest = CatalogSync.restMs(pass, cfg.current?.kind == "api")
            val kick = withTimeoutOrNull(rest) { kicks.receive() }
            if (kick == true) force = true
        }
    }

    /** Look again now: settings changed, or a video would not load. */
    fun kick() {
        kicks.trySend(false)
    }

    /** Refresh catalog cache: read the whole library and its pictures again; watch progress is never touched. */
    fun refresh() {
        sync.resetCursor()
        kicks.trySend(true)
    }

    /** The library first, then the catalog: whoever sees the new catalog sees its library. */
    private fun showCatalog(cat: Catalog, lib: Library = Library.build(cat)) {
        library = lib
        catalog = cat
        visibleCache = null
        rowStates.clear()
        version++
    }

    // ---------- profiles ----------

    fun selectProfile(id: String) {
        val p = profiles.firstOrNull { it.id == id } ?: return
        profile = p
        store.setActiveProfile(id)
        watch = store.loadWatch(id)
        visibleCache = null
        version++
        if (catalog?.src == "api") scope.launch { syncWatch() }
    }

    fun addProfile(name: String, kids: Boolean): Profile? {
        val p = Profiles.add(profiles, name, if (kids) Policy.KIDS else Policy.ADULT) ?: return null
        profiles = profiles + p
        store.saveProfiles(profiles)
        return p
    }

    /** Deleting a profile removes its watch progress. The last profile stays. */
    fun deleteProfile(id: String): Boolean {
        if (profiles.size <= 1 || profiles.none { it.id == id }) return false
        profiles = profiles.filter { it.id != id }
        store.saveProfiles(profiles)
        store.deleteProfileData(id)
        if (profile?.id == id) {
            profile = null
            store.setActiveProfile("")
        }
        return true
    }

    /** What the active profile may see. Every row, the hero, search, Play Something and lookups read only this. */
    val visible: Visible
        get() {
            val p = profile
            val mat = p?.mat ?: Policy.KIDS
            visibleCache?.let { if (it.lib === library && it.maturity == mat) return it }
            return library.visible(mat).also { visibleCache = it }
        }

    /** Whether the active profile may open a title (a direct lookup goes through this too). */
    fun mayOpen(id: String): Boolean = profile != null && visible.mayOpen(id)

    /** A title the active profile may open, or null. */
    fun title(id: String): Title? = if (mayOpen(id)) library.byId[id] else null

    // ---------- rows (off the UI thread) ----------

    private fun rowState(): Rows.State = rowStates.getOrPut(profile?.id ?: "") { Rows.State() }

    class Home(val hero: List<Spotlight>, val rows: List<Row>)

    suspend fun home(): Home {
        val vis = visible
        val ws = watch
        val state = rowState()
        val clock = Clock.at(nowSecs())
        return withContext(compute) {
            val rows = Rows.home(state, vis, ws, clock)
            Home(Hero.home(state, vis, ws, clock), rows)
        }
    }

    suspend fun movieRows(): List<Row> = visible.let { v -> withContext(compute) { Rows.movies(v) } }
    suspend fun showRows(): List<Row> = visible.let { v -> withContext(compute) { Rows.shows(v) } }
    suspend fun search(query: String): Search.Results = visible.let { v -> withContext(compute) { Search.run(v, query) } }

    suspend fun moreLikeThis(t: Title): List<String> = visible.let { v -> withContext(compute) { v.moreLikeThis(t) } }

    /** Play Something: movie-only, a fresh shuffle each press; null (and nothing happens) when nothing can play. */
    suspend fun playSomething(): Movie? {
        val vis = visible
        val ws = watch
        val salt = "press-${nowMs()}"
        return withContext(compute) {
            val t = Rows.taste(vis, ws)
            Rows.playSomething(vis, ws, salt, t).firstNotNullOfOrNull { id -> (library.byId[id] as? Movie)?.takeIf { vis.mayOpen(it.id) && it.video.isNotEmpty() } }
        }
    }

    // ---------- watch state ----------

    private fun saveRecords(records: Map<String, Watch>) {
        val p = profile ?: return
        if (records.isEmpty()) return
        watch = watch + records
        store.putWatch(p.id, records)
        version++
    }

    /** A position the player reported (s). Saves only what the watch rules keep. */
    fun recordPosition(id: String, posS: Int, durS: Int) {
        val ws = HashMap(watch)
        WatchRules.record(ws, id, posS, durS, nowSecs())?.let { saveRecords(mapOf(id to it)) }
    }

    fun finished(id: String, durS: Int) {
        saveRecords(mapOf(id to Watch(0, durS, true, nowSecs())))
        pushWatchSoon()
    }

    fun markWatched(id: String) {
        val ws = HashMap(watch)
        saveRecords(mapOf(id to WatchRules.markWatched(ws, id, nowSecs())))
        pushWatchSoon()
    }

    fun markUnwatched(id: String) {
        val ws = HashMap(watch)
        saveRecords(mapOf(id to WatchRules.markUnwatched(ws, id, nowSecs())))
        pushWatchSoon()
    }

    /** Play from the beginning: the resume point goes back to the start. */
    fun restart(id: String) {
        val ws = HashMap(watch)
        WatchRules.restart(ws, id, nowSecs())?.let { saveRecords(mapOf(id to it)) }
    }

    fun resumeAt(id: String): Int = WatchRules.resumeAt(watch, id)

    /** The player closed or paused: tell the server soon. */
    fun pushWatchSoon() {
        if (catalog?.src == "api") scope.launch { pushWatch() }
    }

    private fun apiServer(): ApiServer? {
        val rec = settings.current ?: return null
        if (rec.kind != "api" || rec.tok.isEmpty() || catalog?.src != "api" || catalog?.root != rec.url) return null
        return ApiServer(rec.url, rec.tok)
    }

    /** Pull the server's newer records for the active profile, then push the TV's own. */
    private suspend fun syncWatch() {
        val srv = apiServer() ?: return
        val p = profile ?: return
        val lib = library
        val pulled = withContext(io) {
            val pid = api.profileId(srv, p.name)
            if (pid.isEmpty()) null else pid to api.pullWatch(srv.copy(profile = pid), pid, lib.byRid)
        } ?: return
        val incoming = pulled.second ?: return
        if (profile?.id != p.id) return
        val ws = HashMap(watch)
        val changed = WatchRules.merge(ws, incoming.filterKeys { visible.mayOpen(it) })
        if (changed.isNotEmpty()) saveRecords(changed.associateWith { ws[it]!! })
        pushWatch(pulled.first)
    }

    private suspend fun pushWatch(knownProfileId: String? = null) {
        val srv = apiServer() ?: return
        val p = profile ?: return
        val ws = watch
        val lib = library
        val visibleIds = visible.ids
        withContext(io) {
            val pid = knownProfileId ?: api.profileId(srv, p.name)
            if (pid.isEmpty()) return@withContext
            val sent = store.loadSent(p.id, srv.url)
            val before = HashMap(sent)
            val batch = Remote.pushBatch(ws, lib, visibleIds, sent, 500)
            if (batch.records.isEmpty()) return@withContext
            if (api.watchPut(srv.copy(profile = pid), pid, Remote.watchOut(batch.records, batch.rids))) {
                store.saveSent(p.id, srv.url, sent.filter { before[it.key] != it.value })
            }
        }
    }

    // ---------- the interactive film ----------

    fun storyMapFor(t: Title): StoryMap? = (t as? Movie)?.let { StoryMap.forTitle(it.title, it.year) }

    /** The active profile's saved story of [t], or null. */
    fun savedStory(t: Title): Story.Saved? {
        val map = storyMapFor(t) ?: return null
        val p = profile ?: return null
        return Story.decode(map, store.loadStory(p.id), t.id)
    }

    fun saveStory(text: String, progress: Watch?, itemId: String) {
        val p = profile ?: return
        store.saveStory(p.id, text)
        if (progress != null) saveRecords(mapOf(itemId to progress))
    }

    /** An ending's credits: watched, and the story forgotten so the next play starts over. */
    fun storyDone(itemId: String, runtimeSecs: Int) {
        profile?.let { store.forgetStory(it.id) }
        finished(itemId, runtimeSecs)
    }

    /** Start over: the profile's story of the film goes, and its resume point. */
    fun storyStartOver(t: Title) {
        val p = profile ?: return
        if (savedStory(t) != null) store.forgetStory(p.id)
        restart(t.id)
    }

    // ---------- playing ----------

    /** The device token for a request to [uri], when it goes to the server in use; never for another host. */
    fun authFor(uri: String): String? {
        val rec = settings.current ?: return null
        if (rec.tok.isEmpty() || rec.kind != "api") return null
        return if (uri.startsWith(rec.url + "/api/v1/")) rec.tok else null
    }

    /** A picture's URL: a /api/v1 server's "mqart:" artwork on its address. */
    fun artUrl(url: String): String {
        if (url.isEmpty()) return ""
        val root = catalog?.root ?: return url
        return marquee.core.CatalogUrls.resolveArt(url, root)
    }

    /**
     * Where the player opens [t]: direct play with the token in a header, or
     * the server's HLS with a ticket. A conversion from [fromS] seconds on
     * begins there when the server can start part-way (Marquee's server,
     * `?start=`); Tape Machine's always begins at the start of the film.
     */
    suspend fun stream(t: Title, forceConvert: Boolean = false, fromS: Int = 0): StreamSource? {
        val (video, sub, fmt, rid) = when (t) {
            is Movie -> listOf(t.video, t.sub, t.fmt, t.rid)
            is Episode -> listOf(t.video, t.sub, t.fmt, t.rid)
            is Show -> return null
        }
        if (video.isEmpty()) return null
        val srv = apiServer()
        if (srv == null || rid.isEmpty()) {
            val subs = if (sub.isNotEmpty()) listOf(SubtitleSource(sub, false, "", "Subtitles")) else emptyList()
            return StreamSource(video, false, subs, false)
        }
        return withContext(io) {
            val subs = api.subtitles(srv, rid).map { SubtitleSource(api.subtitleUrl(srv, rid, it), it.vtt, it.language, it.label.ifEmpty { it.language }) }
            val convert = forceConvert || fmt == "hls" || settings.audio == "stereo"
            if (convert) {
                val ticket = api.ticket(srv, rid)
                if (!ticket.ok) return@withContext null
                val start = if (fromS > 0 && serverKind(srv) == "marquee-server") fromS else 0
                val uri = if (start > 0) ticket.hls + (if ('?' in ticket.hls) "&" else "?") + "start=$start" else ticket.hls
                StreamSource(uri, true, subs, false, startMs = start * 1000L)
            } else {
                StreamSource(srv.url + "/api/v1/stream/" + rid, false, subs, true)
            }
        }
    }

    private val serverKinds = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** What the server is, asked once per address (blocking: call on [io]). */
    private fun serverKind(srv: ApiServer): String =
        serverKinds[srv.url] ?: api.serverKind(srv).also { if (it.isNotEmpty()) serverKinds[srv.url] = it }

    /**
     * The film's length in seconds as the library knows it: the catalog's
     * `duration_ms` first (a record's length may be a story's nominal
     * runtime), else an earlier play's or the catalog's runtime; 0 unknown.
     * Tape Machine sends no `duration_ms`; Marquee's server sends 0 for a
     * file nobody has played on the desktop, else the desktop's measure or
     * TMDb's runtime in whole minutes.
     */
    fun knownLength(t: Title): Int {
        val len = when (t) { is Movie -> t.len; is Episode -> t.len; is Show -> 0 }
        return if (len > 0) len else WatchRules.runtime(t, watch)
    }

    // ---------- settings ----------

    fun updateSettings(change: (Settings) -> Settings) {
        val before = settings
        settings = change(before)
        store.saveSettings(settings)
        if (before.current?.url != settings.current?.url || before.mode != settings.mode) {
            status = SourceStatus(SourceState.SEARCHING, settings.current?.let { ServerAddress.label(it) } ?: "", settings.current != null)
            kick()
        }
    }

    /** Adds a server by what was typed and makes it the one in use. Returns an error sentence, or null. */
    fun addServer(text: String): String? {
        val r = ServerAddress.normalize(text)
        val url = r.url ?: return r.error
        updateSettings { it.use(SavedServer(url)) }
        return null
    }

    fun useServer(url: String) = updateSettings { s -> s.find(url)?.let { s.use(it) } ?: s }
    fun useAutomatic() = updateSettings { it.automatic() }

    /** Forget this server: its address and token go; the library on screen and the progress stay. */
    fun forgetServer(url: String) {
        updateSettings { it.forget(url) }
        store.forgetServer(url)
    }

    /** The fallback: a device token typed once. Returns an error sentence, or null. */
    fun setToken(url: String, token: String): String? {
        val tok = token.trim()
        if (!Pairing.tokenOk(tok)) return "That is not a device token."
        updateSettings { s -> s.update(url) { it.copy(tok = tok, kind = "api") } }
        kick()
        return null
    }

    suspend fun testConnection(rec: SavedServer): ApiClient.Probe {
        val probe = withContext(io) { api.probe(rec) }
        // What the test learned about the server, kept for the next time.
        if (probe.kind.isNotEmpty()) {
            updateSettings { s -> s.update(rec.url) { r -> r.copy(kind = probe.kind, name = r.name.ifEmpty { probe.name }.take(40), scope = probe.scope.ifEmpty { r.scope }) } }
        }
        return probe
    }

    suspend fun pairStart(url: String): ApiClient.PairStart = withContext(io) { api.pairStart(url, deviceName) }

    /** Trades a 6-digit code for the device token, kept only in app-private storage. Returns an error sentence, or null. */
    suspend fun pairClaim(url: String, codeText: String, pairingId: String): String? {
        val code = Pairing.code(codeText)
        if (code.isEmpty()) return "Enter the 6-digit code."
        val r = withContext(io) { api.pairClaim(url, code, pairingId, deviceName) }
        if (!r.ok) return r.error
        updateSettings { s -> s.update(url) { it.copy(tok = r.tok, scope = r.scope, kind = "api") } }
        kick()
        return null
    }

    fun redact(text: String?): String = Redact.text(text, settings.secrets())

}
