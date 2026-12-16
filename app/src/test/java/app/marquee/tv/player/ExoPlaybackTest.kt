package app.marquee.tv.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import app.marquee.tv.state.StreamSource
import app.marquee.tv.testing.MediaFiles
import app.marquee.tv.testing.runMainFor
import app.marquee.tv.testing.runMainUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Collections

/** What the player reported, in order. */
class Events : Playback.Listener {
    val list: MutableList<String> = Collections.synchronizedList(ArrayList())
    override fun onReady() { list += "ready" }
    override fun onEnded() { list += "ended" }
    override fun onError(network: Boolean, decode: Boolean) { list += "error network=$network decode=$decode" }
    val errors get() = list.filter { it.startsWith("error") }
}

/**
 * The real Media3 player ([ExoPlayback]) on a TV that decodes H.264 and AAC,
 * over real HTTP: a file it can play, and a server's conversion while the
 * server is still writing it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExoPlaybackTest {
    // Media3's stand-in decoders: video passes through, audio decoders drop their samples.
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val media = MediaFiles()
    private val events = Events()
    private val pb = ExoPlayback(ApplicationProvider.getApplicationContext<Context>(), { null }, passthrough = false).also { it.listener = events }

    @After fun close() {
        pb.release()
        media.close()
    }

    private fun conversion() = StreamSource("${media.url}/hls/index.m3u8", true, emptyList(), false)

    @Test fun `a file the TV can decode plays, with its length and its audio`() {
        pb.open(StreamSource("${media.url}/film.mp4", false, emptyList(), true), 0, null)
        runMainUntil("ready") { "ready" in events.list }
        assertEquals(emptyList<String>(), events.errors)
        assertEquals(3000.0, pb.durationMs.toDouble(), 200.0)
        assertEquals(1, pb.tracks(TrackType.AUDIO).size)
    }

    // Under Robolectric a stream goes to READY only once all of it is loaded,
    // so these wait on what the player asks the server for, and on READY only
    // once the conversion is done.

    @Test fun `a conversion still being written starts at the beginning, and its length is unknown until it is done`() {
        // Half the film converted. As a live stream Media3 would start three
        // segments from the newest (seg 3, 6 s in) and report 12 s as the length.
        media.converted = 6
        media.done = false
        pb.open(conversion(), 0, null)
        runMainUntil("the first segment") { media.segments.isNotEmpty() }
        runMainFor(300)
        assertTrue("Media3 takes it for a live stream", pb.exo.isCurrentMediaItemLive)
        assertEquals("seg_00000.ts", media.segments.first())
        assertTrue("at the beginning: ${pb.positionMs}", pb.positionMs < MediaFiles.SEGMENT_MS)
        assertEquals("not the converted part's 12 s", -1L, pb.durationMs)

        media.converted = 9
        runMainUntil("the new segments") { "seg_00008.ts" in media.segments }
        assertEquals("still converting", -1L, pb.durationMs)

        media.converted = MediaFiles.SEGMENTS
        media.done = true
        runMainUntil("ready") { "ready" in events.list }
        assertEquals(MediaFiles.FILM_MS.toDouble(), pb.durationMs.toDouble(), 200.0)
        assertTrue("played from the beginning: ${pb.positionMs}", pb.positionMs < 5000)
        assertEquals(emptyList<String>(), events.errors)
    }

    @Test fun `a resume point past what is converted waits there, then plays from there`() {
        media.converted = 6
        media.done = false
        pb.open(conversion(), 18_000, null)
        runMainFor(2500)
        assertEquals(18_000L, pb.positionMs)
        assertEquals(-1L, pb.durationMs)
        assertEquals("nothing to fetch there yet", emptyList<String>(), media.segments)

        media.converted = 11
        runMainUntil("a segment") { media.segments.isNotEmpty() }
        assertEquals("from the resume point's segment", "seg_00009.ts", media.segments.first())
        media.converted = MediaFiles.SEGMENTS
        media.done = true
        runMainUntil("ready") { "ready" in events.list }
        assertTrue(pb.positionMs >= 18_000)
        assertFalse("seg_00000.ts" in media.segments)
        assertEquals(emptyList<String>(), events.errors)
    }
}
