package app.marquee.tv.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.marquee.tv.state.StreamSource
import marquee.core.Redact

/**
 * Media3's ExoPlayer behind [Playback]. A request to the /api/v1 server in
 * use gets the device token in its Authorization header ([authFor]); nothing
 * else does, and no URL carries it. [passthrough] false keeps the audio to
 * PCM stereo the TV decodes (no AC-3/DTS passthrough to a receiver).
 *
 * Two things Media3 does not report as errors are made into what the
 * player rules expect:
 *  - A file with a video or an audio track the TV has no decoder for
 *    (Media3 skips the track and plays on, silent or black) is a decode
 *    error, so the server's conversion takes over.
 *  - A server's conversion is served while ffmpeg writes it, as a growing
 *    playlist without an end, which Media3 plays as a live stream: from its
 *    newest part, with the length of what exists so far. Here it starts at
 *    the beginning (or where asked), and its length is unknown (-1) until
 *    the conversion is done.
 */
@OptIn(UnstableApi::class)
class ExoPlayback(
    context: Context,
    authFor: (String) -> String?,
    passthrough: Boolean,
) : Playback {
    private val dataSource = ResolvingDataSource.Factory(
        DefaultHttpDataSource.Factory()
            .setUserAgent("Marquee Android TV")
            // Media3's own redirect loop (cross-protocol mode) re-sends every
            // header to wherever it is sent. Off, the platform's connection
            // follows same-scheme redirects and drops Authorization when the
            // host changes, so the token stays with the server in use.
            .setAllowCrossProtocolRedirects(false)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000),
    ) { spec ->
        val tok = authFor(spec.uri.toString())
        if (tok != null) spec.withAdditionalHeaders(mapOf("Authorization" to "Bearer $tok")) else spec
    }

    private val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
            val b = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            @Suppress("DEPRECATION")
            if (!passthrough) b.setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            return b.build()
        }
    }

    val exo: ExoPlayer = ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
        .build()

    override var listener: Playback.Listener? = null
    override var released = false; private set
    private var pendingCaptions: Boolean? = null
    private var readySent = false
    private var undecodable = false

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !readySent) {
                    readySent = true
                    listener?.onReady()
                }
                if (state == Player.STATE_ENDED) listener?.onEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                val code = error.errorCode
                Log.w("Marquee", "player error $code ${Redact.text(error.message)}")
                val network = code in 2000..2999 && code != PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                val decode = code in 3000..3999 || code in 4000..4999 || code in 5000..5999
                listener?.onError(network, decode)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!undecodable && noDecoder(tracks)) {
                    undecodable = true
                    Log.w("Marquee", "player: no decoder for the file's video or audio")
                    exo.stop()
                    listener?.onError(network = false, decode = true)
                    return
                }
                val want = pendingCaptions ?: return
                if (tracks.groups.none { it.type == C.TRACK_TYPE_TEXT }) return
                pendingCaptions = null
                if (want) tracks(TrackType.TEXT).firstOrNull()?.let { select(TrackType.TEXT, it) } else select(TrackType.TEXT, null)
            }
        })
    }

    override val positionMs: Long get() = if (released) 0 else exo.currentPosition
    /** The file's length; -1 while it is unknown, which includes a conversion still being written (a dynamic window). */
    override val durationMs: Long
        get() = if (released || exo.isCurrentMediaItemDynamic) -1 else exo.duration.let { if (it == C.TIME_UNSET) -1 else it }
    override val playing: Boolean get() = !released && exo.playWhenReady && exo.playbackState != Player.STATE_ENDED

    override fun open(source: StreamSource, startMs: Long, captions: Boolean?) {
        if (released) return
        val item = MediaItem.Builder()
            .setUri(source.uri)
            .apply {
                if (source.hls) {
                    setMimeType(MimeTypes.APPLICATION_M3U8)
                    // A growing playlist is a live window to Media3, and a start at 0 means
                    // "the window's default place", which for a live window is three segments
                    // from its newest. Asking to stay as far behind the newest as the window
                    // allows makes that default place the beginning. (Marquee's server also
                    // says so in the playlist; Tape Machine's does not.)
                    setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(FROM_THE_START_MS).build())
                }
            }
            .setSubtitleConfigurations(
                source.subtitles.map {
                    MediaItem.SubtitleConfiguration.Builder(it.uri.toUri())
                        .setMimeType(if (it.vtt) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                        .setLanguage(it.language.ifEmpty { null })
                        .setLabel(it.label)
                        .build()
                },
            )
            .build()
        readySent = false
        undecodable = false
        pendingCaptions = captions
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverrides().build()
        exo.setMediaItem(item, startMs.coerceAtLeast(0))
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun play() { if (!released) exo.play() }
    override fun pause() { if (!released) exo.pause() }
    override fun seekTo(ms: Long) { if (!released) exo.seekTo(ms.coerceAtLeast(0)) }
    override fun setMuted(muted: Boolean) { if (!released) exo.volume = if (muted) 0f else 1f }

    override fun tracks(type: TrackType): List<TrackOption> {
        if (released) return emptyList()
        val want = if (type == TrackType.AUDIO) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        val out = ArrayList<TrackOption>()
        exo.currentTracks.groups.forEachIndexed { g, group ->
            if (group.type != want) return@forEachIndexed
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val f = group.getTrackFormat(i)
                val base = f.label ?: f.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "Track ${out.size + 1}"
                val extra = if (type == TrackType.AUDIO && f.channelCount > 0) " (" + when (f.channelCount) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${f.channelCount} ch" } + ")" else ""
                out += TrackOption("$g:$i", base + extra, group.isTrackSelected(i))
            }
        }
        return out
    }

    override fun select(type: TrackType, option: TrackOption?) {
        if (released) return
        val c = if (type == TrackType.AUDIO) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        val b = exo.trackSelectionParameters.buildUpon()
        if (option == null) {
            b.setTrackTypeDisabled(c, true)
        } else {
            val (g, i) = option.id.split(':').map { it.toInt() }
            val group = exo.currentTracks.groups.getOrNull(g) ?: return
            b.setTrackTypeDisabled(c, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
        }
        exo.trackSelectionParameters = b.build()
    }

    /** The file has a video or an audio track, and the TV can decode none of that kind. */
    private fun noDecoder(tracks: Tracks): Boolean =
        listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO).any { tracks.containsType(it) && !tracks.isTypeSupported(it, true) }

    override fun release() {
        if (released) return
        released = true
        listener = null
        exo.stop()
        exo.release()
    }

    private companion object {
        /** Further behind a live edge than any film is long (100 days); Media3 holds it to the window. */
        const val FROM_THE_START_MS = 100L * 24 * 3600 * 1000
    }
}
