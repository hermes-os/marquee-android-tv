package marquee.core

import kotlin.math.ceil

/**
 * The player's rules as plain state over an injected clock: the
 * next-episode card, "Still watching?", and the Left/Right tap-or-hold
 * scrubber (the desktop's NextEpisodeCard, AutoPlayPolicy and SeekScrubber).
 * Ported from marquee-roku `components/lib/Player.brs`.
 */
class NextCard {
    var allowed = false
    var hidden = false
    var shown = false; private set
    var secondsLeft = 0; private set

    companion object {
        /** None under ten minutes or unknown, 30 s, 35 s from 40 minutes, 40 s from 50 minutes. */
        fun leadSeconds(duration: Double): Int = when {
            duration < 600 -> 0
            duration >= 3000 -> 40
            duration >= 2400 -> 35
            else -> 30
        }
    }

    /** Feeds the card the film's clock; true when [shown] or [secondsLeft] changed. */
    fun update(position: Double, duration: Double): Boolean {
        val lead = leadSeconds(duration)
        val inWindow = allowed && lead > 0 && position >= duration - lead && position <= duration
        val nowShown = inWindow && !hidden
        val secs = if (nowShown) ceil(maxOf(0.0, duration - position)).toInt() else 0
        val changed = nowShown != shown || secs != secondsLeft
        shown = nowShown
        secondsLeft = secs
        return changed
    }

    /** The viewer hid it: it stays away for the rest of the episode. */
    fun hide() {
        hidden = true
        shown = false
        secondsLeft = 0
    }
}

/** Due after three auto-played episodes in a row AND 90 minutes with no key press. */
class StillWatching(clockMs: Long) {
    var lastInputMs = clockMs; private set
    var autoPlayed = 0; private set

    companion object {
        const val AUTOPLAYED = 3
        const val IDLE_MS = 5_400_000L
    }

    fun noteInput(clockMs: Long) { lastInputMs = clockMs; autoPlayed = 0 }
    fun noteAutoPlayed() { autoPlayed++ }
    fun due(clockMs: Long) = autoPlayed >= AUTOPLAYED && clockMs - lastInputMs >= IDLE_MS
}

/**
 * A tap of Left steps back 10 s and of Right forward 30 s; a hold of more
 * than half a second scrubs with the film paused, one tick every 100 ms of
 * 1 s for the first ten ticks, then 2, 5 and 10 s, and letting go seeks there.
 * Rewind and fast-forward latch the same scrub (each press one speed faster,
 * three speeds) until OK or Play lands it.
 */
class Scrubber {
    sealed class Action {
        /** A hold became a scrub: pause and preview [target]. */
        data class Begin(val target: Double) : Action()
        data class Preview(val target: Double) : Action()
        data class Skip(val by: Int) : Action()
        data class Seek(val to: Double, val resume: Boolean) : Action()
        data class Cancel(val resume: Boolean) : Action()
    }

    companion object {
        const val HOLD_MS = 500L
        const val TICK_MS = 100L
        fun step(tick: Int): Double = when {
            tick < 10 -> 1.0
            tick < 25 -> 2.0
            tick < 45 -> 5.0
            else -> 10.0
        }
    }

    var dir = 0; private set
    private var pressedAt = 0L
    var scrubbing = false; private set
    private var start = 0L
    private var ticks = 0
    var target = 0.0; private set
    var position = 0.0
    var duration = 0.0
    var paused = false
    private var wasPaused = false
    var latched = false; private set
    private var speed = 0
    private var latchStart = 0L

    private fun clamp(v: Double): Double {
        var x = if (v < 0) 0.0 else v
        if (duration > 0 && x > duration) x = duration
        return x
    }

    /** Left (-1) or Right (+1) went down. A second key while one is held is ignored. */
    fun press(direction: Int, clockMs: Long) {
        if (direction != -1 && direction != 1) return
        if (dir != 0 || latched) return
        dir = direction
        pressedAt = clockMs
    }

    /** What the clock made due. */
    fun poll(clockMs: Long): Action? {
        if (latched) return pollLatched(clockMs)
        if (dir == 0) return null
        var began = false
        if (!scrubbing) {
            if (clockMs - pressedAt < HOLD_MS) return null
            scrubbing = true
            start = pressedAt + HOLD_MS
            ticks = 0
            target = position
            wasPaused = paused
            began = true
        }
        val due = ((clockMs - start) / TICK_MS).toInt() + 1
        while (ticks < due) {
            target = clamp(target + dir * step(ticks))
            ticks++
        }
        return if (began) Action.Begin(target) else Action.Preview(target)
    }

    /** The key came up: a skip for a tap, a seek at the end of a hold, null when it was not the key held. */
    fun release(direction: Int, clockMs: Long): Action? {
        if (dir == 0 || dir != direction || latched) return null
        poll(clockMs)
        if (scrubbing) {
            val landing = target
            val resume = !wasPaused
            end()
            return Action.Seek(landing, resume)
        }
        end()
        return Action.Skip(if (direction < 0) -10 else 30)
    }

    /** Ends a hold without seeking (a menu opened, the player closed). */
    fun cancel(): Action? {
        val was = scrubbing
        val resume = was && !wasPaused
        end()
        return if (was) Action.Cancel(resume) else null
    }

    private fun end() {
        dir = 0
        scrubbing = false
        latched = false
        speed = 0
        ticks = 0
        target = position
    }

    /** Rewind (-1) or fast-forward (+1). */
    fun latch(direction: Int, clockMs: Long): Action? {
        if (dir != 0 && !latched) return null
        if (latched && dir == direction) {
            if (speed < 3) speed++
            latchStart = clockMs
            ticks = 0
            return Action.Preview(target)
        }
        val began = !latched
        if (began) {
            target = position
            wasPaused = paused
        }
        latched = true
        scrubbing = true
        dir = direction
        speed = 1
        latchStart = clockMs
        ticks = 0
        return if (began) Action.Begin(target) else Action.Preview(target)
    }

    private fun pollLatched(clockMs: Long): Action {
        val stepBy = when { speed >= 3 -> 10.0; speed == 2 -> 5.0; else -> 2.0 }
        val due = ((clockMs - latchStart) / TICK_MS).toInt()
        while (ticks < due) {
            target = clamp(target + dir * stepBy)
            ticks++
        }
        return Action.Preview(target)
    }

    /** OK or Play while latched: lands the scrub. */
    fun commit(): Action? {
        if (!latched) return null
        val landing = target
        val resume = !wasPaused
        end()
        return Action.Seek(landing, resume)
    }
}

object Tracks {
    private val indexSuffix = Regex("\\(\\d+\\)$")

    /** A track name as the menu shows it, without container prefixes and index suffixes. */
    fun label(name: String?): String {
        if (name == null) return ""
        var s = name.trim()
        if (s.startsWith("#uniq:")) s = s.substring(6)
        return indexSuffix.replace(s, "").trim()
    }
}
