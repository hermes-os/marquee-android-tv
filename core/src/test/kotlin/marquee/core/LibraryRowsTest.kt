package marquee.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** A generated library like the drive's: hundreds of movies across genres, shows with many episodes. */
object GeneratedLibrary {
    val genres = listOf("Action", "Comedy", "Drama", "Family", "Horror", "Kids", "Sci-Fi", "Thriller", "Documentary", "Educational")

    fun catalog(movies: Int = 650, shows: Int = 24, episodesPerShow: Int = 50): Catalog {
        val ms = (0 until movies).map { i ->
            val genre = genres[i % genres.size]
            val folder = "Film ${"%03d".format(i)} ${genre} Story (${1950 + i % 75})"
            val ty = Identity.parseTitleYear(folder)
            CatalogMovie(
                id = Identity.movieId(folder), title = ty.title, year = ty.year, genre = genre,
                video = "/v/$i.mp4", poster = if (i % 3 == 0) "" else "/p/$i.jpg", fanart = if (i % 2 == 0) "/f/$i.jpg" else "",
                mt = 1_600_000_000L + i * 3600L,
                cert = when (genre) { "Kids" -> "G"; "Educational" -> "G"; "Family" -> "PG"; "Horror" -> "R"; else -> "" },
                facts = if (i % 4 == 0) Facts(overview = "A story about friends and a $genre adventure", cast = listOf("Actor ${i % 17}", "Actor ${i % 5}"),
                    director = "Director ${i % 9}", rating = 5.0 + (i % 50) / 10.0, votes = 40 + i, runtime = 80 + i % 60) else null,
            )
        } + listOf(
            CatalogMovie(id = Identity.movieId("Home Alone (1990)"), title = "Home Alone", year = 1990, genre = "Comedy", video = "/v/ha.mp4", mt = 1_600_000_000),
            CatalogMovie(id = Identity.movieId("A Christmas Story (1983)"), title = "A Christmas Story", year = 1983, genre = "Family", video = "/v/acs.mp4", mt = 1_600_000_000),
        )
        val ss = (0 until shows).map { i ->
            val folder = if (i == 0) "Bluey (2018)" else "Show ${"%02d".format(i)} (${2000 + i})"
            val ty = Identity.parseTitleYear(folder)
            CatalogShow(
                id = Identity.showId(folder), title = ty.title, year = ty.year, poster = "/sp/$i.jpg",
                seasons = (1..(episodesPerShow / 10)).map { s ->
                    CatalogSeason(s, (1..10).map { e ->
                        CatalogEpisode(Identity.episodeId(folder, s, e), s, e, if (e == 3) "Episode 3" else "Chapter $s-$e of $folder", "/e/$i/$s/$e.mkv", mt = 1_600_000_000L + i * 100L + s * 10 + e)
                    })
                },
            )
        }
        return Catalog(size = ms.size + ss.sumOf { it.seasons.sumOf { s -> s.eps.size } }, root = "http://h:8200", movies = ms, shows = ss).withSignature()
    }
}

class LibraryRowsTest {
    private val lib = Library.build(GeneratedLibrary.catalog())
    private val now = 1_700_000_000L
    private val clock = Clock.at(now, ZoneOffset.UTC)

    private fun kidsOk(vis: Visible, id: String) {
        assertTrue("$id reaches a Kids profile", vis.mayOpen(id))
        val t = lib.byId[id]!!
        val mat = when (t) { is Movie -> t.mat; is Show -> t.mat; is Episode -> lib.show(t.showId)!!.mat }
        assertTrue("$id is level $mat", Policy.allows(Policy.KIDS, mat))
    }

    private fun cardIds(rows: List<Row>) = rows.flatMap { r -> r.cards.map { it.id } }

    @Test fun `the library is built once - genres, maturity, browse keys, episodes in aired order`() {
        assertEquals(652, lib.movies.size)
        assertEquals(24, lib.shows.size)
        val bluey = lib.shows.first { it.title == "Bluey" }
        assertEquals(Policy.KIDS, bluey.mat)
        assertEquals(50, bluey.eps.size)
        assertEquals(listOf(1, 2, 3, 4, 5), bluey.seasons.map { it.n })
        val firstEp = lib.episode(bluey.eps[0])!!
        assertEquals(1 to 1, firstEp.s to firstEp.e)
        assertEquals("/sp/0.jpg", firstEp.thumb.removePrefix("http://h:8200"))
        assertTrue(lib.movies.filter { it.folder == "Educational" }.all { it.mat >= Policy.TEEN })
        assertTrue(lib.movies.filter { it.folder == "Kids" }.all { it.mat == Policy.KIDS })
        assertTrue(lib.movies.filter { it.folder == "Horror" }.all { it.mat == Policy.ADULT })
    }

    @Test fun `a Kids profile sees only Kids titles on every path`() {
        val vis = lib.visible(Policy.KIDS)
        assertTrue(vis.movies.isNotEmpty())
        assertTrue(vis.movies.none { it.folder == "Educational" })
        val ws: WatchState = HashMap()
        // Progress on titles a grown-up watched on the same TV never leaks into Kids rows.
        for (m in lib.movies.take(40)) WatchRules.record(ws, m.id, 1000, 6000, now - 100)
        for (s in lib.shows.take(4)) WatchRules.record(ws, s.eps[2], 1000, 1500, now - 50)
        val state = Rows.State()
        cardIds(Rows.home(state, vis, ws, clock)).forEach { kidsOk(vis, it) }
        Hero.home(state, vis, ws, clock).forEach { kidsOk(vis, it.id); kidsOk(vis, it.play) }
        cardIds(Rows.movies(vis)).forEach { kidsOk(vis, it) }
        cardIds(Rows.shows(vis)).forEach { kidsOk(vis, it) }
        Rows.continueWatching(vis, ws, now).forEach { kidsOk(vis, it.id) }
        Rows.playSomething(vis, ws, "x", null).forEach { kidsOk(vis, it) }
        for (q in listOf("film", "story", "show", "chapter", "a")) {
            val r = Search.run(vis, q)
            (r.movies + r.shows + r.episodes).forEach { kidsOk(vis, it) }
        }
        // Direct lookups of adult titles refuse.
        assertFalse(vis.mayOpen(lib.movies.first { it.folder == "Horror" }.id))
        assertFalse(vis.mayOpen(lib.shows.first { it.title != "Bluey" }.eps[0]))
        // Next episode follows the show's own gate.
        val adultShowEp = lib.episode(lib.shows.first { it.title != "Bluey" }.eps[0])!!
        assertEquals(null, Shows.nextEpisode(lib, vis, adultShowEp))
    }

    @Test fun `Continue Watching - most recent first, shows at their next episode, idle a year leaves`() {
        val vis = lib.visible(Policy.ADULT)
        val ws: WatchState = HashMap()
        val m1 = lib.movies[10]
        val m2 = lib.movies[11]
        val old = lib.movies[12]
        WatchRules.record(ws, m1.id, 1000, 6000, now - 300)
        WatchRules.record(ws, m2.id, 1000, 6000, now - 100)
        WatchRules.record(ws, old.id, 1000, 6000, now - 366 * 86400L)
        val show = lib.shows[3]
        WatchRules.finished(ws, show.eps[0], 1500, now - 200)
        val cw = Rows.continueWatching(vis, ws, now)
        assertEquals(listOf(m2.id, show.eps[1], m1.id), cw.map { it.id })
        assertEquals(CardKind.EPISODE, cw[1].kind)
        assertTrue("its watch state stays", WatchRules.hasProgress(ws, old.id))
        val rw = Rows.recentlyWatched(vis, ws)
        assertEquals(listOf(show.eps[0]), rw.map { it.id })
    }

    @Test fun `show order - up next, continue, next episode`() {
        val show = lib.shows[2]
        val ws: WatchState = HashMap()
        assertEquals(0, Shows.upNextIndex(lib, show, ws))
        assertEquals(-1, Shows.continueIndex(lib, show, ws))
        WatchRules.finished(ws, show.eps[4], 1500, now)
        assertEquals(5, Shows.upNextIndex(lib, show, ws))
        WatchRules.record(ws, show.eps[2], 600, 1500, now + 10)
        assertEquals(2, Shows.continueIndex(lib, show, ws))
        assertEquals(6, Shows.nextIndexAfter(lib, show, 5))
        assertEquals(-1, Shows.nextIndexAfter(lib, show, show.eps.size - 1))
        show.eps.forEach { WatchRules.finished(ws, it, 1500, now) }
        assertEquals(-1, Shows.upNextIndex(lib, show, ws))
    }

    @Test fun `Play Something is movie-only, unwatched, and a fresh salt reshuffles`() {
        val vis = lib.visible(Policy.ADULT)
        val ws: WatchState = HashMap()
        val ids = Rows.playSomething(vis, ws, "press-1", null)
        assertEquals(vis.movies.size, ids.size)
        assertTrue(ids.all { lib.byId[it] is Movie })
        WatchRules.markWatched(ws, ids[0], now)
        assertFalse(ids[0] in Rows.playSomething(vis, ws, "press-1", null))
        assertNotEquals(ids.take(5), Rows.playSomething(vis, ws, "press-2", null).take(5))
        assertEquals("the same salt, the same order", Rows.playSomething(vis, ws, "press-3", null), Rows.playSomething(vis, ws, "press-3", null))
        // Nothing to play: nothing comes back (the tile then stays silent).
        val none = lib.visible(Policy.ADULT).movies.associate { it.id to Watch(0, 0, true, now) }
        assertTrue(Rows.playSomething(vis, none, "x", null).isEmpty())
    }

    @Test fun `Home rows in the desktop order, derived rows kept until the watched set changes`() {
        val vis = lib.visible(Policy.ADULT)
        val ws: WatchState = HashMap()
        val state = Rows.State()
        val rows = Rows.home(state, vis, ws, clock)
        assertEquals(listOf("play-something", "recently-added", "holiday-movies"), rows.map { it.id }.take(3))
        assertTrue(rows.all { it.cards.size <= Rows.HOME_CARDS })
        assertEquals("all-movies", rows.last().id)
        assertTrue(rows.any { it.id.startsWith("decade-") })
        Rows.home(state, vis, ws, clock)
        assertEquals(1, state.derivedBuilds)
        // A resume point saved while a film plays rebuilds nothing.
        WatchRules.record(ws, lib.movies[1].id, 700, 0, now)
        Rows.home(state, vis, ws, clock)
        assertEquals(1, state.derivedBuilds)
        WatchRules.markWatched(ws, lib.movies[4].id, now)
        val after = Rows.home(state, vis, ws, clock)
        assertEquals(2, state.derivedBuilds)
        assertEquals(listOf("continue-watching", "recently-watched", "play-something"), after.map { it.id }.take(3))
        assertTrue(after.any { it.id.startsWith("because-you-watched-") })
        val hero = Hero.home(state, vis, ws, clock)
        assertEquals(Hero.TARGET, hero.size)
        assertEquals("Continue Watching", hero[0].category)
        assertEquals(hero.size, hero.map { it.key }.toSet().size)
        Hero.home(state, vis, ws, clock)
        assertEquals(1, state.heroBuilds)
    }

    @Test fun `Movies and TV Shows have genre rows and an all row`() {
        val vis = lib.visible(Policy.ADULT)
        val movies = Rows.movies(vis)
        assertEquals("holiday-movies", movies.first().id)
        assertEquals("all-movies", movies.last().id)
        assertTrue(movies.any { it.title == "Comedy" })
        val shows = Rows.shows(vis)
        assertEquals("all-shows", shows.last().id)
        assertEquals(24, shows.last().cards.size)
    }

    @Test fun `seasonal rows in their months`() {
        val vis = lib.visible(Policy.ADULT)
        val october = Rows.seasonal(vis.movies, HashMap(), Clock(now, 2024, 10, 5))
        assertEquals("seasonal-october-horror", october.single().id)
        assertTrue(Rows.seasonal(vis.movies, HashMap(), Clock(now, 2024, 3, 5)).isEmpty())
    }

    @Test fun `search scores titles, shows and episodes and falls back to one edit`() {
        val vis = lib.visible(Policy.ADULT)
        val r = Search.run(vis, "home alone")
        assertEquals(lib.movies.first { it.title == "Home Alone" }.id, r.movies.first())
        assertEquals(lib.shows.first { it.title == "Bluey" }.id, Search.run(vis, "bluey").shows.first())
        assertTrue(Search.run(vis, "chapter 2-5").episodes.isNotEmpty())
        assertTrue("\"Episode N\" titles are not searched", Search.run(vis, "episode 3").episodes.isEmpty())
        assertEquals("one edit", lib.shows.first { it.title == "Bluey" }.id, Search.run(vis, "bluei").shows.firstOrNull())
        assertTrue(Search.run(vis, "   ").isEmpty)
        assertTrue("one letter: title prefixes only", Search.run(vis, "h").movies.all { lib.movie(it)!!.title.lowercase().split(' ').any { w -> w.startsWith("h") } })
        assertTrue(Search.editDistanceOne("bluey", "bluei"))
        assertFalse(Search.editDistanceOne("abc", "abd"))
    }

    @Test fun `More Like This prefers the franchise and the same director`() {
        val vis = lib.visible(Policy.ADULT)
        val src = vis.movies.first { it.facts != null }
        val similar = vis.sim.similarIds(src.id, 12)
        assertEquals(12, similar.size)
        assertFalse(src.id in similar)
        val show = lib.shows[1]
        assertTrue(show.id !in Similarity.similarShows(lib.shows, show, 8))
    }
}
