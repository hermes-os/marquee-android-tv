package marquee.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPolicyTest {
    @Test fun `normalized text folds accents and punctuation`() {
        assertEquals("amelie", Text.norm("Amélie"))
        assertEquals("spider man no way home", Text.norm("Spider-Man: No Way Home"))
        assertEquals("aeon flux strasse", Text.norm("Æon Flux Straße"))
        assertEquals("", Text.norm(null))
    }

    @Test fun `franchise keys and browse order`() {
        assertEquals("star wars", Text.franchiseKey("Star Wars: Episode IV"))
        assertEquals("middle earth", Text.franchiseKey("The Hobbit: An Unexpected Journey"))
        assertEquals("matrix", Text.franchiseKey("The Matrix Reloaded"))
        assertEquals("", Text.franchiseKey("Up"))
        val a = Text.browseKeyOf("the matrix", "The Matrix", 1999, "matrix")
        val b = Text.browseKeyOf("the matrix reloaded", "The Matrix Reloaded", 2003, "matrix")
        val c = Text.browseKeyOf("unknown", "Unknown", 0, "")
        assertTrue(a < b)
        assertTrue("unknown year last", Text.browseKeyOf("x", "X", 0, "matrix") > b)
        assertTrue(c.contains("9999"))
    }

    @Test fun `stable hash is FNV-1a and the unit interval never hits its ends`() {
        assertEquals(2166136261L, Text.stableHash(""))
        assertEquals(0xe40c292cL, Text.stableHash("a"))
        val u = Text.stableUnit("anything")
        assertTrue(u > 0 && u < 1)
        assertEquals(u, Text.stableUnit("anything"), 0.0)
    }

    @Test fun `holiday score and runtime label`() {
        assertEquals(100, Text.holidayScoreOf("a christmas story", "a christmas story"))
        assertEquals(86, Text.holidayScoreOf("home alone", "home alone"))
        assertEquals(0, Text.holidayScoreOf("heat", "heat"))
        assertEquals("1h 52m", Text.runtimeLabel(6720))
        assertEquals("47m", Text.runtimeLabel(2820))
        assertEquals("", Text.runtimeLabel(0))
        assertEquals("1:02:03", Text.clock(3723))
    }

    @Test fun `maturity from the US certification, else the genres`() {
        assertEquals(Policy.KIDS, Policy.maturity("G", emptyList(), null))
        assertEquals(Policy.KIDS, Policy.maturity("Rated TV-Y7", emptyList(), null))
        assertEquals(Policy.KIDS, Policy.maturity("PG", listOf("Family", "Animation"), null))
        assertEquals(Policy.FAMILY, Policy.maturity("PG", listOf("Family"), null))
        assertEquals(Policy.TEEN, Policy.maturity("PG", listOf("Action"), null))
        assertEquals(Policy.TEEN, Policy.maturity("PG-13", listOf("Family"), null))
        assertEquals(Policy.ADULT, Policy.maturity("R", listOf("Kids"), null))
        assertEquals(Policy.ADULT, Policy.maturity("NR", listOf("Drama"), null))
        assertEquals(Policy.KIDS, Policy.maturity("Unrated", listOf("Kids"), null))
        assertEquals("a foreign certification: the genres", Policy.FAMILY, Policy.maturity("U", listOf("Family"), null))
        assertEquals(Policy.ADULT, Policy.maturity(null, emptyList(), null))
        assertEquals(Policy.ADULT, Policy.maturity(null, listOf("Horror"), null))
        assertEquals(Policy.TEEN, Policy.maturity(null, listOf("Comedy"), null))
        assertEquals("Educational never reaches Kids", Policy.TEEN, Policy.maturity("G", emptyList(), "Educational"))
    }

    @Test fun `who may see what`() {
        assertTrue(Policy.allows(Policy.KIDS, Policy.KIDS))
        assertTrue(Policy.allows(Policy.KIDS, Policy.FAMILY))
        assertFalse(Policy.allows(Policy.KIDS, Policy.TEEN))
        assertFalse(Policy.allows(Policy.TEEN, Policy.ADULT))
        assertTrue(Policy.allows(Policy.ADULT, Policy.ADULT))
        assertEquals(Policy.TEEN, Policy.stricter(Policy.KIDS, Policy.TEEN))
        assertEquals(Policy.FAMILY, Policy.stricter(Policy.FAMILY, -1))
    }

    @Test fun `genres from the folder, the title and the server`() {
        assertEquals("Sci-Fi", Policy.folderGenre("sci-fi"))
        assertEquals("", Policy.folderGenre("Educational"))
        assertEquals(listOf("Kids", "Animation", "Family"), Policy.offlineTvGenres("Bluey (2018)"))
        assertTrue("Animation" in Policy.offlineMovieGenres("Toy Story 3 (2010)"))
        assertEquals(listOf("Family", "Comedy"), Policy.displayGenres(listOf("Comedy"), listOf("Family")))
        assertEquals(listOf("Drama"), Policy.displayGenres(listOf("Comedy"), listOf("Drama")))
    }

    @Test fun `identity is path-free`() {
        assertEquals(Identity.movieId("The Matrix (1999)"), Identity.movieId("the matrix (1999)"))
        assertEquals(Identity.TitleYear("The Matrix", 1999), Identity.parseTitleYear("The Matrix (1999)"))
        assertEquals(Identity.TitleYear("The Office (US)", 0), Identity.parseTitleYear("The Office (US)"))
        assertEquals(8, Identity.episodeId("Bluey (2018)", 1, 2).length)
    }
}

class WatchTest {
    @Test fun `watched at nine tenths or in the last five minutes`() {
        assertTrue(WatchRules.watchedToTheEnd(5400, 6000))
        assertTrue(WatchRules.watchedToTheEnd(5701, 6000))
        assertFalse(WatchRules.watchedToTheEnd(5000, 6000))
        assertFalse("a short title has no credits window", WatchRules.watchedToTheEnd(100, 280))
        assertFalse(WatchRules.watchedToTheEnd(10, 0))
    }

    @Test fun `a resume point from 120 s, never for a title under five minutes`() {
        val ws: WatchState = HashMap()
        assertNull(WatchRules.record(ws, "a", 119, 6000, 10))
        assertEquals(Watch(120, 6000, false, 10), WatchRules.record(ws, "a", 120, 6000, 10))
        assertNull("a stop before 120 s keeps the older point", WatchRules.record(ws, "a", 60, 6000, 20))
        assertEquals(120, ws["a"]!!.p)
        assertNull(WatchRules.record(ws, "short", 200, 280, 10))
        assertEquals(Watch(0, 280, true, 11), WatchRules.record(ws, "short", 270, 280, 11))
        assertEquals(Watch(0, 6000, true, 30), WatchRules.record(ws, "a", 5800, 6000, 30))
        assertEquals(0, WatchRules.resumeAt(ws, "a"))
    }

    @Test fun `mark unwatched keeps a cleared record newer than the server's watched mark`() {
        val ws: WatchState = hashMapOf("a" to Watch(0, 6000, true, 100))
        WatchRules.markUnwatched(ws, "a", 200)
        assertFalse(WatchRules.hasState(ws, "a"))
        assertTrue(WatchRules.merge(ws, mapOf("a" to Watch(0, 6000, true, 150))).isEmpty())
        assertFalse(ws["a"]!!.w)
        assertEquals(listOf("a"), WatchRules.merge(ws, mapOf("a" to Watch(0, 6000, true, 250))))
        assertTrue(ws["a"]!!.w)
        assertTrue("a tie keeps the TV's", WatchRules.merge(ws, mapOf("a" to Watch(300, 6000, false, 250))).isEmpty())
    }

    @Test fun `merging keeps a known length and never forgets local progress`() {
        val ws: WatchState = hashMapOf("a" to Watch(500, 6000, false, 100), "b" to Watch(700, 6000, false, 100))
        WatchRules.merge(ws, mapOf("a" to Watch(900, 0, false, 200)))
        assertEquals(Watch(900, 6000, false, 200), ws["a"])
        assertEquals(Watch(700, 6000, false, 100), ws["b"])
    }
}

class PlayerRulesTest {
    @Test fun `next-episode card lead times`() {
        assertEquals(0, NextCard.leadSeconds(599.0))
        assertEquals(30, NextCard.leadSeconds(1300.0))
        assertEquals(35, NextCard.leadSeconds(2400.0))
        assertEquals(40, NextCard.leadSeconds(3000.0))
        val c = NextCard().apply { allowed = true }
        assertFalse(c.update(1200.0, 1300.0))
        assertTrue(c.update(1275.5, 1300.0))
        assertTrue(c.shown)
        assertEquals(25, c.secondsLeft)
        c.hide()
        c.update(1280.0, 1300.0)
        assertFalse("hidden for the rest of the episode", c.shown)
        val none = NextCard()
        none.update(1290.0, 1300.0)
        assertFalse("no next episode, no card", none.shown)
    }

    @Test fun `still watching after three auto-plays and 90 idle minutes`() {
        val s = StillWatching(0)
        repeat(3) { s.noteAutoPlayed() }
        assertFalse(s.due(StillWatching.IDLE_MS - 1))
        assertTrue(s.due(StillWatching.IDLE_MS))
        s.noteInput(StillWatching.IDLE_MS)
        assertFalse(s.due(StillWatching.IDLE_MS * 3))
    }

    @Test fun `a tap skips 10 s back or 30 s on`() {
        val s = Scrubber().apply { position = 100.0; duration = 1000.0 }
        s.press(-1, 0)
        assertNull(s.poll(400))
        assertEquals(Scrubber.Action.Skip(-10), s.release(-1, 450))
        s.press(1, 1000)
        assertEquals(Scrubber.Action.Skip(30), s.release(1, 1100))
    }

    @Test fun `a hold over half a second scrubs, accelerating, and letting go seeks there`() {
        val s = Scrubber().apply { position = 100.0; duration = 1000.0 }
        s.press(1, 0)
        assertEquals(Scrubber.Action.Begin(101.0), s.poll(500))
        assertEquals(Scrubber.Action.Preview(110.0), s.poll(1400))
        val landing = s.release(1, 3000) as Scrubber.Action.Seek
        assertTrue(landing.to > 130)
        assertTrue(landing.resume)
        // A second key while one is held is ignored; a release of the other key too.
        s.press(-1, 5000)
        s.press(1, 5001)
        assertNull(s.release(1, 5100))
        assertEquals(Scrubber.Action.Skip(-10), s.release(-1, 5200))
    }

    @Test fun `scrubbing clamps to the film and a paused film stays paused`() {
        val s = Scrubber().apply { position = 3.0; duration = 1000.0; paused = true }
        s.press(-1, 0)
        s.poll(600)
        val a = s.release(-1, 5000) as Scrubber.Action.Seek
        assertEquals(0.0, a.to, 0.0)
        assertFalse(a.resume)
    }

    @Test fun `rewind and fast-forward latch a scrub that OK lands`() {
        val s = Scrubber().apply { position = 500.0; duration = 1000.0 }
        assertEquals(Scrubber.Action.Begin(500.0), s.latch(1, 0))
        assertEquals(Scrubber.Action.Preview(520.0), s.poll(1000))
        s.latch(1, 1000)
        assertEquals(Scrubber.Action.Preview(570.0), s.poll(2000))
        val a = s.commit() as Scrubber.Action.Seek
        assertEquals(570.0, a.to, 0.0)
        assertNull(s.commit())
        assertEquals(Scrubber.Action.Begin(500.0), s.latch(-1, 0))
        assertEquals(Scrubber.Action.Cancel(true), s.cancel())
    }

    @Test fun `track labels`() {
        assertEquals("AC3 5.1", Tracks.label("#uniq:AC3 5.1(1)"))
        assertEquals("English", Tracks.label(" English "))
    }
}

class SettingsTest {
    @Test fun `addresses as typed on a remote`() {
        assertEquals("http://100.101.102.103:8420", ServerAddress.normalize("100.101.102.103:8420").url)
        assertEquals("https://living.tail1234.ts.net", ServerAddress.normalize("HTTPS://Living.tail1234.ts.net/").url)
        assertEquals("https://example.com/marquee", ServerAddress.normalize("https://example.com/marquee/api/v1/catalog").url)
        assertEquals("http://10.0.0.5:8200/rootDesc.xml", ServerAddress.normalize("http://10.0.0.5:8200/rootDesc.xml").url)
        assertEquals("http://nas:8420", ServerAddress.normalize("nas:8420").url)
        assertEquals("http://[fd7a:115c:a1e0::1]:8420", ServerAddress.normalize("http://[fd7a:115c:a1e0::1]:8420").url)
        assertNull(ServerAddress.normalize("http://user:pass@host").url)
        assertNull(ServerAddress.normalize("http://host/?token=abc").url)
        assertNull(ServerAddress.normalize("ftp://host").url)
        assertNull(ServerAddress.normalize("host:99999").url)
        assertNull(ServerAddress.normalize("my host").url)
        assertEquals("Enter the server's address.", ServerAddress.normalize("  ").error)
    }

    @Test fun `routes the diagnostics name`() {
        assertEquals("Tailscale", ServerAddress.route("http://100.101.102.103:8420"))
        assertEquals("Tailscale (MagicDNS)", ServerAddress.route("https://living.tail1234.ts.net"))
        assertEquals("Local network", ServerAddress.route("http://192.168.1.20:8200"))
        assertEquals("HTTPS tunnel or proxy", ServerAddress.route("https://marquee.example.com"))
        assertEquals("http://10.0.0.5:8200/rootDesc.xml", ServerAddress.dlnaLocation("http://10.0.0.5:8200"))
        assertEquals("http://10.0.0.5:8200/d.xml", ServerAddress.dlnaLocation("http://10.0.0.5:8200/d.xml"))
        assertEquals("Living Room (100.1.2.3:8420)", ServerAddress.label(SavedServer("http://100.1.2.3:8420", name = "Living Room")))
    }

    @Test fun `pairing codes and tokens`() {
        assertEquals("123456", Pairing.code("123-456"))
        assertEquals("123456", Pairing.code(" 12 34 56 "))
        assertEquals("", Pairing.code("12345"))
        assertEquals("", Pairing.code("abcdef"))
        assertTrue(Pairing.tokenOk("mq_" + "a".repeat(40)))
        assertFalse(Pairing.tokenOk("short"))
        assertFalse(Pairing.tokenOk("has space in it here ok"))
    }

    @Test fun `saved servers, newest first, tokens kept and forgotten`() {
        var s = Settings()
        assertNull(s.current)
        s = s.use(SavedServer("http://a:1", tok = "t".repeat(20)))
        s = s.use(SavedServer("http://b:1"))
        assertEquals(listOf("http://b:1", "http://a:1"), s.servers.map { it.url })
        s = s.use(SavedServer("http://a:1", name = "A"))
        assertEquals("t".repeat(20), s.current!!.tok)
        assertEquals("A", s.current!!.name)
        s = s.forget("http://a:1")
        assertEquals("auto", s.mode)
        assertEquals(listOf("http://b:1"), s.servers.map { it.url })
        repeat(12) { s = s.use(SavedServer("http://s$it:1")) }
        assertEquals(Settings.MAX_SERVERS, s.servers.size)
    }

    @Test fun `stored settings that cannot be read start over without failing`() {
        assertEquals(Settings(), Settings.parse("not json"))
        assertEquals(Settings(), Settings.parse(null))
        val s = Settings.parse("""{"mode":"custom","cur":"http://x:1","servers":[{"url":"http://x:1","tok":"bad tok"},{"url":"HTTP://Bad/"}],"cc":"sideways","audio":"stereo"}""")
        assertEquals("custom", s.mode)
        assertEquals(1, s.servers.size)
        assertEquals("", s.servers[0].tok)
        assertEquals("last", s.cc)
        assertEquals("stereo", s.audio)
        val round = Settings().use(SavedServer("http://x:1", tok = "mq_" + "z".repeat(30)))
        assertEquals(round, Settings.parse(round.encode()))
    }

    @Test fun `secrets never reach logs or toString`() {
        val tok = "mq_" + "s".repeat(40)
        val s = Settings().use(SavedServer("http://x:1", tok = tok))
        assertFalse(s.toString().contains(tok))
        assertFalse(s.servers[0].toString().contains(tok))
        assertEquals("oops [redacted]", Redact.text("oops $tok", s.secrets()))
        assertEquals("Authorization: Bearer [redacted]", Redact.text("Authorization: Bearer abc.def"))
        assertEquals("/api/v1/stream/m1?ticket=[redacted]&x=1", Redact.text("/api/v1/stream/m1?ticket=AbC123&x=1"))
        assertEquals("{\"token\": \"[redacted]\"}", Redact.text("{\"token\": \"mq_abc\"}"))
        assertEquals("/api/v1/stream/m1", Redact.url("/api/v1/stream/m1?ticket=abc"))
    }
}
