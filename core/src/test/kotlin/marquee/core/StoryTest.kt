package marquee.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The story engine over the shipped map. Every path below was played by the
 * reference web player (BandersnatchInteractive's scripts.js) with the same
 * picks and gave the same segments and ending; marquee-roku's StoryTest pins
 * the same paths.
 */
class StoryTest {
    private val map = StoryMap.bandersnatch!!

    private fun path(picks: List<Pair<String, String>>, expected: String, ending: String) {
        val r = Story.playPath(map, picks, 400)
        assertEquals(expected, r.path.joinToString(" "))
        assertEquals(ending, r.end)
    }

    private val prefix = "1A 1E 1H 8A 1HA 1Qtt 2B 1R 3B SS13 3Ax 3C 3J 3R 3U 3X 8B SS15 3Xxa 3Vfs 3Y SS17 3Vx 3Z 3AH 4C2 7A 7B 7C 7D 7L SS51"

    @Test fun `the film by its title, year and length`() {
        assertTrue(map.matches("Black Mirror Bandersnatch", 2018))
        assertTrue(map.matches("Black Mirror: Bandersnatch", 2018))
        assertTrue(map.matches("Bandersnatch", 2018))
        assertFalse(map.matches("Black Mirror Bandersnatch", 2017))
        assertFalse(map.matches("Black Mirror", 2018))
        assertFalse(map.matches("Bandersnatch Returns", 2018))
        assertTrue("the 5:12:14 master", map.isMaster(18734.24))
        assertTrue(map.isMaster(18740.0))
        assertFalse("the 93-minute single-path cut", map.isMaster(5580.0))
        assertFalse(map.isMaster(18760.0))
        assertFalse(map.isMaster(0.0))
        assertNull(StoryMap.forTitle("The Matrix", 1999))
        assertNotNull(StoryMap.forTitle("Black Mirror Bandersnatch", 2018))
    }

    @Test fun `all defaults from 1A`() = path(emptyList(), "$prefix R4 3M 3N 8L SS20 3Nx 3Q 3S ZHw6 3AC2 5A 5H 5V 5QA 5UA 5AD 5AF 8Q SS52 Z7c 5VA 5Mp 8K S37A R2 3AD3 8J 8JA SS57 R6 3AF1 6A 6D 8D 0Cr4", "exitToPostPlay")

    @Test fun `leap through the window, then exit to credits`() =
        path(listOf("7D" to "LEAP THROUGH THE WINDOW", "SS51" to "EXIT TO CREDITS"), "$prefix 0cr2", "exitToPostPlay")

    @Test fun `the phone code 20541`() = path(
        listOf("6A" to "20541"),
        "$prefix R4 3M 3N 8L SS20 3Nx 3Q 3S ZHw6 3AC2 5A 5H 5V 5QA 5UA 5AD 5AF 8Q SS52 Z7c 5VA 5Mp 8K S37A R2 3AD3 8J 8JA SS57 R6 3AF1 6A 6C 8D 0cr3 IDNT", "film",
    )

    @Test fun `kill Dad, chop up the body, exit to credits`() = path(
        listOf("5A" to "KILL DAD", "5V" to "CHOP UP BODY", "S59A" to "EXIT TO CREDITS"),
        "$prefix R4 3M 3N 8L SS20 3Nx 3Q 3S ZHw6 3AC2 5A 5H 5V 5Mpc 8K S59A 0cr1", "exitToPostPlay",
    )

    @Test fun `follow Colin, then exit at Who's there`() = path(
        listOf("3J" to "FOLLOW COLIN", "SS54" to "EXIT TO CREDITS"),
        "1A 1E 1H 8A 1HA 1Qtt 2B 1R 3B SS13 3Ax 3C 3J 3M 3N 8L SS20 3Nx 3Q 3R 3U 3Xcd 3Wbs 3Y SS18 3Vx 3Z 3AB 4C2 7A 7B 7C 7D 7L SS54 0cr2", "exitToPostPlay",
    )

    @Test fun `go back from an ending keeps the story's state`() = path(
        listOf("1A" to "FROSTIES", "5A" to "KILL DAD", "5V" to "CHOP UP BODY", "S59A" to "CHOP OR BURY?", "5VA" to "BURY BODY"),
        "1A 1D 1H 8A 1HA 1Qtt 2B 1R 3B SS13 3Ax 3C 3J 3R 3U 3X 8B SS15 3Xxa 3Vff 3Y SS17 3Vx 3Z 3AH 4C2 7A 7B 7C 7D 7L SS51 R4 3M 3N 8L SS20 3Nx 3Q 3S ZHw6 3AC2 5A 5H 5V 5Mpc 8K S59A Z7c 5VA 5Q 5U 5AG 5AH 8M SS56 R2 3AD3 8J 8JA SS57 R6 3AF1 6A 6D 8D 0Cr4",
        "exitToPostPlay",
    )

    @Test fun `accepting the job twice`() = path(
        listOf("1H" to "ACCEPT", "1HA" to "ACCEPT"),
        "1A 1E 1H 8A 1HA 8Aa SS10 1PA 1Qtt 2B 1R 3B SS13 3Ax 3C 3J 3R 3U 3X 8B SS15 3Xxa 3Vfs 3Y SS17 3Vx 3Z 3AH 4C2 7A 7B 7C 7D 7L SS51 R4 3M 3N 8L SS20 3Nx 3Q 3S ZHw6 3AC2 5A 5H 5V 5QA 5UA 5AD 5AF 8Q SS52 Z7c 5VA 5Mp 8K S37A R2 3AD3 8J 8JA SS57 R6 3AF1 6A 6D 8D 0Cr4",
        "exitToPostPlay",
    )

    private fun offered(group: String, vars: Map<String, Any>): List<String> {
        val st = Story.new(map)
        st.vars.putAll(vars)
        val seg = Story.group(map, st.vars, group)
        if (seg.isEmpty()) return emptyList()
        Story.enter(map, st, seg)
        for (mo in map.momentsOf(seg)) for (ev in Story.tick(map, st, mo.s)) {
            if (ev is Story.Event.ChoiceOpen) return Story.openChoice(map, st)!!.ch.map { it.label }
        }
        return emptyList()
    }

    @Test fun `choices gated by the remembered state`() {
        val base = mutableMapOf<String, Any>("p_vh" to true, "p_3s" to true, "p_tud" to false, "p_cd" to false)
        assertEquals("TAKE THEM/FLUSH THEM", offered("VisitHaynesChoice", base).joinToString("/"))
        base["p_cd"] = true
        assertEquals("THROW THEM AWAY/FLUSH THEM", offered("VisitHaynesChoice", base).joinToString("/"))
        assertEquals("THROW TEA OVER COMPUTER/DESTROY COMPUTER", offered("PACStudyChoice", mapOf("p_3ab" to false)).joinToString("/"))
        assertEquals("P.A.C.S./'WHITE BEAR' GLYPH", offered("PACStudyChoice", mapOf("p_3ab" to true, "p_pr" to false)).joinToString("/"))
        assertEquals("THE NETFLIX 'N' LOGO/'WHITE BEAR' GLYPH", offered("PACStudyChoice", mapOf("p_3ab" to true, "p_pr" to true)).joinToString("/"))
    }

    @Test fun `an ending's screen jumps at once, a story choice at the segment end`() {
        val st = Story.new(map)
        val first = map.momentsOf("1A").first { it.k == 'c' }
        Story.tick(map, st, first.s)
        assertEquals(Story.PickTiming.LATER, Story.pick(map, st, 1))
        assertEquals("1D", Story.next(map, st))
        val st2 = Story.new(map)
        Story.enter(map, st2, "SS51")
        val ending = map.momentsOf("SS51").first { it.k == 'c' }
        Story.tick(map, st2, ending.s)
        assertTrue(ending.now)
        assertEquals(Story.PickTiming.NOW, Story.pick(map, st2, 0))
    }

    @Test fun `the countdown runs from the choices showing to the default`() {
        val mo = map.momentsOf("1A").first { it.k == 'c' }
        assertFalse(Story.countdown(mo, mo.show - 1).visible)
        val start = Story.countdown(mo, mo.show)
        assertTrue(start.visible)
        assertEquals(1.0, start.left, 1e-9)
        assertFalse(Story.countdown(mo, mo.hide).visible)
        assertEquals(1, Story.countdown(mo, mo.hide - 1).secs)
    }

    @Test fun `seeking stays inside the segment and never skips a moment`() {
        val st = Story.new(map)
        val seg = map.segs["1A"]!!
        val mo = map.momentsOf("1A").first { it.k == 'c' }
        Story.tick(map, st, 10_000)
        val r = Story.seekRange(map, st)
        assertEquals(seg.s, r.lo)
        assertTrue("not past the first moment not yet reached", r.hi <= mo.s)
        Story.tick(map, st, mo.s + 500)
        val counting = Story.seekRange(map, st)
        assertEquals("not on while a choice counts down unanswered", st.at, counting.hi)
        val evs = Story.seek(map, st, mo.s - 2000)
        assertTrue(evs.any { it is Story.Event.ChoiceEnd })
        assertEquals(-1, st.choice)
        assertTrue(Story.tick(map, st, mo.s).any { it is Story.Event.ChoiceOpen })
    }

    @Test fun `a saved story comes back whole, and resumes at its choice point's start`() {
        val st = Story.new(map)
        Story.playPath(map, emptyList(), 3)
        Story.enter(map, st, "1H")
        st.vars["p_2b"] = true
        st.played = 812.0
        val text = Story.encode(map, st, "movie1", map.segs["1H"]!!.s + 5000)
        val back = Story.decode(map, text, "movie1")!!
        assertEquals("1H", back.story.seg)
        assertEquals(true, back.story.vars["p_2b"])
        assertEquals(812.0, back.story.played, 0.0)
        assertEquals(map.segs["1H"]!!.s + 5000, back.posMs)
        assertNull("another film's story", Story.decode(map, text, "movie2"))
        assertNull(Story.decode(map, "garbage", "movie1"))
        val mo = map.momentsOf("1H").first { it.k == 'c' }
        assertEquals("left during a choice point: from its start", mo.s, Story.resumeMs(map, back.story, mo.s + 1000))
        assertEquals("outside the segment: its start", map.segs["1H"]!!.s, Story.resumeMs(map, back.story, 1))
    }

    @Test fun `progress counts against 90 minutes, never the 5-hour master`() {
        val st = Story.new(map)
        st.played = 20000.0
        assertEquals(map.runtime - 60, Story.progressSecs(map, st))
        st.played = 300.0
        assertEquals(300, Story.progressSecs(map, st))
    }

    @Test fun `preconditions read as Netflix writes them`() {
        val e = kotlinx.serialization.json.Json
        val vars = mapOf<String, Any>("a" to true, "b" to false, "c" to "n")
        assertTrue(Story.eval(map, vars, e.parseToJsonElement("""["persistentState","a"]""")))
        assertFalse(Story.eval(map, vars, e.parseToJsonElement("""["and",["persistentState","a"],["persistentState","b"]]""")))
        assertTrue(Story.eval(map, vars, e.parseToJsonElement("""["or",["persistentState","b"],["not",["persistentState","b"]]]""")))
        assertTrue(Story.eval(map, vars, e.parseToJsonElement("""["eql",["persistentState","c"],"n"]""")))
        assertFalse(Story.eval(map, vars, e.parseToJsonElement("""["eql",["persistentState","c"],true]""")))
        assertTrue("unknown forms pass", Story.eval(map, vars, e.parseToJsonElement("""["someday","x"]""")))
    }
}

/**
 * The interactive film in the player: StoryPlayback driven by a fake film
 * clock that seeks and plays the way ExoPlayer does, from 1A to the credits.
 */
class StoryPlaybackTest {
    private val map = StoryMap.bandersnatch!!

    private class Film(val map: StoryMap) : StoryHost {
        var pos = 0L
        var clock = 1_000_000L
        var covered = false
        val shown = ArrayList<String>()
        var saved: String? = null
        var progress: Watch? = null
        var doneAt: Int? = null
        var exited = false
        val seeks = ArrayList<Long>()
        override fun seekTo(ms: Long) { seeks += ms; pos = ms }
        override fun cover(on: Boolean) { covered = on }
        override fun saveStory(text: String, progress: Watch?) { saved = text; if (progress != null) this.progress = progress }
        override fun storyDone(runtimeSecs: Int) { doneAt = runtimeSecs }
        override fun exitFilm() { exited = true }

        fun segAt(ms: Long): String = map.segs.entries.filter { ms >= it.value.s && ms < it.value.e }.minByOrNull { it.value.e - it.value.s }?.key ?: "?"
    }

    private fun play(film: Film, sp: StoryPlayback, picks: Map<String, Int> = emptyMap(), maxSteps: Int = 2_000_000): List<String> {
        val segs = ArrayList<String>()
        var steps = 0
        while (!film.exited && steps++ < maxSteps) {
            sp.onPosition(film.pos)
            val st = sp.st!!
            if (segs.lastOrNull() != st.seg) segs += st.seg
            if (!film.covered) {
                // No frame of another segment ever shows: what plays is the story's segment, or for a
                // segment that follows on in the master, the last moments before it (the story moves
                // on LEAD_MS early).
                val seg = map.segs[st.seg]!!
                assertTrue("frame at ${film.pos} outside ${st.seg}", film.pos >= seg.s - Story.LEAD_MS - 40 && film.pos < seg.e)
            }
            sp.overlay(film.pos)?.let { o ->
                val want = picks[o.moment.id]
                if (want != null && o.picked < 0) {
                    while (o.focus != want && sp.focus != want) sp.key(if (sp.focus < want) RemoteKey.RIGHT else RemoteKey.LEFT, film.pos)
                    sp.key(RemoteKey.OK, film.pos)
                }
            }
            // A jump to the next segment lands after the next reports; the film plays 40 ms a report.
            film.pos += 40
            film.clock += 40
        }
        return segs
    }

    @Test fun `from 1A to the credits on every default, with no frame of a wrong segment`() {
        val film = Film(map)
        val sp = StoryPlayback(map, "bs", null, 0, film, { film.clock })
        assertEquals(StoryPlayback.DurationOutcome.Story, sp.onDuration(18734.24))
        val segs = play(film, sp)
        assertTrue(film.exited)
        assertEquals("0Cr4", segs.last())
        assertEquals(listOf("1A", "1E", "1H", "8A"), segs.take(4))
        assertEquals(map.runtime, film.doneAt)
        assertTrue("jumps land half a frame past the segment's start", film.seeks.all { s -> map.segs.values.any { it.s + Story.SEEK_PAD_MS == s.toInt() } })
    }

    @Test fun `a pick with the remote, leaving, and another session resuming at that segment`() {
        val film = Film(map)
        val sp = StoryPlayback(map, "bs", null, 0, film, { film.clock })
        sp.onDuration(18734.24)
        val mo = map.momentsOf("1A").first { it.k == 'c' }
        // Play into the first choice, pick FROSTIES (index 1).
        while (film.pos < mo.show + 1000) { sp.onPosition(film.pos); film.pos += 40; film.clock += 40 }
        assertNotNull(sp.overlay(film.pos))
        assertTrue(sp.key(RemoteKey.RIGHT, film.pos))
        assertTrue(sp.key(RemoteKey.OK, film.pos))
        assertEquals(1, sp.st!!.pick)
        while (sp.st!!.seg == "1A") { sp.onPosition(film.pos); film.pos += 40; film.clock += 40 }
        assertEquals("1D", sp.st!!.seg)
        // Settle the jump, play a little, then leave.
        repeat(50) { sp.onPosition(film.pos); film.pos += 40; film.clock += 40 }
        sp.saveNow(film.pos.toInt())
        val saved = film.saved!!
        // Back later: the story comes back at 1D.
        val film2 = Film(map)
        val sp2 = StoryPlayback(map, "bs", Story.decode(map, saved, "bs"), 0, film2, { film2.clock })
        sp2.begin()
        assertTrue(film2.covered)
        assertEquals("where it was left in 1D", Story.decode(map, saved, "bs")!!.posMs.toLong(), film2.seeks.single() - Story.SEEK_PAD_MS)
        assertTrue(film2.seeks.single() > map.segs["1D"]!!.s)
        sp2.onDuration(18734.24)
        assertEquals("1D", sp2.st!!.seg)
    }

    @Test fun `the 93-minute cut plays as a normal film from its own resume point`() {
        val film = Film(map)
        val sp = StoryPlayback(map, "bs", null, 600, film, { film.clock })
        assertEquals(StoryPlayback.DurationOutcome.NormalFilm(600), sp.onDuration(5580.0))
        assertFalse(sp.active)
        sp.onPosition(1000)
        assertNull(film.saved)
    }

    @Test fun `seeking inside the segment, and never past a choice counting down`() {
        val film = Film(map)
        val sp = StoryPlayback(map, "bs", null, 0, film, { film.clock })
        sp.onDuration(18734.24)
        repeat(100) { sp.onPosition(film.pos); film.pos += 40; film.clock += 40 }
        sp.seekView(0.0, film.pos / 1000.0)
        assertEquals((map.segs["1A"]!!.s + Story.SEEK_PAD_MS).toLong(), film.seeks.last())
        val mo = map.momentsOf("1A").first { it.k == 'c' }
        sp.seekView(10_000.0, film.pos / 1000.0)
        assertTrue("never past the choice point", film.seeks.last() <= mo.s)
        while (film.pos < mo.show + 500) { sp.onPosition(film.pos); film.pos += 40; film.clock += 40 }
        val before = film.seeks.size
        sp.seekView(sp.clockPos(film.pos / 1000.0) + 30, film.pos / 1000.0)
        assertEquals("no seek on while the choice counts down", before, film.seeks.size)
    }

    @Test fun `the phone code takes five digits from a row of ten`() {
        val mo = map.moments.values.flatten().first { it.code != null }
        assertEquals(mo.ok, Story.codeChoice(mo, mo.code!!))
        assertEquals(mo.fail, Story.codeChoice(mo, "00000"))
    }
}
