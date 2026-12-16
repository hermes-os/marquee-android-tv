package marquee.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.pow

/** What a card stands for: a movie (opens its details), an episode (opens its show there) or a show. */
enum class CardKind { MOVIE, EPISODE, SHOW }

data class Card(val kind: CardKind, val id: String)

data class Row(val id: String, val title: String, val cards: List<Card>, val total: Int)

/** The calendar a rule reads: [now] epoch seconds and the viewer's local date. */
data class Clock(val now: Long, val year: Int, val month: Int, val day: Int) {
    companion object {
        fun at(now: Long, zone: ZoneId = ZoneId.systemDefault()): Clock {
            val d = Instant.ofEpochSecond(now).atZone(zone)
            return Clock(now, d.year, d.monthValue, d.dayOfMonth)
        }
    }
}

/**
 * Home's rows, the Movies and TV Shows rows, Play Something and the taste
 * model: the desktop's home_rows, play_something, TasteModel and
 * MovieRowsModel over one profile's visible library and watch state. No rule
 * filters by maturity: the caller hands in only what the profile may see.
 * Ported from marquee-roku `components/lib/Rows.brs`.
 */
object Rows {
    const val HOME_CARDS = 8
    const val IDLE_DAYS = 365
    const val RANKED_LIMIT = 12
    const val MIN_SMALL = 2
    const val GEM_VOTE = 7.5
    const val GEM_COUNT = 50
    const val SHORT_TONIGHT_S = 6000
    const val SEEDS = 3
    const val BYW_LIMIT = 12
    const val BYW_MIN = 4
    const val PS_LIMIT = 12
    const val HERO_LONG_S = 4500
    const val HERO_SHORT_S = 1200

    internal fun thousandths(v: Double): Long = floor(v * 1000).toLong()

    private fun make(id: String, title: String, cards: List<Card>, cap: Int): Row =
        Row(id, title, if (cap > 0 && cards.size > cap) cards.take(cap) else cards, cards.size)

    private fun movieCards(ids: List<String>) = ids.map { Card(CardKind.MOVIE, it) }

    // ---------- taste ----------

    class Taste(
        val done: Set<String>,
        val genres: Map<String, Double>,
        val directors: Map<String, Double>,
        val cast: Map<String, Double>,
        val keywords: Map<String, Double>,
    )

    /** Null while the profile has finished nothing. Every finished title adds, an episode as much as a film. */
    fun taste(vis: Visible, ws: Map<String, Watch>): Taste? {
        val done = HashSet<String>()
        val finished = ArrayList<Pair<Norm, Facts?>>()
        for (mv in vis.movies) if (WatchRules.watched(ws, mv.id)) { done += mv.id; finished += mv.n to mv.facts }
        for (sh in vis.shows) for (id in sh.eps) if (WatchRules.watched(ws, id)) { done += id; finished += sh.n to sh.facts }
        if (finished.isEmpty()) return null
        val genres = HashMap<String, Double>()
        val directors = HashMap<String, Double>()
        val cast = HashMap<String, Double>()
        val keywords = HashMap<String, Double>()
        fun add(m: HashMap<String, Double>, k: String, w: Double) { if (k.isNotEmpty()) m[k] = (m[k] ?: 0.0) + w }
        for ((n, facts) in finished) {
            n.g.forEach { add(genres, it, 80.0) }
            if (facts != null) {
                add(directors, n.dr, 90.0)
                for (i in 0 until minOf(5, n.c.size)) add(cast, n.c[i], maxOf(30, 75 - i * 10).toDouble())
                n.kw.forEach { add(keywords, it, 95.0) }
            }
        }
        return Taste(done, genres, directors, cast, keywords)
    }

    private fun affinity(t: Taste?, n: Norm, facts: Facts?): Double {
        if (t == null) return 0.0
        var score = n.g.sumOf { t.genres[it] ?: 0.0 }
        if (facts == null) return score
        if (n.dr.isNotEmpty()) score += t.directors[n.dr] ?: 0.0
        score += n.c.sumOf { t.cast[it] ?: 0.0 }
        score += n.kw.sumOf { t.keywords[it] ?: 0.0 }
        return score
    }

    fun affinity(t: Taste?, it: Title): Double = when (it) {
        is Movie -> affinity(t, it.n, it.facts)
        is Show -> affinity(t, it.n, it.facts)
        else -> 0.0
    }

    fun clampedAffinity(t: Taste?, it: Title) = minOf(260.0, affinity(t, it))

    private fun rating(f: Facts?) = if (f == null || f.rating < 0) 0.0 else f.rating
    private fun votes(f: Facts?) = if (f == null || f.votes < 0) 0.0 else f.votes.toDouble()
    private fun popularity(f: Facts?) = if (f == null || f.popularity < 0) 0.0 else f.popularity

    /** Affinity, then rating, then newest file, then browse order; at most [limit]. */
    private fun tasteRanked(t: Taste, items: List<Movie>, limit: Int): List<String> =
        items.sortedWith(
            compareByDescending<Movie> { thousandths(affinity(t, it)) }
                .thenByDescending { thousandths(rating(it.facts)) }
                .thenByDescending { it.mt }
                .thenBy { it.bk },
        ).take(limit).map { it.id }

    // ---------- Play Something ----------

    fun psWeight(it: Movie, t: Taste?): Double {
        var w = 1.0
        if (t != null) w += clampedAffinity(t, it) / 30
        if (it.facts != null) {
            w += rating(it.facts) / 2
            w += minOf(4.0, popularity(it.facts) / 25)
        }
        if (it.hasBackdrop) w += 1
        if (it.hasPoster) w += 0.5
        return w
    }

    /** The unwatched movies in the weighted shuffle of [salt]. Movies only. */
    fun playSomething(vis: Visible, ws: Map<String, Watch>, salt: String, t: Taste?): List<String> {
        data class K(val id: String, val key: Long, val bk: String)
        val seen = HashSet<String>()
        val keyed = ArrayList<K>()
        for (mv in vis.movies) {
            if (WatchRules.watched(ws, mv.id) || !seen.add(mv.id)) continue
            val w = maxOf(1.0, psWeight(mv, t))
            val r = Text.stableUnit(mv.id + "|" + salt)
            keyed += K(mv.id, floor(r.pow(1 / w) * 999999999).toLong(), mv.bk)
        }
        return keyed.sortedWith(compareByDescending<K> { it.key }.thenBy { it.bk }.thenBy { it.id }).map { it.id }
    }

    // ---------- dated rows ----------

    private class Dated(val time: Long, val title: String, val card: Card)

    private fun newestFirst(dated: List<Dated>): List<Card> =
        dated.sortedWith(compareByDescending<Dated> { it.time }.thenBy { it.title.lowercase() }.thenBy { it.card.id }).map { it.card }

    /** Movies with a resume point and one card per started show; most recently played first; 365 idle days leave it. */
    fun continueWatching(vis: Visible, ws: Map<String, Watch>, now: Long): List<Card> {
        val lib = vis.lib
        val cutoff = now - IDLE_DAYS * 86400L
        val dated = ArrayList<Dated>()
        for (mv in vis.movies) if (WatchRules.hasProgress(ws, mv.id)) {
            val t = WatchRules.last(ws, mv.id)
            if (!(t > 0 && t <= cutoff)) dated += Dated(t, mv.title, Card(CardKind.MOVIE, mv.id))
        }
        for (sh in vis.shows) {
            val idx = Shows.continueIndex(lib, sh, ws)
            if (idx < 0) continue
            val last = sh.eps.filter { WatchRules.hasState(ws, it) }.maxOfOrNull { WatchRules.last(ws, it) } ?: 0
            if (!(last > 0 && last <= cutoff)) dated += Dated(last, sh.title, Card(CardKind.EPISODE, sh.eps[idx]))
        }
        return newestFirst(dated)
    }

    /** Watched movies, and per show its most recently watched episode. */
    fun recentlyWatched(vis: Visible, ws: Map<String, Watch>): List<Card> {
        val dated = ArrayList<Dated>()
        for (mv in vis.movies) if (WatchRules.watched(ws, mv.id) && WatchRules.last(ws, mv.id) > 0) {
            dated += Dated(WatchRules.last(ws, mv.id), mv.title, Card(CardKind.MOVIE, mv.id))
        }
        for (sh in vis.shows) {
            var latest = ""
            var latestT = 0L
            for (id in sh.eps) if (WatchRules.watched(ws, id)) {
                val t = WatchRules.last(ws, id)
                if (t > 0 && (latest.isEmpty() || t > latestT)) { latest = id; latestT = t }
            }
            if (latest.isNotEmpty()) dated += Dated(latestT, sh.title, Card(CardKind.EPISODE, latest))
        }
        return newestFirst(dated)
    }

    /** Every movie and show by file date, newest first; watched titles stay. */
    fun recentlyAdded(vis: Visible): List<Card> = newestFirst(
        vis.movies.map { Dated(it.mt, it.title, Card(CardKind.MOVIE, it.id)) } +
            vis.shows.map { Dated(it.mt, it.title, Card(CardKind.SHOW, it.id)) },
    )

    /** Holiday Movies: the strongest signal first, browse order within a score; two or more. */
    fun holidayIds(movies: List<Movie>): List<String> {
        val hol = movies.filter { it.hol > 0 }
        if (hol.size < 2) return emptyList()
        return hol.sortedWith(compareByDescending<Movie> { it.hol }.thenBy { it.bk }).map { it.id }
    }

    class IdRow(val id: String, val title: String, val ids: List<String>)

    /** One row per decade of two or more movies, newest decade first, each in title order. */
    fun decades(movies: List<Movie>): List<IdRow> {
        val byDecade = movies.filter { it.year > 0 }.groupBy { (it.year / 10) * 10 }
        return byDecade.filter { it.value.size >= 2 }.toSortedMap(compareByDescending { it }).map { (d, list) ->
            IdRow("decade-${d}s", "The ${d}s", list.sortedBy { it.title.lowercase() }.map { it.id })
        }
    }

    // ---------- seasonal and hero score ----------

    /** Rating x 100, 180 for a backdrop, 50 for a poster, length bonuses, up to 70 for a new file. */
    fun heroScore(it: Title, dur: Int, date: Long, newest: Long): Double {
        val facts = when (it) { is Movie -> it.facts; is Show -> it.facts; else -> null }
        var score = rating(facts) * 100
        val hasBackdrop = when (it) { is Movie -> it.hasBackdrop; is Show -> it.hasBackdrop; else -> false }
        if (hasBackdrop) score += 180
        if (it is Show || (it is Movie && it.hasPoster)) score += 50
        if (dur > 0) {
            if (dur >= HERO_LONG_S) score += 30
            if (dur < HERO_SHORT_S) score -= 180
        }
        if (newest >= 0) {
            val age = maxOf(0L, newest - date)
            val bonus = 70 - (age / 2592000.0) * 70
            if (bonus > 0) score += bonus
        }
        return score
    }

    private fun hasGenre(m: Movie, names: List<String>) = names.any { it in m.n.gset }

    fun isOctoberHorror(m: Movie): Boolean =
        hasGenre(m, listOf("horror")) || listOf("halloween", "haunted", "ghost").any { m.n.hay.contains(it) }

    fun isSummerBlockbuster(m: Movie): Boolean {
        if (!hasGenre(m, listOf("action", "adventure", "science fiction", "sci fi", "fantasy"))) return false
        return votes(m.facts) >= 100 || popularity(m.facts) >= 10 || rating(m.facts) >= 7.0
    }

    /** October Horror in October, Summer Blockbusters from June to August, each with two or more movies. */
    fun seasonal(movies: List<Movie>, ws: Map<String, Watch>, clock: Clock): List<IdRow> {
        if (movies.isEmpty()) return emptyList()
        var pick: Triple<String, String, List<Movie>>? = null
        if (clock.month == 10) {
            val chosen = movies.filter { isOctoberHorror(it) }
            if (chosen.size >= 2) pick = Triple("seasonal-october-horror", "October Horror", chosen)
        }
        if (pick == null && clock.month in 6..8) {
            val chosen = movies.filter { isSummerBlockbuster(it) }
            if (chosen.size >= 2) pick = Triple("seasonal-summer-blockbusters", "Summer Blockbusters", chosen)
        }
        val (id, title, items) = pick ?: return emptyList()
        val newest = items.maxOf { it.mt }
        val salt = "$id-${clock.year}-${clock.month}-${clock.day}"
        val ids = items.sortedWith(
            compareByDescending<Movie> {
                thousandths(heroScore(it, WatchRules.duration(it, ws), it.mt, newest) + Text.stableUnit(it.id + "|" + salt))
            }.thenBy { it.bk },
        ).map { it.id }
        return listOf(IdRow(id, title, ids))
    }

    // ---------- taste rows ----------

    fun tasteRows(vis: Visible, ws: Map<String, Watch>, t: Taste?): List<IdRow> {
        if (t == null) return emptyList()
        val rows = ArrayList<IdRow>()
        val movies = vis.movies
        val seeds = movies.filter { WatchRules.watched(ws, it.id) }
            .sortedWith(compareByDescending<Movie> { it.mt }.thenBy { it.bk }).take(SEEDS)
        if (seeds.isNotEmpty()) {
            val want = BYW_LIMIT + ws.values.count { it.w }
            for (seed in seeds) {
                val ids = vis.sim.similarIds(seed.id, want)
                    .filter { it in vis.ids && !WatchRules.watched(ws, it) }.take(BYW_LIMIT)
                if (ids.size >= BYW_MIN) rows += IdRow("because-you-watched-${seed.id}", "Because You Watched ${seed.title}", ids)
            }
        }
        val gems = movies.filter {
            !WatchRules.watched(ws, it.id) && it.facts != null && rating(it.facts) >= GEM_VOTE && votes(it.facts) >= GEM_COUNT
        }
        tasteRanked(t, gems, RANKED_LIMIT).takeIf { it.size >= MIN_SMALL }?.let { rows += IdRow("hidden-gems", "Hidden Gems", it) }
        val short = movies.filter {
            !WatchRules.watched(ws, it.id) && WatchRules.runtime(it, ws).let { rt -> rt in 1..SHORT_TONIGHT_S }
        }
        tasteRanked(t, short, RANKED_LIMIT).takeIf { it.size >= MIN_SMALL }?.let { rows += IdRow("short-tonight", "Short Tonight", it) }
        return rows
    }

    /** Which side of every length the derived rows read a recorded length is on. */
    fun lengthBucket(d: Int): Int {
        if (d <= 0) return 0
        var b = 1
        if (d > SHORT_TONIGHT_S) b++
        if (d >= HERO_SHORT_S) b++
        if (d >= HERO_LONG_S) b++
        return b
    }

    /** What the taste, seasonal and Play Something rows depend on: which titles are watched and their length buckets. */
    fun watchSignature(ws: Map<String, Watch>): String {
        val parts = ws.mapNotNull { (id, v) ->
            when {
                v.w -> id + "w" + lengthBucket(v.d)
                v.d > 0 -> id + "b" + lengthBucket(v.d)
                else -> null
            }
        }.sorted()
        return Text.stableHash(parts.joinToString(",")).toString() + "/" + parts.size
    }

    class Derived(val taste: Taste?, val ps: List<String>, val tasteRows: List<IdRow>, val seasonal: List<IdRow>)

    /** What Home keeps between builds for one profile: the derived rows and the hero, with their signatures. */
    class State {
        internal var derived: Derived? = null
        internal var derivedSig = ""
        var derivedBuilds = 0; internal set
        internal var hero: List<Spotlight>? = null
        internal var heroSig = ""
        var heroBuilds = 0; internal set
    }

    /** The rows that depend on the library, the watched set and the day, built again only when one changes. */
    fun derived(state: State, vis: Visible, ws: Map<String, Watch>, clock: Clock): Derived {
        val sig = vis.sig + "|" + watchSignature(ws) + "|" + "${clock.year}-${clock.month}-${clock.day}"
        state.derived?.let { if (state.derivedSig == sig) return it }
        val t = taste(vis, ws)
        val d = Derived(t, playSomething(vis, ws, "home", t).take(PS_LIMIT), tasteRows(vis, ws, t), seasonal(vis.movies, ws, clock))
        state.derived = d
        state.derivedSig = sig
        state.derivedBuilds++
        return d
    }

    class LibraryRows(val holiday: List<String>, val decades: List<IdRow>, val allMovies: List<String>, val recentlyAdded: List<Card>)

    internal fun libraryRows(vis: Visible) = LibraryRows(
        holidayIds(vis.movies), decades(vis.movies), vis.movies.sortedBy { it.bk }.map { it.id }, recentlyAdded(vis),
    )

    /** Home's rows in the desktop order. */
    fun home(state: State, vis: Visible, ws: Map<String, Watch>, clock: Clock): List<Row> {
        val libRows = vis.libRows
        val d = derived(state, vis, ws, clock)
        val rows = ArrayList<Row>()
        fun add(r: Row) { if (r.total > 0) rows += r }
        add(make("continue-watching", "Continue Watching", continueWatching(vis, ws, clock.now), HOME_CARDS))
        add(make("recently-watched", "Recently Watched", recentlyWatched(vis, ws), HOME_CARDS))
        add(make("play-something", "Play Something", movieCards(d.ps), HOME_CARDS))
        d.tasteRows.forEach { add(make(it.id, it.title, movieCards(it.ids), HOME_CARDS)) }
        d.seasonal.forEach { add(make(it.id, it.title, movieCards(it.ids), HOME_CARDS)) }
        add(make("recently-added", "Recently Added", libRows.recentlyAdded, HOME_CARDS))
        add(make("holiday-movies", "Holiday Movies", movieCards(libRows.holiday), HOME_CARDS))
        libRows.decades.forEach { add(make(it.id, it.title, movieCards(it.ids), HOME_CARDS)) }
        add(make("all-movies", "All Movies", movieCards(libRows.allMovies), HOME_CARDS))
        return rows
    }

    /** Genre rows (each in browse order), one per genre in case-insensitive order, skipping one that holds every title. */
    private fun byGenre(items: List<Pair<String, List<String>>>, bk: Map<String, String>, kind: CardKind, prefix: String): List<Row> {
        val sorted = items.sortedBy { bk[it.first] }
        val byGenre = LinkedHashMap<String, Pair<String, MutableList<String>>>()
        for ((id, genres) in sorted) for (g in genres) {
            if (g == "Other") continue
            byGenre.getOrPut(g.lowercase()) { g to ArrayList() }.second += id
        }
        return byGenre.toSortedMap().values.filter { it.second.size < sorted.size }
            .map { (title, ids) -> make(prefix + title, title, ids.map { Card(kind, it) }, 0) }
    }

    /** Movies: Holiday Movies, a row per genre, All Movies. */
    fun movies(vis: Visible): List<Row> {
        val rows = ArrayList<Row>()
        val libRows = vis.libRows
        if (libRows.holiday.isNotEmpty()) rows += make("holiday-movies", "Holiday Movies", movieCards(libRows.holiday), 0)
        rows += byGenre(vis.movies.map { it.id to it.genres }, vis.movies.associate { it.id to it.bk }, CardKind.MOVIE, "genre-")
        if (libRows.allMovies.isNotEmpty()) rows += make("all-movies", "All Movies", movieCards(libRows.allMovies), 0)
        return rows
    }

    /** TV Shows: a row per genre, All Shows. */
    fun shows(vis: Visible): List<Row> {
        val rows = ArrayList(byGenre(vis.shows.map { it.id to it.genres }, vis.shows.associate { it.id to it.bk }, CardKind.SHOW, "tv-genre-"))
        val all = vis.shows.sortedBy { it.bk }.map { Card(CardKind.SHOW, it.id) }
        if (all.isNotEmpty()) rows += make("all-shows", "All Shows", all, 0)
        return rows
    }
}
