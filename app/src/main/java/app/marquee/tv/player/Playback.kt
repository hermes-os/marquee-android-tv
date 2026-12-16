package app.marquee.tv.player

import app.marquee.tv.state.StreamSource

enum class TrackType { AUDIO, TEXT }

/** A track the menu offers; [id] is the player's own handle for it. */
data class TrackOption(val id: String, val label: String, val selected: Boolean)

/**
 * The video player as the player rules drive it. [ExoPlayback] is Media3's
 * ExoPlayer; tests hand in a fake. Positions are ms; -1 is unknown.
 */
interface Playback {
    interface Listener {
        fun onReady() {}
        fun onEnded() {}
        /** [network]: the server could not be reached; [decode]: the TV cannot play the file as it is. */
        fun onError(network: Boolean, decode: Boolean) {}
    }

    var listener: Listener?
    val positionMs: Long
    val durationMs: Long
    val playing: Boolean
    val released: Boolean

    /** Opens [source] at [startMs] and plays; [captions] true/false turns subtitles on or off, null leaves them. */
    fun open(source: StreamSource, startMs: Long, captions: Boolean?)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setMuted(muted: Boolean)
    fun tracks(type: TrackType): List<TrackOption>
    /** Selects a track; null turns subtitles off. */
    fun select(type: TrackType, option: TrackOption?)
    /** Stops and frees the decoder and the network. Safe to call more than once. */
    fun release()
}
