package app.marquee.tv.testing

import app.marquee.tv.data.Store
import app.marquee.tv.player.Playback
import app.marquee.tv.player.TrackOption
import app.marquee.tv.player.TrackType
import app.marquee.tv.state.AppState
import app.marquee.tv.state.StreamSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import marquee.core.Catalog
import marquee.core.CatalogEpisode
import marquee.core.CatalogMovie
import marquee.core.CatalogSeason
import marquee.core.CatalogServer
import marquee.core.CatalogShow
import marquee.core.Policy
import marquee.core.net.NetLog
import marquee.core.net.UrlConnectionHttp
import java.util.Collections
import java.util.concurrent.Executors

/**
 * A film that plays as fast as the test says: [advance] moves the clock,
 * the end calls onEnded, [open] calls onReady at once. [durations] gives a
 * file's length by its URL (default 30 minutes).
 */
class FakePlayback(private val durations: Map<String, Long> = emptyMap()) : Playback {
    override var listener: Playback.Listener? = null
    override var positionMs = 0L
    override var durationMs = -1L
    override var playing = false
    override var released = false
    var mutedNow = false
    val opened = ArrayList<Pair<StreamSource, Long>>()
    val seeks = ArrayList<Long>()
    var captions: Boolean? = null
    var audio = listOf(TrackOption("a1", "English 5.1", true), TrackOption("a2", "French", false))
    var text = listOf(TrackOption("t1", "English", true))

    override fun open(source: StreamSource, startMs: Long, captions: Boolean?) {
        opened += source to startMs
        positionMs = startMs
        durationMs = durations[source.uri] ?: 1_800_000L
        playing = true
        this.captions = captions
        listener?.onReady()
    }

    override fun play() { playing = true }
    override fun pause() { playing = false }
    override fun seekTo(ms: Long) {
        seeks += ms
        positionMs = ms
    }
    override fun setMuted(muted: Boolean) { mutedNow = muted }
    override fun tracks(type: TrackType) = if (type == TrackType.AUDIO) audio else text
    override fun select(type: TrackType, option: TrackOption?) {
        if (type == TrackType.TEXT) text = text.map { it.copy(selected = it.id == option?.id) }
        else audio = audio.map { it.copy(selected = it.id == option?.id) }
    }
    override fun release() {
        released = true
        playing = false
    }

    /** Plays [ms] on; at the end of the file the film stops and says so. */
    fun advance(ms: Long) {
        if (!playing || released) return
        positionMs += ms
        if (durationMs in 1..positionMs) {
            positionMs = durationMs
            playing = false
            listener?.onEnded()
        }
    }
}

/** A small library on no server: films for every age, a show of five episodes, the interactive film. */
object TestLibrary {
    const val ROOT = "http://media.test"

    fun catalog(): Catalog {
        fun movie(id: String, title: String, year: Int, genre: String, mt: Long, smat: Int = -1) =
            CatalogMovie(id, title, year, genre = genre, video = "$ROOT/v/$id.mp4", poster = "", mt = mt, smat = smat)
        val eps = (1..5).map { e -> CatalogEpisode("bluey-s1e$e", 1, e, "Episode $e", video = "$ROOT/v/bluey-$e.mp4", mt = 1_700_000_000L + e) }
        return Catalog(
            src = "dlna", root = ROOT, server = CatalogServer("uuid:test", "Test Server", "$ROOT/rootDesc.xml"),
            movies = listOf(
                movie("arrival", "Arrival", 2016, "Science Fiction", 1_700_000_100L),
                movie("halloween", "Halloween", 1978, "Horror", 1_700_000_200L, smat = Policy.ADULT),
                movie("paddington", "Paddington", 2014, "Family", 1_700_000_300L, smat = Policy.KIDS),
                movie("matrix", "The Matrix", 1999, "Action", 1_700_000_400L),
                movie("bandersnatch", "Black Mirror: Bandersnatch", 2018, "Drama", 1_700_000_500L),
            ),
            shows = listOf(CatalogShow("bluey", "Bluey", 2018, seasons = listOf(CatalogSeason(1, eps)), smat = Policy.KIDS)),
        )
    }
}

/** Waits up to [ms] for [cond], checking every 20 ms. */
fun eventually(ms: Long = 10_000, what: String = "condition", cond: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        if (cond()) return
        Thread.sleep(20)
    }
    throw AssertionError("timed out waiting for $what")
}

/** Every line the app logged, to check that no token is in one. */
class RecordingLog : NetLog {
    val lines: MutableList<String> = Collections.synchronizedList(ArrayList())
    override fun line(text: String) {
        lines += text
    }
}

/** An AppState on [store] whose "main thread" is one plain thread, as on the TV. */
fun appState(
    store: Store,
    discover: () -> List<String> = { emptyList() },
    log: NetLog = NetLog.NONE,
    main: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
    nowMs: () -> Long = System::currentTimeMillis,
): AppState = AppState(store, UrlConnectionHttp(), discover, CoroutineScope(SupervisorJob() + main), log = log, deviceName = "Test TV", nowMs = nowMs)
