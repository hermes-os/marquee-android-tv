package marquee.core

/** The remote's keys as the player rules read them. */
enum class RemoteKey { LEFT, RIGHT, UP, DOWN, OK, BACK, PLAY, REWIND, FAST_FORWARD, MENU }

/**
 * What the story needs from the player around it. Positions are ms on the
 * master; every call comes on the player's thread.
 */
interface StoryHost {
    /** An accurate seek to [ms] on the master. */
    fun seekTo(ms: Long)
    /** Black and silent while a jump lands, so no frame of a wrong segment shows. */
    fun cover(on: Boolean)
    /** The profile's story text, and the watch record to keep beside it (null: none yet). */
    fun saveStory(text: String, progress: Watch?)
    /** An ending's credits: the film is watched and the story forgotten. */
    fun storyDone(runtimeSecs: Int)
    /** The credits' exit, or the master's end: close the player. */
    fun exitFilm()
}

/**
 * One interactive film playing: the story engine driven by the film's clock,
 * the way marquee-roku's StoryUi drives it. The player polls [onPosition]
 * often (every 40 ms or so) while the story is active, so a segment's end is
 * caught within a frame or two of its last.
 *
 * Starts pending: the file's length decides whether it is the all-segments
 * master ([onDuration]); anything else plays as a normal film.
 */
class StoryPlayback(
    val map: StoryMap,
    val itemId: String,
    saved: Story.Saved?,
    /** The film's own resume point (s), for a file that turns out not to be the master. */
    private val fallbackSecs: Int,
    private val host: StoryHost,
    private val nowMs: () -> Long,
    private val nowSecs: () -> Long = { nowMs() / 1000 },
) {
    var pending = true; private set
    var st: StoryState? = saved?.story; private set
    private val startMs: Int = saved?.let { Story.resumeMs(map, it.story, it.posMs) } ?: 0
    private var seekTo = -1
    private var seekAt = 0L
    private var seekNear = false
    private var jumped = false
    private var lastMs = -1
    private var savedAt = nowMs()
    /** An ending's credits played: watched, nothing more to save. */
    var done = false; private set
    /** The story is over: the film closed, or the file was not the master. */
    var ended = false; private set
    /** Where the remote's focus is on the open choices (or the digit for a code). */
    var focus = 0; private set
    var digits = ""; private set
    private var pickShownUntil = 0L
    private var lastPosMs = 0

    val active get() = !pending && !ended && st != null

    /** The file has started: to where the story was left. */
    fun begin() {
        if (startMs > 0) jumpTo(startMs)
    }

    sealed class DurationOutcome {
        object Waiting : DurationOutcome()
        object Story : DurationOutcome()
        /** Not the master: play it as a film, from [seekSecs] when not null. */
        data class NormalFilm(val seekSecs: Int?) : DurationOutcome()
    }

    /** The player learned the file's length. */
    fun onDuration(durationSecs: Double): DurationOutcome {
        if (!pending) return DurationOutcome.Story
        if (durationSecs <= 0) return DurationOutcome.Waiting
        if (map.isMaster(durationSecs)) {
            pending = false
            if (st == null) st = Story.new(map)
            saveNow(lastPosMs)
            return DurationOutcome.Story
        }
        val sought = startMs > 0
        ended = true
        host.cover(false)
        return DurationOutcome.NormalFilm(if (fallbackSecs > 0 || sought) fallbackSecs else null)
    }

    private fun jumpTo(ms: Int) {
        seekTo = ms
        seekAt = nowMs()
        seekNear = false
        jumped = true
        lastMs = -1
        host.cover(true)
        host.seekTo((ms + Story.SEEK_PAD_MS).toLong())
    }

    /** A position report. */
    fun onPosition(posMs: Long) {
        val ms = posMs.toInt()
        lastPosMs = ms
        if (!active) return
        val st = st!!
        val seg = map.segs[st.seg]!!
        if (seekTo >= 0) {
            // Reports from before the seek come in for a moment after it.
            val landed = if (seekNear) kotlin.math.abs(ms - seekTo) <= 1500 else ms >= seg.s - 5000 && ms <= seg.e
            if (!landed && nowMs() - seekAt < 6000) return
            seekTo = -1
        }
        if (ms < seg.s) {
            if (jumped) host.cover(true)
            return
        }
        host.cover(false)
        if (lastMs >= 0 && ms > lastMs && ms - lastMs < 3000) st.played += (ms - lastMs) / 1000.0
        lastMs = ms
        for (ev in Story.tick(map, st, ms)) {
            event(ev)
            if (!active) return
        }
        if (Story.boundaryDue(map, st, ms)) {
            moveOn()
            return
        }
        if (nowMs() - savedAt >= 30_000) saveNow(ms)
    }

    private fun event(ev: Story.Event) {
        when (ev) {
            is Story.Event.ChoiceOpen -> {
                focus = map.momentsOf(st!!.seg)[ev.index].d
                digits = ""
                pickShownUntil = 0
            }
            is Story.Event.ChoiceEnd -> Unit
            is Story.Event.Action -> if (ev.action == "exitToPostPlay") filmEnd()
        }
    }

    private fun moveOn() {
        val st = st!!
        val adv = Story.advance(map, st)
        lastMs = -1
        if (adv == null) {
            filmEnd()
            return
        }
        if (map.segs[adv.seg]!!.credits) markDone()
        if (adv.jump) jumpTo(adv.to) else jumped = false
        saveNow(adv.to)
    }

    private fun markDone() {
        if (done) return
        done = true
        host.storyDone(map.runtime)
    }

    /** The master's last frame, or the credits' exit. */
    fun filmEnd() {
        markDone()
        ended = true
        host.exitFilm()
    }

    /** Saves where the story stands, and from two minutes in the progress Home shows. */
    fun saveNow(posMsIn: Int) {
        val st = st ?: return
        if (pending || done || ended) return
        val seg = map.segs[st.seg]!!
        var posMs = if (seekTo >= 0) seg.s else posMsIn
        if (posMs < seg.s || posMs >= seg.e) posMs = seg.s
        val progress = if (st.played >= WatchRules.MIN_RESUME_S) Watch(Story.progressSecs(map, st), map.runtime, false, nowSecs()) else null
        host.saveStory(Story.encode(map, st, itemId, posMs), progress)
        savedAt = nowMs()
    }

    // ---------- the choices ----------

    class Overlay(val moment: StoryMap.Moment, val countdown: Story.Countdown, val focus: Int, val digits: String, val picked: Int)

    /** What the choice overlay shows at [ms], or null when nothing does. */
    fun overlay(ms: Long): Overlay? {
        if (!active) return null
        val st = st!!
        val mo = Story.openChoice(map, st) ?: return null
        val cd = Story.countdown(mo, ms.toInt())
        val pickShowing = st.picked && nowMs() < pickShownUntil
        if (!cd.visible && !pickShowing) return null
        return Overlay(mo, cd, focus, digits, if (st.picked) st.pick else -1)
    }

    /** The remote while the choices show: Left and Right move, OK picks. False: not the story's key. */
    fun key(key: RemoteKey, posMs: Long): Boolean {
        if (overlay(posMs) == null) return false
        val st = st!!
        val mo = Story.openChoice(map, st) ?: return false
        if (key == RemoteKey.BACK || key == RemoteKey.PLAY || key == RemoteKey.MENU) return false
        if (st.picked) return true
        val count = if (mo.code != null) 10 else mo.ch.size
        when (key) {
            RemoteKey.LEFT -> if (focus > 0) focus--
            RemoteKey.RIGHT -> if (focus < count - 1) focus++
            RemoteKey.OK -> if (mo.code != null) {
                digits += focus.toString()
                if (digits.length >= mo.code.length) choose(Story.codeChoice(mo, digits))
            } else choose(focus)
            else -> Unit
        }
        return true
    }

    private fun choose(index: Int) {
        val how = Story.pick(map, st!!, index)
        if (how == Story.PickTiming.NONE) return
        pickShownUntil = nowMs() + 1500
        if (how == Story.PickTiming.NOW) moveOn()
    }

    // ---------- the controls in segment time ----------

    /** Where the controls stand: the segment's own time while a story plays (s). */
    fun clockPos(posSecs: Double): Double {
        if (!active) return posSecs
        return maxOf(0.0, posSecs - map.segs[st!!.seg]!!.s / 1000.0)
    }

    fun clockDur(durSecs: Double): Double {
        if (!active) return durSecs
        val seg = map.segs[st!!.seg]!!
        return (seg.e - seg.s) / 1000.0
    }

    /** A seek to [target] seconds of the segment: back to its start at most, on to the next moment at most. */
    fun seekView(target: Double, posSecs: Double) {
        if (!active) return
        val st = st!!
        val seg = map.segs[st.seg]!!
        val r = Story.seekRange(map, st)
        val cur = clockPos(posSecs)
        var ms = seg.s + (target * 1000).toInt()
        if (ms < r.lo) ms = r.lo
        if (ms > r.hi) ms = r.hi
        // On with nowhere further to go (a choice point counts down unanswered): no seek.
        if (target > cur && r.hi <= seg.s + (cur * 1000).toInt() + 250) return
        for (ev in Story.seek(map, st, ms)) event(ev)
        seekTo = ms
        seekAt = nowMs()
        seekNear = true
        lastMs = -1
        host.seekTo((if (ms == seg.s) ms + Story.SEEK_PAD_MS else ms).toLong())
    }
}
