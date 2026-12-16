package app.marquee.tv.state

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.marquee.tv.data.Store
import app.marquee.tv.testing.RecordingLog
import app.marquee.tv.testing.appState
import app.marquee.tv.testing.eventually
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import marquee.core.Movie
import marquee.core.SourceState
import marquee.core.Watch
import marquee.core.api.Remote
import marquee.core.testing.FakeApiServer
import marquee.core.testing.FakeDlnaServer
import marquee.core.testing.FixtureLibrary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The app's state over real local servers: a minidlna stand-in found by
 * discovery, and Marquee's /api/v1 in both dialects, with pairing, the
 * Kids gate, watch state and the token kept out of URLs and logs.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AppStateTest {
    private val closers = ArrayList<AutoCloseable>()
    private val apps = ArrayList<AppState>()

    private fun store() = Store(ApplicationProvider.getApplicationContext(), null)

    private fun <T : AutoCloseable> use(c: T): T = c.also { closers += it }

    private fun start(app: AppState): AppState {
        apps += app
        app.start(runSync = false)
        app.resumeSync()
        return app
    }

    @After fun close() {
        apps.forEach { it.stop() }
        closers.forEach { it.close() }
    }

    private fun movieId(app: AppState, title: String) = app.library.byId.values.first { it is Movie && it.title == title }.id

    @Test fun `the home network's DLNA server is found and its library cached for the next start`() {
        val dlna = use(FakeDlnaServer(FixtureLibrary.standard()))
        val store = store()
        val app = start(appState(store, discover = { listOf(dlna.location) }))
        eventually(what = "the library") { app.status.state == SourceState.OK && app.catalog != null }
        assertEquals("Tape Machine (iMac)", app.status.name)
        assertEquals(7, app.catalog!!.movies.size)
        assertEquals(2, app.catalog!!.shows.size)

        // Next start, with the server gone: the cached library is on screen before any network work.
        dlna.close()
        val again = appState(store, discover = { emptyList() })
        apps += again
        again.start(runSync = false)
        assertEquals(7, again.catalog!!.movies.size)
        again.resumeSync()
        eventually(what = "offline") { again.status.state == SourceState.OFFLINE }
        assertEquals("an unreachable server never empties the library", 7, again.catalog!!.movies.size)
    }

    @Test fun `a Kids profile sees only titles for children, on every path`() {
        val dlna = use(FakeDlnaServer(FixtureLibrary.standard()))
        val app = start(appState(store(), discover = { listOf(dlna.location) }))
        eventually(what = "the library") { app.catalog != null }
        val kids = app.profiles.first { it.kids }
        app.selectProfile(kids.id)
        val halloween = movieId(app, "Halloween")
        val paddington = movieId(app, "Paddington")
        assertFalse(app.mayOpen(halloween))
        assertNull("a direct lookup is gated too", app.title(halloween))
        assertTrue(app.mayOpen(paddington))
        runBlocking {
            assertTrue(app.search("halloween").movies.isEmpty())
            val home = app.home()
            val shown = home.rows.flatMap { r -> r.cards.map { it.id } } + home.hero.map { it.id }
            assertTrue(shown.isNotEmpty())
            assertTrue(shown.all { app.visible.mayOpen(it) })
            assertFalse(halloween in shown)
            repeat(20) { app.playSomething()?.let { assertTrue(app.mayOpen(it.id)) } }
        }
        app.selectProfile(app.profiles.first { !it.kids }.id)
        assertTrue(app.mayOpen(halloween))
    }

    @Test fun `watch state is per profile, survives a restart and a catalog refresh`() {
        val dlna = use(FakeDlnaServer(FixtureLibrary.standard()))
        val store = store()
        val app = start(appState(store, discover = { listOf(dlna.location) }))
        eventually(what = "the library") { app.catalog != null }
        val main = app.profiles.first { !it.kids }
        app.selectProfile(main.id)
        val matrix = movieId(app, "The Matrix")
        app.recordPosition(matrix, 1500, 8160)
        assertEquals(1500, app.resumeAt(matrix))
        app.selectProfile(app.profiles.first { it.kids }.id)
        assertEquals("another profile has its own", 0, app.resumeAt(matrix))
        app.selectProfile(main.id)

        app.refresh()
        Thread.sleep(500)
        eventually(what = "the refresh") { app.status.state == SourceState.OK }
        assertEquals(1500, app.resumeAt(matrix))

        val again = appState(store)
        apps += again
        again.start(runSync = false)
        again.selectProfile(main.id)
        assertEquals(1500, again.resumeAt(matrix))
    }

    @Test fun `a conversion begins at the resume point on Marquee's server, and at the start on Tape Machine's`() {
        for (dialect in listOf("marquee", "tape")) {
            val api = use(FakeApiServer(FixtureLibrary.standard(), dialect = dialect))
            val app = start(appState(store()))
            assertNull(app.addServer(api.url))
            assertNull(app.setToken(api.url, api.addToken()))
            eventually(what = "the library") { app.catalog?.src == "api" && app.status.state == SourceState.OK }
            val matrix = app.library.byId[movieId(app, "The Matrix")]!!
            assertEquals("the server's length of the file, where it has one", if (dialect == "tape") 0 else (FakeApiServer.MOVIE_MS / 1000).toInt(), app.knownLength(matrix))

            val direct = runBlocking { app.stream(matrix, fromS = 600) }!!
            assertFalse("direct play opens the file and seeks", direct.hls)
            assertEquals(0L, direct.startMs)

            val conv = runBlocking { app.stream(matrix, forceConvert = true, fromS = 600) }!!
            assertTrue(conv.hls)
            if (dialect == "marquee") {
                assertTrue(conv.uri, conv.uri.endsWith("&start=600"))
                assertEquals(600_000L, conv.startMs)
            } else {
                assertFalse(conv.uri, conv.uri.contains("start="))
                assertEquals(0L, conv.startMs)
            }
            val fromTop = runBlocking { app.stream(matrix, forceConvert = true, fromS = 0) }!!
            assertFalse(fromTop.uri.contains("start="))
            assertEquals(0L, fromTop.startMs)
        }
    }

    @Test fun `pairing with a code keeps the token in app storage and out of every URL and log line`() {
        val api = use(FakeApiServer(FixtureLibrary.standard(), dialect = "marquee"))
        val log = RecordingLog()
        val store = store()
        val app = start(appState(store, log = log))
        assertNull(app.addServer(api.url.removePrefix("http://")))
        assertEquals("the address is normalized", api.url, app.settings.current?.url)
        eventually(what = "asks for pairing") { app.status.state == SourceState.UNAUTHORIZED }

        val started = runBlocking { app.pairStart(api.url) }
        assertTrue(started.started)
        assertEquals("Enter the 6-digit code.", runBlocking { app.pairClaim(api.url, "12", started.pairingId) })
        assertNotNull(runBlocking { app.pairClaim(api.url, "000000".takeIf { it != api.lastCode } ?: "111111", started.pairingId) })
        assertNull(runBlocking { app.pairClaim(api.url, api.lastCode, started.pairingId) })
        val token = app.settings.current!!.tok
        assertTrue(token.isNotEmpty())
        eventually(what = "the library") { app.status.state == SourceState.OK && app.catalog?.src == "api" }

        // Playing: the token rides in a header for the server only; the URL has none.
        val matrix = app.library.byId[movieId(app, "The Matrix")]!!
        val src = runBlocking { app.stream(matrix) }!!
        assertFalse(src.uri.contains(token))
        assertEquals(token, app.authFor(src.uri))
        assertNull(app.authFor("http://elsewhere.example/api/v1/stream/x"))
        assertNull(app.authFor(api.url + ".evil.example/api/v1/stream/x"))
        assertFalse(app.settings.toString().contains(token))
        assertTrue(api.requests.none { it.pathAndQuery.contains(token) })
        assertTrue(log.lines.isNotEmpty())
        assertTrue("no log line holds the token", log.lines.none { it.contains(token) })

        // A restart keeps the pairing.
        val again = appState(store)
        apps += again
        again.start(runSync = false)
        assertEquals(token, again.settings.current?.tok)
    }

    @Test fun `progress goes to the server, and the server's newer progress comes back`() {
        val api = use(FakeApiServer(FixtureLibrary.standard(), dialect = "tape"))
        val tok = api.addToken()
        val app = start(appState(store()))
        assertNull(app.addServer(api.url))
        assertNull(app.setToken(api.url, tok))
        eventually(what = "the library") { app.catalog?.src == "api" && app.status.state == SourceState.OK }
        val main = app.profiles.first { !it.kids }
        app.selectProfile(main.id)
        val matrix = movieId(app, "The Matrix")
        app.finished(matrix, 8160)
        val rid = app.library.byId[matrix]!!.let { (it as Movie).rid }
        eventually(what = "the push") { api.watch["p1"]!!.containsKey(rid) }
        assertEquals("true", api.watch["p1"]!![rid]!!["watched"].toString())

        // The phone watched Paddington half way, later than anything here.
        val paddington = movieId(app, "Paddington")
        val prid = (app.library.byId[paddington] as Movie).rid
        api.watch["p1"]!![prid] = buildJsonObject {
            put("title_id", prid); put("position_ms", 2_400_000); put("duration_ms", 5_700_000); put("watched", false)
            put("updated_at", Remote.isoText(System.currentTimeMillis() / 1000 + 60))
        }
        app.selectProfile(main.id)
        eventually(what = "the pull") { app.watch[paddington]?.p == 2400 }
        assertEquals(Watch(2400, 5700, false, app.watch[paddington]!!.t), app.watch[paddington])
    }

    @Test fun `a place kept with no length resumes, shows in Continue Watching, syncs, and a later length replaces it`() {
        val api = use(FakeApiServer(FixtureLibrary.standard(), dialect = "tape"))
        val app = start(appState(store()))
        assertNull(app.addServer(api.url))
        assertNull(app.setToken(api.url, api.addToken()))
        eventually(what = "the library") { app.catalog?.src == "api" && app.status.state == SourceState.OK }
        app.selectProfile(app.profiles.first { !it.kids }.id)
        val arrival = movieId(app, "The Matrix Reloaded")
        assertEquals("Tape Machine gives no length", 0, app.knownLength(app.library.byId[arrival]!!))

        // Forty minutes into a conversion still running: the length is unknown.
        app.recordPosition(arrival, 2400, 0)
        assertEquals(Watch(2400, 0, false, app.watch[arrival]!!.t), app.watch[arrival])
        assertEquals(2400, app.resumeAt(arrival))
        val home = runBlocking { app.home() }
        assertEquals(arrival, home.rows.first { it.id == "continue-watching" }.cards.first().id)
        app.pushWatchSoon()
        val rid = (app.library.byId[arrival] as Movie).rid
        eventually(what = "the push") { api.watch["p1"]!!.containsKey(rid) }
        assertEquals("2400000", api.watch["p1"]!![rid]!!["position_ms"].toString())
        assertEquals("false", api.watch["p1"]!![rid]!!["watched"].toString())

        // The next play learns the length: it replaces the unknown one.
        app.recordPosition(arrival, 2410, 6960)
        assertEquals(6960, app.watch[arrival]!!.d)
        assertEquals(6960, app.knownLength(app.library.byId[arrival]!!))
    }

    @Test fun `a wrong address says why, and a token that is not one is refused`() {
        val app = start(appState(store()))
        assertNotNull(app.addServer("http://"))
        assertEquals("That is not a device token.", app.setToken("http://100.64.0.1:8420", "short"))
    }
}
