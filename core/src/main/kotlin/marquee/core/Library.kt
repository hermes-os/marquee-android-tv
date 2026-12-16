package marquee.core

/**
 * The library as every rule reads it: movies, shows and episodes built once
 * from the catalog, with everything that depends on the titles alone
 * (genres, maturity, franchise, browse key, holiday score) worked out here.
 * Watch state never lives on an item: rules read it from a [WatchState].
 * Ported from marquee-roku `components/lib/Titles.brs`.
 */
class Norm(
    val g: List<String>,
    val gset: Set<String>,
    val dr: String,
    val c: List<String>,
    val kw: List<String>,
    val hay: String,
)

sealed class Title {
    abstract val id: String
    abstract val kind: Kind
    abstract val title: String
    abstract val rid: String
    abstract val mt: Long
}

class Movie(
    override val id: String,
    override val title: String,
    val year: Int,
    val folder: String,
    val facts: Facts?,
    val genres: List<String>,
    val mat: Int,
    val fam: String,
    val bk: String,
    val hol: Int,
    val n: Norm,
    override val mt: Long,
    val poster: String,
    val backdrop: String,
    val video: String,
    val sub: String,
    val fmt: String,
    val file: String,
    override val rid: String,
    /** The file's length in seconds as the server measured it, 0 unknown. */
    val len: Int = 0,
) : Title() {
    override val kind get() = Kind.MOVIE
    val hasBackdrop get() = backdrop.isNotEmpty()
    val hasPoster get() = poster.isNotEmpty()
}

class Season(val n: Int, val eps: List<String>)

class Show(
    override val id: String,
    override val title: String,
    val year: Int,
    val facts: Facts?,
    val genres: List<String>,
    val mat: Int,
    val fam: String,
    val bk: String,
    val hol: Int,
    val n: Norm,
    val poster: String,
    val backdrop: String,
    val eps: List<String>,
    val seasons: List<Season>,
    override val mt: Long,
    override val rid: String,
) : Title() {
    override val kind get() = Kind.SHOW
    val hasBackdrop get() = backdrop.isNotEmpty()
}

class Episode(
    override val id: String,
    val showId: String,
    val s: Int,
    val e: Int,
    override val title: String,
    val overview: String,
    val video: String,
    val sub: String,
    val thumb: String,
    override val mt: Long,
    val fmt: String,
    override val rid: String,
    /** The file's length in seconds as the server measured it, 0 unknown. */
    val len: Int = 0,
) : Title() {
    override val kind get() = Kind.EPISODE
    val label get() = "S$s E$e"
}

class Library(
    val movies: List<Movie>,
    val shows: List<Show>,
    val byId: Map<String, Title>,
    /** Server id -> the app's id. */
    val byRid: Map<String, String>,
    val root: String,
    val sig: String,
    val src: String,
) {
    fun movie(id: String) = byId[id] as? Movie
    fun show(id: String) = byId[id] as? Show
    fun episode(id: String) = byId[id] as? Episode

    /** The titles a profile of [maturity] may see. Episodes follow their show. */
    fun visible(maturity: Int): Visible {
        val mv = movies.filter { Policy.allows(maturity, it.mat) }
        val sh = shows.filter { Policy.allows(maturity, it.mat) }
        val ids = HashSet<String>()
        mv.forEach { ids += it.id }
        sh.forEach { ids += it.id; ids += it.eps }
        return Visible(this, mv, sh, ids, maturity, "$sig#$maturity")
    }

    /** The show an episode belongs to, or the show itself. */
    fun showOf(t: Title): Show? = when (t) {
        is Show -> t
        is Episode -> show(t.showId)
        is Movie -> null
    }

    companion object {
        val EMPTY = Library(emptyList(), emptyList(), emptyMap(), emptyMap(), "", "", "dlna")

        fun build(cat: Catalog): Library {
            val byId = LinkedHashMap<String, Title>()
            val byRid = HashMap<String, String>()
            val movies = ArrayList<Movie>()
            for (mv in cat.movies) {
                val nt = Text.norm(mv.title)
                val local = Policy.localGenres(Kind.MOVIE, mv.title, mv.genre)
                val genres = Policy.displayGenres(local, mv.gen)
                val fam = Text.franchiseKeyOf(nt)
                val norm = norm(nt, genres, mv.facts)
                val backdrop = CatalogUrls.join(cat, mv.fanart)
                val poster = CatalogUrls.join(cat, mv.poster).ifEmpty { backdrop }
                val item = Movie(
                    id = mv.id, title = mv.title, year = mv.year, folder = mv.genre, facts = mv.facts,
                    genres = genres,
                    mat = Policy.stricter(Policy.maturity(mv.cert.ifEmpty { null }, genres, mv.genre), mv.smat),
                    fam = fam, bk = Text.browseKeyOf(nt, mv.title, mv.year, fam),
                    hol = Text.holidayScoreOf(nt, norm.hay), n = norm, mt = mv.mt,
                    poster = poster, backdrop = backdrop,
                    video = CatalogUrls.join(cat, mv.video), sub = CatalogUrls.join(cat, mv.srt),
                    fmt = mv.fmt, file = Identity.folderName(mv.title, mv.year), rid = mv.rid, len = mv.len,
                )
                movies += item
                byId[item.id] = item
                if (item.rid.isNotEmpty()) byRid[item.rid] = item.id
            }
            val shows = ArrayList<Show>()
            for (sh in cat.shows) {
                val nt = Text.norm(sh.title)
                val local = Policy.localGenres(Kind.SHOW, sh.title, null)
                val genres = Policy.displayGenres(local, sh.gen)
                val fam = Text.franchiseKeyOf(nt)
                val norm = norm(nt, genres, sh.facts)
                val backdrop = CatalogUrls.join(cat, sh.fanart)
                val poster = CatalogUrls.join(cat, sh.poster).ifEmpty { backdrop }
                // Wide episode cards: the episode's own picture, then the show's fanart, then its poster.
                val epFallback = backdrop.ifEmpty { poster }
                val episodes = ArrayList<Episode>()
                var showMt = 0L
                var showMat = sh.smat
                for (season in sh.seasons) for (ep in season.eps) {
                    episodes += Episode(
                        id = ep.id, showId = sh.id, s = ep.s, e = ep.e, title = ep.title, overview = ep.overview,
                        video = CatalogUrls.join(cat, ep.video), sub = CatalogUrls.join(cat, ep.srt),
                        thumb = CatalogUrls.join(cat, ep.thumb).ifEmpty { epFallback },
                        mt = ep.mt, fmt = ep.fmt, rid = ep.rid, len = ep.len,
                    )
                    if (ep.mt > showMt) showMt = ep.mt
                    if (ep.smat > showMat) showMat = ep.smat
                }
                if (episodes.isEmpty()) continue
                val sorted = episodes.sortedWith(compareBy({ it.s }, { it.e }))
                val seasons = ArrayList<Season>()
                var cur: MutableList<String>? = null
                var curN = Int.MIN_VALUE
                for (e in sorted) {
                    if (cur == null || e.s != curN) {
                        cur = ArrayList(); curN = e.s; seasons += Season(e.s, cur)
                    }
                    cur += e.id
                    byId[e.id] = e
                    if (e.rid.isNotEmpty()) byRid[e.rid] = e.id
                }
                val show = Show(
                    id = sh.id, title = sh.title, year = sh.year, facts = sh.facts, genres = genres,
                    mat = Policy.stricter(Policy.maturity(null, genres, null), showMat),
                    fam = fam, bk = Text.browseKeyOf(nt, sh.title, sh.year, fam),
                    hol = Text.holidayScoreOf(nt, norm.hay), n = norm,
                    poster = poster, backdrop = backdrop, eps = sorted.map { it.id }, seasons = seasons,
                    mt = showMt, rid = sh.rid,
                )
                shows += show
                byId[show.id] = show
                if (show.rid.isNotEmpty()) byRid[show.rid] = show.id
            }
            return Library(movies, shows, byId, byRid, cat.root, cat.sig, cat.src)
        }

        /** The normalized names the taste, similarity and seasonal rules compare. */
        fun norm(normalizedTitle: String, genres: List<String>, facts: Facts?): Norm {
            val g = ArrayList<String>()
            val gset = LinkedHashSet<String>()
            for (k in genres.map { Text.norm(it) }) if (k.isNotEmpty() && gset.add(k)) g += k
            val dr = facts?.director?.let { Text.norm(it) } ?: ""
            val c = facts?.cast?.map { Text.norm(it) } ?: emptyList()
            val kw = facts?.keywords?.map { Text.norm(it) } ?: emptyList()
            val ov = facts?.overview?.let { Text.norm(it) } ?: ""
            return Norm(g, gset, dr, c, kw, "$normalizedTitle $ov ${g.joinToString(" ")}")
        }
    }
}

/** The part of a library one profile may see. Similarity and row caches hang off it. */
class Visible(
    val lib: Library,
    val movies: List<Movie>,
    val shows: List<Show>,
    val ids: Set<String>,
    val maturity: Int,
    val sig: String,
) {
    internal val sim: Similarity by lazy { Similarity.build(movies) }
    internal val nearest = HashMap<String, Set<String>>()
    internal val libRows: Rows.LibraryRows by lazy { Rows.libraryRows(this) }

    /** Whether the profile may open this title (an episode follows its show). */
    fun mayOpen(id: String): Boolean = id in ids

    /** More Like This for a title the profile may see, only titles it may see. */
    fun moreLikeThis(t: Title, limit: Int = 12): List<String> = when (t) {
        is Movie -> sim.similarIds(t.id, limit)
        is Show -> Similarity.similarShows(shows, t, limit)
        is Episode -> lib.show(t.showId)?.let { Similarity.similarShows(shows, it, limit) } ?: emptyList()
    }.filter { mayOpen(it) }
}

/** One profile's watch record of a title: position and length in seconds, watched, last played (epoch s). */
data class Watch(val p: Int, val d: Int, val w: Boolean, val t: Long)

typealias WatchState = MutableMap<String, Watch>

object Shows {
    /** The last episode with watch state decides what is up next; -1 when watched through. */
    fun upNextIndex(lib: Library, show: Show, ws: Map<String, Watch>): Int {
        val eps = show.eps
        for (i in eps.indices.reversed()) {
            val id = eps[i]
            if (!WatchRules.hasState(ws, id)) continue
            if (WatchRules.hasProgress(ws, id)) return i
            val seen = HashSet<String>()
            for (cid in eps) if (WatchRules.watched(ws, cid)) lib.episode(cid)?.let { seen += "${it.s}x${it.e}" }
            var nxt = i + 1
            while (nxt < eps.size) {
                val c = lib.episode(eps[nxt]) ?: break
                if ("${c.s}x${c.e}" !in seen) break
                nxt++
            }
            return if (nxt < eps.size) nxt else -1
        }
        return if (eps.isEmpty()) -1 else 0
    }

    /** An episode left part-way wins (most recently played, the later on a tie); an untouched show has none. */
    fun continueIndex(lib: Library, show: Show, ws: Map<String, Watch>): Int {
        val eps = show.eps
        var best = -1
        for (i in eps.indices) {
            if (WatchRules.hasProgress(ws, eps[i]) &&
                (best < 0 || WatchRules.last(ws, eps[i]) >= WatchRules.last(ws, eps[best]))) best = i
        }
        if (best >= 0) return best
        if (eps.none { WatchRules.hasState(ws, it) }) return -1
        return upNextIndex(lib, show, ws)
    }

    /** The next episode in aired order, skipping another copy of the same season and episode; -1 at the end. */
    fun nextIndexAfter(lib: Library, show: Show, index: Int): Int {
        val eps = show.eps
        if (index < 0 || index >= eps.size) return -1
        val cur = lib.episode(eps[index]) ?: return -1
        for (n in index + 1 until eps.size) {
            val c = lib.episode(eps[n]) ?: continue
            if (c.s != cur.s || c.e != cur.e) return n
        }
        return -1
    }

    /** The episode after [ep] the profile may see, or null. */
    fun nextEpisode(lib: Library, vis: Visible, ep: Episode): Episode? {
        val show = lib.show(ep.showId) ?: return null
        if (!vis.mayOpen(show.id)) return null
        val idx = nextIndexAfter(lib, show, show.eps.indexOf(ep.id))
        return if (idx < 0) null else lib.episode(show.eps[idx])
    }
}
