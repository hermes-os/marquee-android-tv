package marquee.core

import marquee.core.api.ApiClient
import marquee.core.api.ApiServer
import marquee.core.api.Remote
import marquee.core.dlna.Dlna
import marquee.core.dlna.LibraryScan
import marquee.core.net.NetLog
import marquee.core.net.UrlConnectionHttp
import marquee.core.testing.FakeApiServer
import marquee.core.testing.FakeDlnaServer
import marquee.core.testing.FixtureLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * The /api/v1 client and the catalog sync against a real local stand-in for
 * marquee-server and tape-machined, in both dialects, reached the way a TV
 * away from home reaches it over Tailscale or a tunnel.
 */
class ApiIntegrationTest {
    private val http = UrlConnectionHttp()
    private val lines: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val log = NetLog { lines += it }
    private val api = ApiClient(http, log)

    private fun dialects(block: (FakeApiServer) -> Unit) {
        for (d in listOf("tape", "marquee")) FakeApiServer(FixtureLibrary.standard(), d).use(block)
    }

    private fun paired(srv: FakeApiServer, scope: String = "full") = SavedServer(srv.url, kind = "api", tok = srv.addToken(scope), scope = scope)

    private fun assertNoSecrets(srv: FakeApiServer, secrets: List<String>) {
        for (r in srv.requests) {
            for (s in secrets) assertFalse("a token in a URL: ${r.pathAndQuery}", r.pathAndQuery.contains(s))
        }
        for (l in lines) {
            for (s in secrets) assertFalse("a token in the log: $l", l.contains(s))
            assertFalse("a query in the log: $l", l.contains("?"))
        }
    }

    @Test fun `every title keeps the id the home DLNA scan gives it, in both dialects`() {
        val lib = FixtureLibrary.standard()
        val dlnaCat = FakeDlnaServer(lib).use { dlna -> (LibraryScan.scan(http, Dlna.describe(http, dlna.location)!!) as LibraryScan.Result.Ok).catalog }
        dialects { srv ->
            val rec = paired(srv)
            val pass = CatalogSync(http, { emptyList() }, log).pass(Settings().use(rec), null, RememberedServer(), false)
            assertEquals(srv.dialect, SourceState.OK, pass.status.state)
            val cat = pass.publish!!
            assertEquals("api", cat.src)
            assertEquals(dlnaCat.movies.map { it.id }.sorted(), cat.movies.map { it.id }.sorted())
            assertEquals(dlnaCat.shows.map { it.id }.sorted(), cat.shows.map { it.id }.sorted())
            val dlnaEps = dlnaCat.shows.flatMap { s -> s.seasons.flatMap { it.eps.map { e -> e.id } } }.sorted()
            assertEquals(dlnaEps, cat.shows.flatMap { s -> s.seasons.flatMap { it.eps.map { e -> e.id } } }.sorted())
            val matrix = cat.movies.first { it.title == "The Matrix" }
            assertTrue(matrix.rid.isNotEmpty())
            assertEquals("/api/v1/stream/${matrix.rid}", matrix.video)
            assertEquals("mqart:${matrix.rid}:poster", matrix.poster)
            assertEquals("/api/v1/subtitles/${matrix.rid}", matrix.srt)
            assertEquals(Policy.ADULT, matrix.smat)
            assertEquals("mkv", cat.movies.first { it.title == "The Matrix Reloaded" }.fmt)
            // A length only where the server has one: Marquee's for a file played on the desktop, Tape Machine's never.
            assertEquals("the file's length", if (srv.dialect == "tape") 0 else (FakeApiServer.MOVIE_MS / 1000).toInt(), matrix.len)
            assertEquals("unknown is 0", 0, cat.movies.first { it.title == "The Matrix Reloaded" }.len)
            assertEquals(0, cat.shows.first().seasons.first().eps.first().len)
            assertNoSecrets(srv, listOf(rec.tok))
            lines.clear()
        }
    }

    @Test fun `the cursor answers unchanged cheaply, and a server change is read whole`() {
        FakeApiServer(FixtureLibrary.standard(), "tape").use { srv ->
            val settings = Settings().use(paired(srv))
            val sync = CatalogSync(http, { emptyList() }, log)
            val shown = sync.pass(settings, null, RememberedServer(), false).publish!!
            srv.requests.clear()
            val again = sync.pass(settings, shown, RememberedServer(), false)
            assertNull(again.publish)
            assertEquals(SourceState.OK, again.status.state)
            assertTrue(srv.requests.single().pathAndQuery.startsWith("/api/v1/catalog?cursor="))
            // Refresh reads the whole library again.
            srv.requests.clear()
            val refreshed = sync.pass(settings, shown, RememberedServer(), force = true)
            assertEquals("/api/v1/catalog", srv.requests.single().pathAndQuery)
            assertNotNull(refreshed.publish)
        }
    }

    @Test fun `an unreachable server, a gateway with its server down, or one still loading keeps the cache`() {
        FakeApiServer(FixtureLibrary.standard(), "marquee").use { srv ->
            val settings = Settings().use(paired(srv))
            val sync = CatalogSync(http, { emptyList() }, log)
            val shown = sync.pass(settings, null, RememberedServer(), false).publish!!
            srv.gatewayDown = true
            val down = sync.pass(settings, shown, RememberedServer(), true)
            assertEquals(SourceState.OFFLINE, down.status.state)
            assertNull(down.publish)
            srv.gatewayDown = false
            srv.loading = true
            val loading = sync.pass(settings, shown, RememberedServer(), true)
            assertEquals(SourceState.SEARCHING, loading.status.state)
            assertNull(loading.publish)
        }
        // Nobody listening at the Tailscale address at all.
        val dead = Settings().use(SavedServer("http://127.0.0.1:9", kind = "api", tok = "x".repeat(20)))
        val pass = CatalogSync(http, { emptyList() }, log).pass(dead, null, RememberedServer(), false)
        assertEquals(SourceState.OFFLINE, pass.status.state)
        assertEquals("Can't reach 127.0.0.1:9", pass.status.notice)
    }

    @Test fun `part of a library offline never shrinks the cached catalog`() {
        dialects { srv ->
            val settings = Settings().use(paired(srv))
            val sync = CatalogSync(http, { emptyList() }, log)
            val shown = sync.pass(settings, null, RememberedServer(), false).publish!!
            srv.offlineHalf = true
            val half = sync.pass(settings, shown, RememberedServer(), true)
            assertEquals(SourceState.PARTIAL, half.status.state)
            assertNull(half.publish)
        }
    }

    @Test fun `an unpaired TV is told to pair, and a revoked token too`() {
        FakeApiServer(FixtureLibrary.standard(), "tape").use { srv ->
            val sync = CatalogSync(http, { emptyList() }, log)
            val unpaired = sync.pass(Settings().use(SavedServer(srv.url)), null, RememberedServer(), false)
            assertEquals(SourceState.UNAUTHORIZED, unpaired.status.state)
            val revoked = sync.pass(Settings().use(SavedServer(srv.url, kind = "api", tok = "mq_" + "r".repeat(30))), null, RememberedServer(), false)
            assertEquals(SourceState.UNAUTHORIZED, revoked.status.state)
        }
    }

    @Test fun `pairing with a 6-digit code, and a wrong one`() {
        FakeApiServer(FixtureLibrary.standard(), "marquee").use { srv ->
            val start = api.pairStart(srv.url, "Living Room TV")
            assertTrue(start.started)
            val wrong = api.pairClaim(srv.url, if (srv.lastCode == "000000") "111111" else "000000", start.pairingId, "TV")
            assertFalse(wrong.ok)
            assertEquals("That code is wrong or has expired.", wrong.error)
            val ok = api.pairClaim(srv.url, srv.lastCode, start.pairingId, "Living Room TV")
            assertTrue(ok.ok)
            assertEquals("full", ok.scope)
            assertFalse("toString hides the token", ok.toString().contains(ok.tok))
            assertNoSecrets(srv, listOf(ok.tok))
        }
        FakeApiServer(FixtureLibrary.standard(), "tape").use { srv ->
            // Tape Machine's owner makes the code in its app; the TV types it in.
            assertFalse(api.pairStart(srv.url, "TV").started)
            val code = srv.makeCode("kids")
            val ok = api.pairClaim(srv.url, code, "", "TV")
            assertTrue(ok.ok)
            assertEquals("kids", ok.scope)
        }
        assertEquals("No answer from 127.0.0.1:9.", api.pairClaim("http://127.0.0.1:9", "123456", "", "TV").error)
    }

    @Test fun `a Kids token gets only Kids titles, and the TV keeps the stricter level`() {
        dialects { srv ->
            val pass = CatalogSync(http, { emptyList() }, log).pass(Settings().use(paired(srv, "kids")), null, RememberedServer(), false)
            val cat = pass.publish!!
            assertEquals(setOf("Paddington", "Bluey The Movie"), cat.movies.map { it.title }.toSet())
            assertEquals(listOf("Bluey"), cat.shows.map { it.title })
            val lib = Library.build(cat)
            val kids = lib.visible(Policy.KIDS)
            assertTrue(kids.movies.all { Policy.allows(Policy.KIDS, it.mat) })
        }
    }

    @Test fun `the connection test says what the server is, if paired, and how big`() {
        dialects { srv ->
            val unpaired = api.probe(SavedServer(srv.url))
            assertTrue(unpaired.reach)
            assertEquals("api", unpaired.kind)
            assertEquals("needed", unpaired.auth)
            val p = api.probe(paired(srv))
            assertEquals("ok", p.auth)
            assertEquals(if (srv.dialect == "tape") "tape-machine" else "marquee-server", p.server)
            assertEquals(7, p.movies)
            assertEquals(2, p.shows)
            assertEquals(6, p.episodes)
            assertEquals(srv.dialect == "tape", p.cloud)
            assertEquals("kids", api.probe(paired(srv, "kids")).scope)
            assertEquals("refused", api.probe(SavedServer(srv.url, tok = "mq_" + "z".repeat(30))).auth)
        }
        val none = api.probe(SavedServer("http://127.0.0.1:9"))
        assertFalse(none.reach)
        assertEquals("No answer from 127.0.0.1:9.", none.error)
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            val d = api.probe(SavedServer(dlna.base))
            assertEquals("dlna", d.kind)
            assertEquals("Tape Machine (iMac)", d.name)
        }
    }

    @Test fun `streams play with the header or a ticket, with ranges, and subtitles come with the header`() {
        dialects { srv ->
            val rec = paired(srv)
            val s = ApiServer(rec.url, rec.tok)
            val rid = srv.titles.values.first { it.folder == "The Matrix (1999)" }.id
            val direct = http.request("${srv.url}/api/v1/stream/$rid", "GET", null, mapOf("Authorization" to "Bearer ${rec.tok}", "Range" to "bytes=100-199"), 5000)
            assertEquals(206, direct.code)
            assertEquals(100, direct.body.size)
            assertEquals(401, http.get("${srv.url}/api/v1/stream/$rid").code)
            val t = api.ticket(s, rid)
            assertTrue(t.ok)
            assertTrue(t.hls.startsWith(srv.url + "/api/v1/stream/$rid/hls/master.m3u8?ticket="))
            assertFalse("toString redacts the ticket", t.toString().contains(t.hls.substringAfter("ticket=")))
            assertEquals(200, http.get(t.hls).code)
            assertEquals(206, http.request(t.direct, "GET", null, mapOf("Range" to "bytes=0-9"), 5000).code)
            val subs = api.subtitles(s, rid)
            assertEquals(1, subs.size)
            assertEquals("en", subs[0].language)
            val sub = http.get(api.subtitleUrl(s, rid, subs[0]), mapOf("Authorization" to "Bearer ${rec.tok}"))
            assertEquals(200, sub.code)
            assertNoSecrets(srv, listOf(rec.tok))
            lines.clear()
        }
    }

    @Test fun `watch state both ways, newer wins, and a Kids profile sends only what it may see`() {
        dialects { srv ->
            val rec = paired(srv)
            val cat = CatalogSync(http, { emptyList() }, log).pass(Settings().use(rec), null, RememberedServer(), false).publish!!
            val lib = Library.build(cat)
            val s = ApiServer(rec.url, rec.tok)
            assertEquals("p1", api.profileId(s, "main"))
            assertEquals("p2", api.profileId(s, "Kids"))
            assertEquals("", api.profileId(s, "Nobody"))
            val matrix = lib.movies.first { it.title == "The Matrix" }
            val paddington = lib.movies.first { it.title == "Paddington" }
            val ws: WatchState = HashMap()
            WatchRules.record(ws, matrix.id, 1800, 8000, 1_700_000_000)
            WatchRules.markWatched(ws, paddington.id, 1_700_000_100)
            val sent = HashMap<String, Long>()
            val batch = Remote.pushBatch(ws, lib, lib.visible(Policy.ADULT).ids, sent, 100)
            assertEquals(2, batch.records.size)
            assertTrue(api.watchPut(s, "p1", Remote.watchOut(batch.records, batch.rids)))
            assertEquals("sent once", 0, Remote.pushBatch(ws, lib, lib.visible(Policy.ADULT).ids, sent, 100).records.size)
            val back = api.pullWatch(s, "p1", lib.byRid)!!
            assertEquals(Watch(1800, 8000, false, 1_700_000_000), back[matrix.id])
            assertTrue(back[paddington.id]!!.w)
            // The server's older record never overwrites a newer local one; a newer one wins.
            val local: WatchState = hashMapOf(matrix.id to Watch(2400, 8000, false, 1_800_000_000))
            assertEquals(listOf(paddington.id), WatchRules.merge(local, back))
            assertEquals(2400, local[matrix.id]!!.p)
            // Mark unwatched on the TV goes as a cleared record the server keeps.
            WatchRules.markUnwatched(ws, paddington.id, 1_700_000_500)
            val clear = Remote.pushBatch(ws, lib, lib.visible(Policy.ADULT).ids, sent, 100)
            assertTrue(api.watchPut(s, "p1", Remote.watchOut(clear.records, clear.rids)))
            assertFalse(api.pullWatch(s, "p1", lib.byRid)!![paddington.id]!!.w)
            // A Kids profile's batch leaves out what it may not see (Tape Machine refuses the whole batch otherwise).
            val kidsWs: WatchState = HashMap()
            WatchRules.record(kidsWs, matrix.id, 1800, 8000, 1_700_000_000)
            WatchRules.record(kidsWs, paddington.id, 1800, 8000, 1_700_000_000)
            val kb = Remote.pushBatch(kidsWs, lib, lib.visible(Policy.KIDS).ids, HashMap(), 100)
            assertEquals(setOf(paddington.id), kb.records.keys)
            assertTrue(api.watchPut(s, "p2", Remote.watchOut(kb.records, kb.rids)))
            assertNoSecrets(srv, listOf(rec.tok))
            lines.clear()
        }
    }

    @Test fun `an address that is not a media API falls back to DLNA`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            val pass = CatalogSync(http, { emptyList() }, log).pass(Settings().use(SavedServer(dlna.base)), null, RememberedServer(), false)
            assertEquals(SourceState.OK, pass.status.state)
            assertEquals("dlna", pass.publish!!.src)
        }
    }
}
