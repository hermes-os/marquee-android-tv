package marquee.core

import marquee.core.dlna.Dlna
import marquee.core.dlna.LibraryScan
import marquee.core.dlna.Ssdp
import marquee.core.dlna.TitleCleaner
import marquee.core.net.UrlConnectionHttp
import marquee.core.testing.FakeDlnaServer
import marquee.core.testing.FixtureLibrary
import marquee.core.testing.SsdpResponder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The DLNA scanner against a real local ContentDirectory (SOAP over HTTP) and SSDP responder. */
class DlnaIntegrationTest {
    private val http = UrlConnectionHttp()

    private fun scan(server: FakeDlnaServer, pageSize: Int = 200): LibraryScan.Result {
        val d = Dlna.describe(http, server.location)!!
        return LibraryScan.scan(http, d, pageSize)
    }

    @Test fun `SSDP finds the media server and ignores other devices`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            SsdpResponder(listOf(dlna.location)).use { ssdp ->
                val found = Ssdp.discover(1500, ssdp.address)
                assertEquals(listOf(dlna.location), found.map { it.location })
                assertTrue("sent twice: UDP is lossy", ssdp.searches.get() >= 2)
            }
        }
    }

    @Test fun `SSDP reply parsing`() {
        assertNull(Ssdp.parseReply("HTTP/1.1 404 Not Found\r\nLOCATION: http://x/\r\n"))
        assertNull(Ssdp.parseReply("HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\nLOCATION: http://x/\r\n"))
        val r = Ssdp.parseReply("HTTP/1.1 200 OK\r\nlocation: http://10.0.0.5:8200/rootDesc.xml\r\nUsn: uuid:1\r\n\r\n")!!
        assertEquals("http://10.0.0.5:8200/rootDesc.xml", r.location)
        assertEquals("uuid:1", r.usn)
        assertTrue(Ssdp.searchText().contains("ST: urn:schemas-upnp-org:device:MediaServer:1"))
    }

    @Test fun `the device description names the ContentDirectory`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            val d = Dlna.describe(http, dlna.location)!!
            assertEquals(dlna.udn, d.udn)
            assertEquals("Tape Machine (iMac)", d.name)
            assertEquals(dlna.base + "/ctl/ContentDir", d.control)
            assertEquals(dlna.base, d.base)
        }
        assertNull(Dlna.parseDescription("<root><device><UDN>x</UDN></device></root>", "http://h/d.xml"))
    }

    @Test fun `the folder view becomes the catalog with full-size art and sidecars`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            val cat = (scan(dlna) as LibraryScan.Result.Ok).catalog
            assertEquals("dlna", cat.src)
            assertEquals(dlna.base, cat.root)
            assertEquals(7, cat.movies.size)
            val matrix = cat.movies.first { it.title == "The Matrix" }
            assertEquals(1999, matrix.year)
            assertEquals("Action", matrix.genre)
            assertEquals(Identity.movieId("The Matrix (1999)"), matrix.id)
            // The largest video is the movie: the trailer beside it never wins.
            assertTrue(matrix.video.startsWith("/MediaItems/"))
            assertTrue(matrix.poster.startsWith("/MediaItems/") && matrix.poster.endsWith(".jpg"))
            assertTrue(matrix.fanart.endsWith(".jpg"))
            assertTrue("the <video>.srt sidecar", matrix.srt.endsWith(".srt"))
            assertEquals("mkv", cat.movies.first { it.title == "The Matrix Reloaded" }.fmt)
            assertEquals("", cat.movies.first { it.title == "Halloween" }.poster)
            assertTrue(matrix.mt > 0)

            val bluey = cat.shows.first { it.title == "Bluey" }
            assertEquals(2018, bluey.year)
            assertEquals(Identity.showId("Bluey (2018)"), bluey.id)
            assertEquals(listOf(1, 2), bluey.seasons.map { it.n })
            val e1 = bluey.seasons[0].eps[0]
            assertEquals("Magic Xylophone", e1.title)
            assertEquals(Identity.episodeId("Bluey (2018)", 1, 1), e1.id)
            // The episode's own <episode>.jpg at full size, not the 160 px album art.
            assertTrue(e1.thumb.startsWith("/MediaItems/"))
            assertTrue(e1.srt.endsWith(".srt"))
            assertEquals("Hospital", bluey.seasons[0].eps[1].title)
            // No picture of its own: the server's album art is all there is (none here).
            assertEquals("", bluey.seasons[1].eps[0].thumb)

            val office = cat.shows.first { it.title == "The Office (US)" }
            assertEquals("Specials are skipped", listOf(1, 2), office.seasons.map { it.n })
            assertEquals(listOf("Pilot", "Diversity Day"), office.seasons[0].eps.map { it.title })
            assertEquals("The Dundies", office.seasons[1].eps[0].title)
            assertEquals(cat.signature(), cat.sig)
        }
    }

    @Test fun `paged Browse returns a big folder whole, each title once, even with overlapping pages`() {
        val lib = FixtureLibrary.standard(extraComedies = 130, longSeason = 120)
        FakeDlnaServer(lib, pageCap = 25).use { dlna ->
            val cat = (scan(dlna, pageSize = 100) as LibraryScan.Result.Ok).catalog
            assertEquals(137, cat.movies.size)
            assertEquals(120, cat.shows.first { it.title == "Long Show" }.seasons[0].eps.size)
            assertEquals(cat.movies.size, cat.movies.map { it.id }.toSet().size)
            dlna.overlap = true
            val again = (scan(dlna, pageSize = 100) as LibraryScan.Result.Ok).catalog
            assertEquals(cat.sig, again.sig)
        }
    }

    @Test fun `a server that dies mid-scan publishes nothing`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            dlna.failAfter = dlna.browseCalls.get() + 6
            assertEquals(LibraryScan.Result.Error, scan(dlna))
        }
    }

    @Test fun `automatic mode keeps the cached library when the server is gone, and never empties it`() {
        val lib = FixtureLibrary.standard()
        val dlna = FakeDlnaServer(lib)
        val ssdp = SsdpResponder(listOf(dlna.location))
        val ssdpAt = ssdp.address
        val sync = CatalogSync(http, { Ssdp.discover(800, ssdpAt).map { it.location } })
        val first = sync.pass(Settings(), null, RememberedServer(), force = false)
        assertEquals(SourceState.OK, first.status.state)
        val shown = first.publish!!
        assertEquals(RememberedServer(dlna.udn, dlna.location), first.remember)
        // The same library again: nothing to publish.
        val same = sync.pass(Settings(), shown, first.remember!!, force = false)
        assertNull(same.publish)
        // The server goes away: offline, with the cached catalog left on screen.
        dlna.close()
        ssdp.close()
        val gone = sync.pass(Settings(), shown, first.remember, force = false)
        assertEquals(SourceState.OFFLINE, gone.status.state)
        assertNull(gone.publish)
        assertTrue(gone.status.notice.startsWith("Can't reach"))
    }

    @Test fun `a smaller second server never stands in for the remembered library`() {
        assertEquals("", LibraryScan.chooseServer(listOf(LibraryScan.Scanned("air", 10)), "imac", 500))
        assertEquals("imac", LibraryScan.chooseServer(listOf(LibraryScan.Scanned("air", 10), LibraryScan.Scanned("imac", 500)), "imac", 500))
        assertEquals("big", LibraryScan.chooseServer(listOf(LibraryScan.Scanned("big", 900), LibraryScan.Scanned("imac", 500)), "imac", 500))
        assertEquals("air", LibraryScan.chooseServer(listOf(LibraryScan.Scanned("air", 10)), "", 0))
    }

    @Test fun `a DLNA server named by its address in Settings`() {
        FakeDlnaServer(FixtureLibrary.standard()).use { dlna ->
            val sync = CatalogSync(http, { emptyList() })
            val settings = Settings().use(SavedServer(dlna.base, kind = "dlna"))
            val pass = sync.pass(settings, null, RememberedServer(), false)
            assertEquals(SourceState.OK, pass.status.state)
            assertEquals(7, pass.publish!!.movies.size)
        }
    }

    @Test fun `episode titles are cleaned of the show, the token and release junk`() {
        assertEquals("The Title", TitleCleaner.episodeTitle("Show - S01E02 - The Title.720p.WEB", 2))
        assertEquals("House of Bloo's", TitleCleaner.episodeTitle("Fosters - 1x00 - House of Bloo's", 0))
        assertEquals("Hospital", TitleCleaner.episodeTitle("Bluey.S01E02.Hospital.720p.WEB-DL.x264", 2))
        assertEquals("Episode 7", TitleCleaner.episodeTitle("Show.S01E07.1080p.BluRay.x265", 7))
        assertEquals(1 to 7, LibraryScan.episodeToken("show 1x07 name"))
        assertEquals(2 to 3, LibraryScan.episodeToken("Show s02 e03"))
        assertNull(LibraryScan.episodeToken("Show 2019 Special"))
        assertEquals(3, LibraryScan.seasonNumber("season 03"))
        assertEquals(-1, LibraryScan.seasonNumber("Specials"))
    }

    @Test fun `DIDL text is unescaped both ways`() {
        val body = Dlna.browseBody("64\$0&<1>", 0, 10)
        assertTrue(body.contains("<ObjectID>64\$0&amp;&lt;1&gt;</ObjectID>"))
        assertFalse(body.contains("<1>"))
        assertNotNull(Dlna.parseBrowse("<s:Envelope xmlns:s=\"x\"><s:Body><u:BrowseResponse xmlns:u=\"y\"><Result>&lt;DIDL-Lite&gt;&lt;container id=\"1\"&gt;&lt;dc:title&gt;Tom &amp;amp; Jerry&lt;/dc:title&gt;&lt;/container&gt;&lt;/DIDL-Lite&gt;</Result><NumberReturned>1</NumberReturned><TotalMatches>1</TotalMatches></u:BrowseResponse></s:Body></s:Envelope>"))
        val page = Dlna.parseBrowse("<s:Envelope xmlns:s=\"x\"><s:Body><u:BrowseResponse xmlns:u=\"y\"><Result>&lt;DIDL-Lite&gt;&lt;container id=\"1\"&gt;&lt;dc:title&gt;Tom &amp;amp; Jerry&lt;/dc:title&gt;&lt;/container&gt;&lt;/DIDL-Lite&gt;</Result><NumberReturned>1</NumberReturned><TotalMatches>1</TotalMatches></u:BrowseResponse></s:Body></s:Envelope>")!!
        assertEquals("Tom & Jerry", page.entries[0].title)
    }
}
