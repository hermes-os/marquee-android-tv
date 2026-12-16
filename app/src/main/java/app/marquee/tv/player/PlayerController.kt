package app.marquee.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.marquee.tv.state.StreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import marquee.core.Episode
import marquee.core.Movie
import marquee.core.NextCard
import marquee.core.RemoteKey
import marquee.core.Scrubber
import marquee.core.StillWatching
import marquee.core.Story
import marquee.core.StoryHost
import marquee.core.StoryMap
import marquee.core.StoryPlayback
import marquee.core.Text
import marquee.core.Title
import marquee.core.Watch

/** What the player needs from the rest of the app. */
interface PlayerHost {
    /** How to open [t]; a conversion from [fromS] seconds on begins there when the server can. */
    suspend fun stream(t: Title, convert: Boolean, fromS: Int): StreamSource?
    /** The film's length in seconds as the library knows it (an earlier play, the server's catalog); 0 unknown. */
    fun length(t: Title): Int
    fun record(id: String, posS: Int, durS: Int)
    fun finished(id: String, durS: Int)
    /** The episode after [ep] the profile may see, or null. */
    fun nextEpisode(ep: Episode): Episode?
    fun resumeAt(id: String): Int
    fun storyMap(t: Title): StoryMap?
    fun savedStory(t: Title): Story.Saved?
    fun saveStory(text: String, progress: Watch?, itemId: String)
    fun storyDone(itemId: String, runtimeSecs: Int)
    /** Subtitles when a title opens: true on, false off, null as the track menu left them. */
    fun captionsDefault(): Boolean?
    fun captionsChosen(on: Boolean)
    /** The server could not be reached: look again now. */
    fun unreachable()
    fun serverName(): String
    fun showTitle(ep: Episode): String
    fun pushSoon()
    /** Leave the player; [showId] to return to a show page after its last episode. */
    fun exit(showId: String?)
}

/**
 * The player's rules, the desktop's and the Roku channel's: Left 10 s back
 * and Right 30 s on, a hold over half a second scrubs, rewind and
 * fast-forward latch a scrub that OK or Play lands; Back closes a menu, then
 * the next-episode card, then the controls, then leaves; Up on the open
 * controls (or Menu) opens audio and subtitles. An episode with a next one
 * gets a Next Episode control and the next-episode card before its end;
 * "Still watching?" asks after three auto-played episodes and 90 minutes
 * with no key press. An interactive film shows its choices over the film and
 * keeps the controls to the segment playing.
 *
 * The film's place and length are the film's own, not the stream's: a
 * conversion that begins part-way ([StreamSource.startMs]) is offset, and
 * while the server is still converting (the player knows no length yet) the
 * length is the one the library knows. With no length at all (both servers
 * often have none for a file nobody has played) the place is still kept, by
 * the watch rules for an unknown length: a resume point from 120 s, never
 * "watched". The controls show no time left and no next-episode card comes,
 * so a part of the film is never taken for all of it.
 *
 * The screen calls [key] for each key down and up, and [tick] every 40 ms.
 */
class PlayerController(
    private val playback: Playback,
    private val host: PlayerHost,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
) : Playback.Listener {
    var item by mutableStateOf<Title?>(null); private set
    var heading by mutableStateOf(""); private set
    var subheading by mutableStateOf(""); private set
    var hud by mutableStateOf(true); private set
    var hudNextFocused by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    var positionS by mutableDoubleStateOf(0.0); private set
    var durationS by mutableDoubleStateOf(0.0); private set
    var scrubPreview by mutableStateOf<Double?>(null); private set
    var paused by mutableStateOf(false); private set

    class MenuEntry(val type: TrackType, val option: TrackOption?, val label: String, val selected: Boolean)
    var menu by mutableStateOf<List<MenuEntry>?>(null); private set
    var menuFocus by mutableIntStateOf(0); private set

    var nextCardShown by mutableStateOf(false); private set
    var nextCardSeconds by mutableIntStateOf(0); private set
    var nextCardFocus by mutableIntStateOf(0); private set
    var next by mutableStateOf<Episode?>(null); private set

    var stillShown by mutableStateOf(false); private set
    var stillFocus by mutableIntStateOf(0); private set

    var storyOverlay by mutableStateOf<StoryPlayback.Overlay?>(null); private set
    var covered by mutableStateOf(false); private set

    private val scrub = Scrubber()
    private val card = NextCard()
    private val still = StillWatching(nowMs())
    private var story: StoryPlayback? = null
    private var source: StreamSource? = null
    /** Where in the film the open stream begins. */
    private var offsetMs = 0L
    private var triedConvert = false
    private var lastSavedPos = 0
    private var lastInputMs = nowMs()
    private var loadJob: Job? = null
    private var leaving = false
    private var resumeFallback = 0

    init {
        playback.listener = this
    }

    val storyActive get() = story?.active == true

    // ---------- opening ----------

    fun load(t: Title, resumeAt: Int, autoPlayed: Boolean) {
        item = t
        heading = t.title
        subheading = when (t) {
            is Episode -> listOf(host.showTitle(t), t.label).filter { it.isNotEmpty() }.joinToString("  ·  ")
            is Movie -> if (t.year > 0) t.year.toString() else ""
            else -> ""
        }
        next = (t as? Episode)?.let { host.nextEpisode(it) }
        card.allowed = next != null
        card.hidden = false
        nextCardShown = false
        hudNextFocused = false
        stillShown = false
        menu = null
        triedConvert = false
        lastSavedPos = resumeAt
        resumeFallback = resumeAt
        storyOverlay = null
        covered = false
        if (autoPlayed) still.noteAutoPlayed()
        val map = host.storyMap(t)
        story = map?.let { StoryPlayback(it, t.id, host.savedStory(t), resumeAt, storyHost, nowMs) }
        if (story != null) subheading = listOf(subheading, "Interactive").filter { it.isNotEmpty() }.joinToString("  ·  ")
        message = "Opening video..."
        showHud()
        source = null
        offsetMs = 0
        // An interactive film always plays its file from the top: the story seeks.
        openAt(t, false, if (story != null) 0L else resumeAt * 1000L)
    }

    /**
     * Opens [t] at [atMs] of the film: asks for the stream ([convert]: the
     * server's conversion) and plays it from there. A conversion that cannot
     * begin there starts at the beginning and plays on from [atMs] once the
     * server has converted that far. [fallback]: the conversion stands in
     * for a file the TV could not play.
     */
    private fun openAt(t: Title, convert: Boolean, atMs: Long, fallback: Boolean = false) {
        loadJob?.cancel()
        loadJob = scope.launch {
            val src = host.stream(t, convert, (atMs / 1000).toInt())
            if (src == null) {
                if (fallback) {
                    message = "This file would not play (codec not supported by the TV)."
                } else {
                    message = "Can't reach ${host.serverName()}"
                    host.unreachable()
                }
                showHud()
                return@launch
            }
            source = src
            offsetMs = src.startMs
            val inStream = (atMs - src.startMs).coerceAtLeast(0)
            if (src.hls && inStream > 0) message = "Converting on the server... playing from ${Text.clock(atMs / 1000)} once it gets there."
            playback.open(src, inStream, host.captionsDefault())
        }
    }

    private val storyHost = object : StoryHost {
        override fun seekTo(ms: Long) = playback.seekTo(ms)
        override fun cover(on: Boolean) {
            covered = on
            playback.setMuted(on)
        }
        override fun saveStory(text: String, progress: Watch?) {
            item?.let { host.saveStory(text, progress, it.id) }
        }
        override fun storyDone(runtimeSecs: Int) {
            item?.let { host.storyDone(it.id, runtimeSecs) }
        }
        override fun exitFilm() = close(null)
    }

    override fun onReady() {
        message = null
        story?.begin()
    }

    // ---------- the film's clock ----------

    /** Where the film is, ms. */
    private fun posMs(): Long = playback.positionMs + offsetMs

    /**
     * The film's whole length, ms: the player's once it has the whole file,
     * else the one the library knows; -1 unknown. Never the part of a
     * conversion written so far.
     */
    private fun lengthMs(): Long {
        val d = playback.durationMs
        if (d > 0) return d + offsetMs
        val known = item?.let { host.length(it) } ?: 0
        return if (known > 0) known * 1000L else -1
    }

    /** The film's length for a watch record, s; 0 unknown. */
    private fun lengthS(): Int = (lengthMs() / 1000).toInt().coerceAtLeast(0)

    private fun clockPos(): Double = story?.clockPos(posMs() / 1000.0) ?: (posMs() / 1000.0)
    private fun clockDur(): Double = story?.clockDur(lengthMs().coerceAtLeast(0) / 1000.0) ?: (lengthMs().coerceAtLeast(0) / 1000.0)

    fun tick(now: Long) {
        if (leaving || playback.released) return
        val pos = posMs()
        val dur = lengthMs()
        val st = story
        // The file's length decides whether it is the interactive master: once it plays.
        if (st != null && st.pending && dur > 0 && message == null) {
            when (val o = st.onDuration(dur / 1000.0)) {
                is StoryPlayback.DurationOutcome.NormalFilm -> {
                    story = null
                    covered = false
                    playback.setMuted(false)
                    subheading = subheading.removeSuffix("  ·  Interactive").removeSuffix("Interactive")
                    o.seekSecs?.let { playback.seekTo(it * 1000L) }
                }
                else -> Unit
            }
        }
        if (story?.active == true) {
            story!!.onPosition(pos)
            storyOverlay = story?.overlay(pos)
        } else if (item != null && story == null && message == null) {
            // A record with the length unknown (0) is still a resume point, never "watched".
            val p = (pos / 1000).toInt()
            if (p - lastSavedPos >= 10) {
                lastSavedPos = p
                host.record(item!!.id, p, lengthS())
            }
            if (dur > 0 && card.update(pos / 1000.0, dur / 1000.0)) {
                nextCardShown = card.shown
                nextCardSeconds = card.secondsLeft
                if (card.shown) {
                    nextCardFocus = 0
                    scrub.cancel()?.let { apply(it) }
                }
            }
        }
        scrub.position = clockPos()
        scrub.duration = clockDur()
        scrub.paused = !playback.playing
        paused = !playback.playing
        if (scrub.scrubbing || scrub.dir != 0) scrub.poll(now)?.let { apply(it) }
        if (scrubPreview == null) {
            positionS = clockPos()
            durationS = clockDur()
        }
        if (hud && !paused && menu == null && !scrub.scrubbing && !hudNextFocused && now - lastInputMs > 5000) hud = false
    }

    // ---------- the remote ----------

    /** A key went down ([down]) or up. Returns true when the player used it. */
    fun key(k: RemoteKey, down: Boolean): Boolean {
        val now = nowMs()
        if (!down) {
            if (k == RemoteKey.LEFT || k == RemoteKey.RIGHT) scrub.release(if (k == RemoteKey.LEFT) -1 else 1, now)?.let { apply(it) }
            return true
        }
        lastInputMs = now
        still.noteInput(now)

        if (stillShown) {
            when (k) {
                RemoteKey.LEFT, RemoteKey.RIGHT, RemoteKey.UP, RemoteKey.DOWN -> stillFocus = 1 - stillFocus
                RemoteKey.OK, RemoteKey.PLAY -> stillChoose(stillFocus == 0)
                RemoteKey.BACK -> stillChoose(false)
                else -> Unit
            }
            return true
        }
        menu?.let { entries ->
            when (k) {
                RemoteKey.UP -> if (menuFocus > 0) menuFocus--
                RemoteKey.DOWN -> if (menuFocus < entries.size - 1) menuFocus++
                RemoteKey.OK -> chooseTrack(entries[menuFocus])
                RemoteKey.BACK, RemoteKey.MENU -> menu = null
                else -> Unit
            }
            return true
        }
        story?.let { st ->
            if (st.active && st.key(k, playback.positionMs)) {
                storyOverlay = st.overlay(playback.positionMs)
                return true
            }
        }
        if (nextCardShown) {
            when (k) {
                RemoteKey.LEFT, RemoteKey.RIGHT -> nextCardFocus = 1 - nextCardFocus
                RemoteKey.OK -> if (nextCardFocus == 0) playNext(false) else hideNextCard()
                RemoteKey.BACK -> hideNextCard()
                RemoteKey.PLAY -> togglePause()
                else -> Unit
            }
            return true
        }
        when (k) {
            RemoteKey.BACK -> when {
                scrub.latched -> scrub.cancel()?.let { apply(it) }
                hud -> hideHud()
                else -> close(null)
            }
            RemoteKey.LEFT, RemoteKey.RIGHT -> {
                hudNextFocused = false
                scrub.position = clockPos()
                scrub.duration = clockDur()
                scrub.paused = !playback.playing
                scrub.press(if (k == RemoteKey.LEFT) -1 else 1, now)
                showHud()
            }
            RemoteKey.REWIND, RemoteKey.FAST_FORWARD -> {
                scrub.position = clockPos()
                scrub.duration = clockDur()
                scrub.paused = !playback.playing
                scrub.latch(if (k == RemoteKey.REWIND) -1 else 1, now)?.let { apply(it) }
                showHud()
            }
            RemoteKey.OK, RemoteKey.PLAY -> when {
                scrub.latched -> scrub.commit()?.let { apply(it) }
                k == RemoteKey.OK && hudNextFocused && hud -> playNext(false)
                else -> togglePause()
            }
            RemoteKey.DOWN -> {
                if (hud && next != null && story == null) hudNextFocused = true
                showHud()
            }
            RemoteKey.UP -> {
                if (hud && !hudNextFocused) openMenu() else {
                    hudNextFocused = false
                    showHud()
                }
            }
            RemoteKey.MENU -> openMenu()
        }
        return true
    }

    private fun apply(a: Scrubber.Action) {
        when (a) {
            is Scrubber.Action.Begin -> {
                if (playback.playing) playback.pause()
                scrubPreview = a.target
                showHud()
            }
            is Scrubber.Action.Preview -> scrubPreview = a.target
            is Scrubber.Action.Skip -> {
                scrubPreview = null
                seekTo(clockPos() + a.by)
            }
            is Scrubber.Action.Seek -> {
                scrubPreview = null
                seekTo(a.to)
                if (a.resume) playback.play()
            }
            is Scrubber.Action.Cancel -> {
                scrubPreview = null
                if (a.resume) playback.play()
            }
        }
    }

    /** A seek to [target] s on the controls' clock: the segment's own time while a story plays. */
    private fun seekTo(target: Double) {
        val st = story
        if (st != null && st.active) {
            st.seekView(target, playback.positionMs / 1000.0)
            return
        }
        val dur = lengthMs()
        var ms = (target * 1000).toLong().coerceAtLeast(0)
        if (dur > 0) ms = ms.coerceAtMost(dur - 1000)
        positionS = ms / 1000.0
        if (ms < offsetMs) {
            // Before where this conversion begins: a new one from there.
            val t = item ?: return
            message = "Opening video..."
            openAt(t, triedConvert, ms)
            return
        }
        playback.seekTo(ms - offsetMs)
        if (dur > 0 && card.update(ms / 1000.0, dur / 1000.0)) {
            nextCardShown = card.shown
            nextCardSeconds = card.secondsLeft
        }
    }

    private fun togglePause() {
        if (playback.playing) {
            playback.pause()
            paused = true
            save()
            showHud()
        } else {
            playback.play()
            paused = false
        }
    }

    private fun showHud() {
        hud = true
        lastInputMs = nowMs()
    }

    private fun hideHud() {
        hud = false
        hudNextFocused = false
    }

    // ---------- audio and subtitles ----------

    private fun openMenu() {
        scrub.cancel()?.let { apply(it) }
        val entries = ArrayList<MenuEntry>()
        val audio = playback.tracks(TrackType.AUDIO)
        audio.forEach { entries += MenuEntry(TrackType.AUDIO, it, "Audio: ${it.label}", it.selected) }
        val text = playback.tracks(TrackType.TEXT)
        entries += MenuEntry(TrackType.TEXT, null, "Subtitles: Off", text.none { it.selected })
        text.forEach { entries += MenuEntry(TrackType.TEXT, it, "Subtitles: ${it.label}", it.selected) }
        menu = entries
        menuFocus = entries.indexOfFirst { it.selected }.coerceAtLeast(0)
        showHud()
    }

    private fun chooseTrack(e: MenuEntry) {
        playback.select(e.type, e.option)
        if (e.type == TrackType.TEXT) host.captionsChosen(e.option != null)
        menu = null
    }

    // ---------- next episode and Still watching ----------

    private fun hideNextCard() {
        card.hide()
        nextCardShown = false
    }

    private fun playNext(autoPlayed: Boolean) {
        val n = next ?: return
        save()
        load(n, host.resumeAt(n.id), autoPlayed)
    }

    override fun onEnded() {
        val t = item ?: return
        val st = story
        if (st != null && st.active) {
            st.filmEnd()
            return
        }
        host.finished(t.id, lengthS())
        nextCardShown = false
        when {
            next != null -> if (still.due(nowMs())) {
                stillShown = true
                stillFocus = 0
                showHud()
            } else playNext(true)
            t is Episode -> close(t.showId, saveFirst = false)
            else -> close(null, saveFirst = false)
        }
    }

    private fun stillChoose(cont: Boolean) {
        stillShown = false
        if (cont) {
            still.noteInput(nowMs())
            playNext(false)
        } else {
            close((item as? Episode)?.showId)
        }
    }

    override fun onError(network: Boolean, decode: Boolean) {
        val t = item ?: return
        if (network) {
            message = "Can't reach ${host.serverName()}"
            host.unreachable()
            showHud()
            return
        }
        val src = source
        if (decode && src != null && src.canConvert && !triedConvert) {
            // The TV cannot decode it (DTS audio, an odd codec): the server's conversion, from where it was.
            triedConvert = true
            val at = maxOf(resumeFallback.toLong() * 1000, posMs())
            message = "Converting on the server..."
            openAt(t, true, if (story != null) 0L else at, fallback = true)
            return
        }
        message = "This file would not play (codec not supported by the TV)."
        showHud()
    }

    // ---------- leaving ----------

    /** Records where the film got to (a story saves its own place). */
    private fun save() {
        val t = item ?: return
        val st = story
        if (st != null) {
            // An interactive film keeps its own place; one not yet known for the master or not has none to keep.
            if (st.active) st.saveNow(playback.positionMs.toInt())
            return
        }
        if (message == null) host.record(t.id, (posMs() / 1000).toInt(), lengthS())
    }

    /** Leaves the player: saves, releases the decoder and the network, and goes back. */
    fun close(showId: String?, saveFirst: Boolean = true) {
        if (leaving) return
        if (saveFirst) save()
        leaving = true
        loadJob?.cancel()
        playback.release()
        host.pushSoon()
        host.exit(showId)
    }

    /** The app went to the background (or the screen went away): save and release, without navigating. */
    fun release() {
        if (!leaving) {
            save()
            leaving = true
            host.pushSoon()
        }
        loadJob?.cancel()
        playback.release()
    }
}
