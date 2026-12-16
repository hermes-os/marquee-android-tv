package app.marquee.tv.player

import app.marquee.tv.state.StreamSource
import app.marquee.tv.testing.FakePlayback
import app.marquee.tv.testing.TestLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import marquee.core.Episode
import marquee.core.Library
import marquee.core.Movie
import marquee.core.Policy
import marquee.core.RemoteKey
import marquee.core.Shows
import marquee.core.StillWatching
import marquee.core.Story
import marquee.core.StoryMap
import marquee.core.Title
import marquee.core.Watch
import marquee.core.WatchRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's rules over a fake film and a fake clock. */
class PlayerControllerTest {
    private val lib = Library.build(TestLibrary.catalog())
    private val vis = lib.visible(Policy.ADULT)
    private var clock = 1_000_000L
    private val bsMs = 18_734_240L

    private inner class Host : PlayerHost {
        val records = ArrayList<Triple<String, Int, Int>>()
        val finished = ArrayList<String>()
        var exited: String? = "not yet"
        var unreachable = 0
        var convertAsked = false
        var captionsChosen: Boolean? = null
        var story: String? = null
        var storyProgress: Watch? = null
        var reachable = true

        /** Server conversions can begin part-way (Marquee's server), else they begin at the start (Tape Machine). */
        var convertsFrom = false
        /** Every title plays through the server's conversion (the Stereo setting). */
        var alwaysConvert = false
        val asked = ArrayList<Pair<Boolean, Int>>()
        val lengths = HashMap<String, Int>()

        override suspend fun stream(t: Title, convert: Boolean, fromS: Int): StreamSource? {
            asked += convert to fromS
            if (!reachable) return null
            if (convert) convertAsked = true
            val video = (t as? Movie)?.video ?: (t as Episode).video
            val conv = convert || alwaysConvert
            val start = if (conv && convertsFrom) fromS else 0
            return StreamSource(if (conv) "$video.m3u8" else video, conv, emptyList(), canConvert = !conv, startMs = start * 1000L)
        }
        override fun length(t: Title) = lengths[t.id] ?: 0
        override fun record(id: String, posS: Int, durS: Int) { records += Triple(id, posS, durS) }
        override fun finished(id: String, durS: Int) { finished += id }
        override fun nextEpisode(ep: Episode): Episode? = Shows.nextEpisode(lib, vis, ep)
        override fun resumeAt(id: String) = 0
        override fun storyMap(t: Title): StoryMap? = (t as? Movie)?.let { StoryMap.forTitle(it.title, it.year) }
        override fun savedStory(t: Title): Story.Saved? = storyMap(t)?.let { Story.decode(it, story, t.id) }
        override fun saveStory(text: String, progress: Watch?, itemId: String) {
            story = text
            if (progress != null) storyProgress = progress
        }
        override fun storyDone(itemId: String, runtimeSecs: Int) { finished += itemId }
        override fun captionsDefault(): Boolean? = null
        override fun captionsChosen(on: Boolean) { captionsChosen = on }
        override fun unreachable() { unreachable++ }
        override fun serverName() = "Test Server"
        override fun showTitle(ep: Episode) = lib.show(ep.showId)?.title ?: ""
        override fun pushSoon() = Unit
        override fun exit(showId: String?) { exited = showId }
    }

    private val host = Host()
    /** Each stream's length by its URL; -1: the server is still converting it. */
    private val streamLengths = hashMapOf("${TestLibrary.ROOT}/v/bandersnatch.mp4" to bsMs)
    private val film = FakePlayback(streamLengths)
    private val player = PlayerController(film, host, CoroutineScope(Dispatchers.Unconfined), { clock })

    private fun title(id: String) = lib.byId[id]!!

    /** Plays [ms] on in 40 ms ticks, as the screen does. */
    private fun play(ms: Long) {
        var left = ms
        while (left > 0) {
            film.advance(40)
            clock += 40
            player.tick(clock)
            left -= 40
        }
    }

    private fun press(k: RemoteKey) {
        player.key(k, true)
        clock += 50
        player.key(k, false)
    }

    @Test fun `opens at the resume point and records the place every 10 seconds`() {
        player.load(title("arrival"), 600, autoPlayed = false)
        assertEquals(600_000L, film.opened.single().second)
        assertEquals("Arrival", player.heading)
        assertEquals("2016", player.subheading)
        assertNull("the opening message goes when the film is ready", player.message)
        play(12_000)
        assertEquals(Triple("arrival", 610, 1800), host.records.single())
    }

    @Test fun `Left goes back 10 seconds and Right on 30, a hold scrubs`() {
        player.load(title("arrival"), 600, autoPlayed = false)
        play(1000)
        press(RemoteKey.RIGHT)
        assertEquals(631_000L, film.positionMs)
        press(RemoteKey.LEFT)
        assertEquals(621_000L, film.positionMs)
        // A hold: the film pauses and the preview runs on until the key comes up.
        player.key(RemoteKey.RIGHT, true)
        repeat(30) { clock += 40; player.tick(clock) }
        assertFalse(film.playing)
        val preview = player.scrubPreview!!
        assertTrue(preview > 621.0)
        player.key(RemoteKey.RIGHT, false)
        assertTrue(film.playing)
        assertTrue(film.positionMs >= (preview * 1000).toLong() - 1000)
    }

    @Test fun `Back closes the controls, then leaves, saving the place and freeing the player`() {
        player.load(title("arrival"), 0, autoPlayed = false)
        play(65_000)
        assertTrue(player.hud.not())
        press(RemoteKey.OK)
        assertFalse("OK pauses", film.playing)
        assertTrue(player.hud)
        press(RemoteKey.BACK)
        assertFalse(player.hud)
        press(RemoteKey.BACK)
        assertNull("left to the page it came from", host.exited)
        assertTrue(film.released)
        assertEquals(65, host.records.last().second)
    }

    @Test fun `the controls hide five seconds after the last key while playing`() {
        player.load(title("arrival"), 0, autoPlayed = false)
        play(4000)
        assertTrue(player.hud)
        play(2000)
        assertFalse(player.hud)
    }

    @Test fun `the next-episode card comes 30 seconds before the end, and OK plays the next`() {
        player.load(title("bluey-s1e1"), 0, autoPlayed = false)
        assertEquals("Bluey  ·  S1 E1", player.subheading)
        assertEquals("bluey-s1e2", player.next?.id)
        film.seekTo(1_800_000L - 32_000)
        play(1000)
        assertFalse(player.nextCardShown)
        play(2000)
        assertTrue(player.nextCardShown)
        press(RemoteKey.OK)
        assertEquals("${TestLibrary.ROOT}/v/bluey-2.mp4", film.opened.last().first.uri)
        assertEquals("bluey-s1e2", player.item?.id)
    }

    @Test fun `Back hides the card and the episode plays to its end, then the next starts by itself`() {
        player.load(title("bluey-s1e1"), 0, autoPlayed = false)
        film.seekTo(1_800_000L - 20_000)
        play(1000)
        assertTrue(player.nextCardShown)
        press(RemoteKey.BACK)
        assertFalse(player.nextCardShown)
        play(20_000)
        assertEquals(listOf("bluey-s1e1"), host.finished)
        assertEquals("bluey-s1e2", player.item?.id)
    }

    @Test fun `Still watching asks after three auto-played episodes and 90 minutes without a key`() {
        player.load(title("bluey-s1e1"), 0, autoPlayed = false)
        repeat(StillWatching.AUTOPLAYED) {
            clock += StillWatching.IDLE_MS / StillWatching.AUTOPLAYED
            film.seekTo(1_799_000L)
            play(2000)
        }
        assertEquals("bluey-s1e4", player.item?.id)
        assertFalse(player.stillShown)
        film.seekTo(1_799_000L)
        play(2000)
        assertTrue(player.stillShown)
        assertEquals("bluey-s1e4", player.item?.id)
        press(RemoteKey.RIGHT)
        press(RemoteKey.OK)
        assertEquals("Stop goes back to the show", "bluey", host.exited)
    }

    @Test fun `the last episode's end goes back to its show page`() {
        player.load(title("bluey-s1e5"), 0, autoPlayed = false)
        assertNull(player.next)
        film.seekTo(1_799_000L)
        play(2000)
        assertEquals("bluey", host.exited)
        assertTrue(film.released)
    }

    @Test fun `a file the TV cannot decode reopens through the server's conversion, where it was`() {
        player.load(title("matrix"), 0, autoPlayed = false)
        play(20_000)
        player.onError(network = false, decode = true)
        assertTrue(host.convertAsked)
        val (src, at) = film.opened.last()
        assertTrue(src.hls)
        assertEquals(20_000L, at)
        // A second failure is the end of it.
        player.onError(network = false, decode = true)
        assertEquals("This file would not play (codec not supported by the TV).", player.message)
    }

    private fun converting(id: String) {
        host.alwaysConvert = true
        val video = (title(id) as? Movie)?.video ?: (title(id) as Episode).video
        streamLengths["$video.m3u8"] = -1L
    }

    @Test fun `while the server is still converting a title with no length, the place is kept but never taken for the end`() {
        converting("bluey-s1e1")
        player.load(title("bluey-s1e1"), 600, autoPlayed = false)
        assertTrue(film.opened.single().first.hls)
        play(60_000)
        assertEquals("the place, with the length unknown", Triple("bluey-s1e1", 660, 0), host.records.last())
        assertTrue("never a length: ${host.records}", host.records.all { it.third == 0 })
        assertFalse(player.nextCardShown)
        assertEquals("no length on the controls", 0.0, player.durationS, 0.0)
        press(RemoteKey.BACK)
        press(RemoteKey.BACK)
        assertEquals(Triple("bluey-s1e1", 660, 0), host.records.last())
        assertTrue(film.released)
    }

    @Test fun `forty minutes into a first play through a conversion still running, then Back`() {
        converting("arrival")
        player.load(title("arrival"), 0, autoPlayed = false)
        play(2_400_000)
        assertFalse(player.nextCardShown)
        press(RemoteKey.BACK)
        press(RemoteKey.BACK)
        assertTrue(film.released)
        assertEquals("the place is kept, the length unknown", Triple("arrival", 2400, 0), host.records.last())
        assertTrue("nothing finished", host.finished.isEmpty())
        // The rules the app records by: a resume point at 40:00, not watched.
        val ws = HashMap<String, Watch>()
        assertEquals(Watch(2400, 0, false, 5), WatchRules.record(ws, "arrival", 2400, 0, 5))
    }

    @Test fun `once the conversion is done, its length goes into the records`() {
        converting("arrival")
        player.load(title("arrival"), 0, autoPlayed = false)
        play(300_000)
        assertEquals(0, host.records.last().third)
        film.durationMs = 1_800_000L
        play(10_000)
        assertEquals(Triple("arrival", 310, 1800), host.records.last())
    }

    @Test fun `while converting, the length the library knows stands in for the player's`() {
        converting("bluey-s1e1")
        host.lengths["bluey-s1e1"] = 1500
        player.load(title("bluey-s1e1"), 600, autoPlayed = false)
        assertEquals("from the resume point", 600_000L, film.opened.single().second)
        play(12_000)
        assertEquals(Triple("bluey-s1e1", 610, 1500), host.records.single())
        assertEquals(1500.0, player.durationS, 0.0)
        film.seekTo(1_500_000L - 32_000)
        play(3000)
        assertTrue("the card, from the whole length", player.nextCardShown)
    }

    @Test fun `a conversion that can begin part-way begins at the resume point, on the film's clock`() {
        converting("arrival")
        host.convertsFrom = true
        host.lengths["arrival"] = 1800
        player.load(title("arrival"), 600, autoPlayed = false)
        assertEquals(false to 600, host.asked.single())
        val (src, at) = film.opened.single()
        assertEquals(600_000L, src.startMs)
        assertEquals("the stream begins at the resume point", 0L, at)
        play(12_000)
        assertEquals(Triple("arrival", 610, 1800), host.records.single())
        assertEquals(612.0, player.positionS, 0.5)
        press(RemoteKey.LEFT)
        assertEquals("within the stream", 2_000L, film.seeks.last())
        // The conversion finishes: the player's length is the part after the start.
        film.durationMs = 1_200_000L
        play(40)
        assertEquals(1800.0, player.durationS, 0.0)
        // Back past where it begins: a new conversion from there.
        press(RemoteKey.LEFT)
        assertEquals(false to 592, host.asked.last())
        assertEquals(592_000L, film.opened.last().first.startMs)
        assertTrue("within the second it begins on", film.opened.last().second in 0..999)
        play(12_000)
        player.close(null)
        assertEquals("saved on the film's clock", Triple("arrival", 604, 1800), host.records.last())
    }

    @Test fun `an unreachable server says so and asks the app to look again`() {
        host.reachable = false
        player.load(title("matrix"), 0, autoPlayed = false)
        assertEquals("Can't reach Test Server", player.message)
        assertEquals(1, host.unreachable)
        assertTrue(film.opened.isEmpty())
    }

    @Test fun `Up opens audio and subtitles, and turning subtitles off is remembered`() {
        player.load(title("matrix"), 0, autoPlayed = false)
        press(RemoteKey.UP)
        val menu = player.menu!!
        assertEquals(listOf("Audio: English 5.1", "Audio: French", "Subtitles: Off", "Subtitles: English"), menu.map { it.label })
        assertEquals(0, player.menuFocus)
        press(RemoteKey.DOWN)
        press(RemoteKey.DOWN)
        press(RemoteKey.OK)
        assertNull(player.menu)
        assertEquals(false, host.captionsChosen)
        assertTrue(film.text.none { it.selected })
    }

    @Test fun `the interactive film shows its choices, takes a pick and saves the story on the way out`() {
        val bs = title("bandersnatch")
        player.load(bs, 0, autoPlayed = false)
        assertEquals("2018  ·  Interactive", player.subheading)
        play(200)
        assertTrue(player.storyActive)
        val map = StoryMap.bandersnatch!!
        val first = map.momentsOf("1A").first { it.k == 'c' }
        while (player.storyOverlay == null) play(400)
        assertTrue(film.positionMs >= first.show)
        press(RemoteKey.RIGHT)
        press(RemoteKey.OK)
        assertEquals(1, player.storyOverlay?.picked)
        // Into the next segment, then out with Back (controls first).
        play(map.segs["1A"]!!.e - film.positionMs + 3000)
        press(RemoteKey.BACK)
        press(RemoteKey.BACK)
        assertNull(host.exited)
        val saved = Story.decode(map, host.story, bs.id)
        assertNotNull("the story is saved", saved)
        assertEquals("1D", saved!!.story.seg)
    }

    @Test fun `the 93-minute cut of the interactive film plays as a normal film`() {
        val short = PlayerController(FakePlayback(mapOf("${TestLibrary.ROOT}/v/bandersnatch.mp4" to 5_580_000L)), host, CoroutineScope(Dispatchers.Unconfined), { clock })
        short.load(title("bandersnatch"), 0, autoPlayed = false)
        short.tick(clock)
        assertFalse(short.storyActive)
        assertEquals("2018", short.subheading)
    }
}
