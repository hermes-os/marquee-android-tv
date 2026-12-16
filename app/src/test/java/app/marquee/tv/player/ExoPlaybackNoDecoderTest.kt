package app.marquee.tv.player

import android.content.Context
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.marquee.tv.state.StreamSource
import app.marquee.tv.testing.MediaFiles
import app.marquee.tv.testing.TestLibrary
import app.marquee.tv.testing.runMainFor
import app.marquee.tv.testing.runMainUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import marquee.core.Episode
import marquee.core.Library
import marquee.core.Story
import marquee.core.StoryMap
import marquee.core.Title
import marquee.core.Watch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * The real Media3 player on a TV that decodes the film's H.264 video but
 * has no decoder for its audio (as with DTS or TrueHD and no receiver).
 * Media3 itself plays such a file on without sound; the player must take it
 * for a file it cannot play and turn to the server's conversion.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExoPlaybackNoDecoderTest {
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withCodecs(listOf(ShadowMediaCodecConfig.CODEC_INFO_AVC), emptyList())

    private val media = MediaFiles()
    private val pb = ExoPlayback(ApplicationProvider.getApplicationContext<Context>(), { null }, passthrough = false)

    @After fun close() {
        pb.release()
        media.close()
    }

    @Test fun `a file whose audio the TV cannot decode is a decode error, not a silent film`() {
        val events = Events()
        pb.listener = events
        pb.open(StreamSource("${media.url}/film.mp4", false, emptyList(), true), 0, null)
        runMainUntil("an error") { events.errors.isNotEmpty() }
        assertEquals(listOf("error network=false decode=true"), events.errors)
        runMainFor(300)
        assertEquals("one report", 1, events.errors.size)
    }

    @Test fun `the player turns to the server's conversion, and says so when that will not play either`() {
        val asked = Collections.synchronizedList(ArrayList<Boolean>())
        val host = object : PlayerHost {
            override suspend fun stream(t: Title, convert: Boolean, fromS: Int): StreamSource {
                asked += convert
                return if (convert) StreamSource("${media.url}/hls/index.m3u8", true, emptyList(), false)
                else StreamSource("${media.url}/film.mp4", false, emptyList(), true)
            }
            override fun length(t: Title) = 0
            override fun record(id: String, posS: Int, durS: Int) = Unit
            override fun finished(id: String, durS: Int) = Unit
            override fun nextEpisode(ep: Episode): Episode? = null
            override fun resumeAt(id: String) = 0
            override fun storyMap(t: Title): StoryMap? = null
            override fun savedStory(t: Title): Story.Saved? = null
            override fun saveStory(text: String, progress: Watch?, itemId: String) = Unit
            override fun storyDone(itemId: String, runtimeSecs: Int) = Unit
            override fun captionsDefault(): Boolean? = null
            override fun captionsChosen(on: Boolean) = Unit
            override fun unreachable() = Unit
            override fun serverName() = "Test Server"
            override fun showTitle(ep: Episode) = ""
            override fun pushSoon() = Unit
            override fun exit(showId: String?) = Unit
        }
        val player = PlayerController(pb, host, CoroutineScope(Dispatchers.Unconfined), System::currentTimeMillis)
        player.load(Library.build(TestLibrary.catalog()).byId.getValue("arrival"), 0, autoPlayed = false)
        runMainUntil("the conversion") { asked == listOf(false, true) }
        // The conversion's audio is AAC, which this TV cannot decode either.
        runMainUntil("the message") { player.message == "This file would not play (codec not supported by the TV)." }
        assertTrue("the conversion was fetched", media.segments.isNotEmpty())
        assertEquals(listOf(false, true), asked)
    }
}
