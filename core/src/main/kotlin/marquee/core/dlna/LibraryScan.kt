package marquee.core.dlna

import marquee.core.Catalog
import marquee.core.CatalogEpisode
import marquee.core.CatalogMovie
import marquee.core.CatalogSeason
import marquee.core.CatalogServer
import marquee.core.CatalogShow
import marquee.core.Identity
import marquee.core.net.Http

/**
 * The library layout on a media server, turned into the catalog:
 *
 *   <library root>/MOVIES/<Genre>/<Title (Year)>/<video> + poster.jpg, fanart.jpg, <video>.srt
 *   <library root>/TV/<Show>/poster.jpg, fanart.jpg
 *   <library root>/TV/<Show>/Season N/<episode videos> + <episode>.jpg + <episode>.srt
 *
 * The library root is whichever folder holds MOVIES and TV, however deep the
 * server's media folder sits above it. The folder view is read untyped (as
 * minidlna serves it with `media_dir` indexing every type), so the pictures
 * are listed beside the videos at full size.
 * Ported from marquee-roku `components/Library.brs`.
 */
object LibraryScan {
    sealed class Result {
        data class Ok(val catalog: Catalog) : Result()
        /** No library (or an empty one) on this server. */
        object None : Result()
        /** The scan did not finish; nothing to publish. */
        object Error : Result()
    }

    /** "http://host:8200/MediaItems/35.mp4" -> "/MediaItems/35.mp4"; other URLs stay absolute. */
    fun rel(base: String, url: String): String {
        if (url.isEmpty()) return ""
        return if (url.lowercase().startsWith(base.lowercase() + "/")) url.substring(base.length) else url
    }

    fun fmt(url: String): String = if (url.substringBefore('?').lowercase().endsWith(".mkv")) "mkv" else "mp4"

    /** Image items in a folder, by lowercased title (file name without extension). */
    private fun images(kids: List<DidlEntry>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (k in kids) if (!k.folder && k.video.isEmpty() && k.image.isNotEmpty()) out.putIfAbsent(k.title.lowercase(), k.image)
        return out
    }

    private fun pick(images: Map<String, String>, names: List<String>): String = names.firstNotNullOfOrNull { images[it] } ?: ""

    /** One movie folder's children -> its movie; the largest video wins, so a trailer beside it never does. */
    fun movieFromFolder(base: String, genre: String, folder: String, kids: List<DidlEntry>): CatalogMovie? {
        val video = kids.filter { !it.folder && it.video.isNotEmpty() && !Identity.isJunkName(it.title) }.maxByOrNull { it.size } ?: return null
        val imgs = images(kids)
        val ty = Identity.parseTitleYear(folder)
        return CatalogMovie(
            id = Identity.movieId(folder), title = ty.title, year = ty.year, genre = genre,
            video = rel(base, video.video), fmt = fmt(video.video),
            poster = rel(base, pick(imgs, listOf("poster", "folder", "cover"))),
            fanart = rel(base, pick(imgs, listOf("fanart", "backdrop"))),
            srt = rel(base, video.srt), mt = video.date,
        )
    }

    private val seasonRx = Regex("^season\\s*0*(\\d+)$", RegexOption.IGNORE_CASE)

    /** "Season 3" -> 3; -1 for any other folder (Specials). */
    fun seasonNumber(name: String): Int = seasonRx.matchEntire(name.trim())?.groupValues?.get(1)?.toInt() ?: -1

    private val sxe = Regex("S(\\d+)\\s*E(\\d+)", RegexOption.IGNORE_CASE)
    private val nxn = Regex("(?:^|[^0-9])(\\d{1,2})x(\\d{2,3})(?:[^0-9]|$)", RegexOption.IGNORE_CASE)

    /** Season and episode named in a title: SxxEyy, Sxx Eyy or NxNN; null when none. */
    fun episodeToken(title: String): Pair<Int, Int>? {
        val m = sxe.find(title) ?: nxn.find(title) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    /** One season folder's children -> its episodes in (season, episode) order. */
    fun episodesFromSeason(base: String, showFolder: String, seasonN: Int, kids: List<DidlEntry>): List<CatalogEpisode> {
        val eps = ArrayList<CatalogEpisode>()
        val seen = HashSet<String>()
        val imgs = images(kids)
        for (k in kids) {
            if (k.folder || k.video.isEmpty() || Identity.isJunkName(k.title)) continue
            val tok = episodeToken(k.title)
            val s: Int
            val e: Int
            val title: String
            if (tok != null) {
                s = tok.first; e = tok.second; title = TitleCleaner.episodeTitle(k.title, e)
            } else if (k.episode >= 0) {
                // The server knows the numbers while the title is the file's own title tag.
                s = if (k.season >= 0) k.season else seasonN
                e = k.episode
                title = k.title.trim().ifEmpty { "Episode $e" }
            } else continue
            val id = Identity.episodeId(showFolder, s, e)
            if (!seen.add(id)) continue
            // The episode's own <name>.jpg at full size; the server's album art is a 160 px copy.
            val thumb = imgs[k.title.lowercase()] ?: k.art
            eps += CatalogEpisode(
                id = id, s = s, e = e, title = title, video = rel(base, k.video), fmt = fmt(k.video),
                thumb = rel(base, thumb), srt = rel(base, k.srt), mt = k.date,
            )
        }
        return eps.sortedWith(compareBy({ it.s }, { it.e }))
    }

    private fun folders(kids: List<DidlEntry>) = kids.filter { it.folder && !Identity.isJunkName(it.title) }.sortedBy { it.title.lowercase() }

    sealed class Root {
        data class Found(val movies: String, val tv: String) : Root()
        object None : Root()
        object Error : Root()
    }

    /** Breadth-first from the server root to the folder holding MOVIES and/or TV; "Browse Folders" first. */
    fun findRoot(http: Http, server: DlnaServer, pageSize: Int): Root {
        val queue = ArrayDeque(listOf("0" to 0))
        var browsed = 0
        while (queue.isNotEmpty() && browsed < 80) {
            val (id, depth) = queue.removeFirst()
            val kids = Dlna.browseAll(http, server, id, pageSize) ?: return Root.Error
            browsed++
            var movies = ""
            var tv = ""
            val firsts = ArrayList<Pair<String, Int>>()
            val rest = ArrayList<Pair<String, Int>>()
            for (k in kids) {
                if (!k.folder) continue
                val t = k.title.uppercase()
                if (t == "MOVIES" && movies.isEmpty()) movies = k.id
                if (t == "TV" && tv.isEmpty()) tv = k.id
                if (t == "BROWSE FOLDERS" || t == "FOLDERS") firsts += k.id to depth + 1 else rest += k.id to depth + 1
            }
            if (movies.isNotEmpty() || tv.isNotEmpty()) return Root.Found(movies, tv)
            if (depth < 4) { queue.addAll(firsts); queue.addAll(rest) }
        }
        return Root.None
    }

    /** Reads the whole library from one server. */
    fun scan(http: Http, server: DlnaServer, pageSize: Int = 200): Result {
        val found = when (val r = findRoot(http, server, pageSize)) {
            is Root.Found -> r
            Root.None -> return Result.None
            Root.Error -> return Result.Error
        }
        val base = server.base
        val movies = ArrayList<CatalogMovie>()
        val seenMovies = HashSet<String>()
        if (found.movies.isNotEmpty()) {
            val genres = Dlna.browseAll(http, server, found.movies, pageSize) ?: return Result.Error
            for (g in folders(genres)) {
                val fs = Dlna.browseAll(http, server, g.id, pageSize) ?: return Result.Error
                for (f in folders(fs)) {
                    val kids = Dlna.browseAll(http, server, f.id, pageSize) ?: return Result.Error
                    val mv = movieFromFolder(base, g.title, f.title, kids) ?: continue
                    if (seenMovies.add(mv.id)) movies += mv
                }
            }
        }
        val shows = ArrayList<CatalogShow>()
        var episodes = 0
        if (found.tv.isNotEmpty()) {
            val series = Dlna.browseAll(http, server, found.tv, pageSize) ?: return Result.Error
            for (sf in folders(series)) {
                val kids = Dlna.browseAll(http, server, sf.id, pageSize) ?: return Result.Error
                val seasons = ArrayList<CatalogSeason>()
                for (f in folders(kids)) {
                    val n = seasonNumber(f.title)
                    if (n < 0) continue
                    val epKids = Dlna.browseAll(http, server, f.id, pageSize) ?: return Result.Error
                    val eps = episodesFromSeason(base, sf.title, n, epKids)
                    if (eps.isNotEmpty()) { seasons += CatalogSeason(n, eps); episodes += eps.size }
                }
                if (seasons.isEmpty()) continue
                val imgs = images(kids)
                val ty = Identity.parseTitleYear(sf.title)
                shows += CatalogShow(
                    id = Identity.showId(sf.title), title = ty.title, year = ty.year,
                    poster = rel(base, pick(imgs, listOf("poster", "folder", "cover"))),
                    fanart = rel(base, pick(imgs, listOf("fanart", "backdrop"))),
                    seasons = seasons.sortedBy { it.n },
                )
            }
        }
        val size = movies.size + episodes
        if (size == 0) return Result.None
        val cat = Catalog(
            src = "dlna", size = size, root = base, server = CatalogServer(server.udn, server.name, server.location),
            movies = movies.sortedBy { it.title.lowercase() }, shows = shows.sortedBy { it.title.lowercase() },
        )
        return Result.Ok(cat.withSignature())
    }

    data class Scanned(val udn: String, val size: Int)

    /**
     * Which scanned server to show: the remembered one stays unless a larger
     * library appears; when it cannot be reached, another replaces it only if
     * larger than what is on screen. "" keeps what is on screen.
     */
    fun chooseServer(results: List<Scanned>, remembered: String, cachedSize: Int): String {
        val best = results.maxByOrNull { it.size } ?: return ""
        results.firstOrNull { it.udn == remembered }?.let { r -> return if (best.size > r.size) best.udn else r.udn }
        if (remembered.isNotEmpty() && best.size <= cachedSize) return ""
        return best.udn
    }
}

/** Episode titles from file names: the show name, the episode token and release junk go. */
object TitleCleaner {
    private val leadTokens = Regex("^((S\\d+\\s*E\\d+|\\d+x\\d+)\\s*-?\\s*)+", RegexOption.IGNORE_CASE)
    private val throughToken = Regex("^.*?(S\\d+\\s*E\\d+|\\d+x\\d+)[. _-]*", RegexOption.IGNORE_CASE)
    private val junk = Regex(
        "^(480p|720p|1080p|2160p|4k|uhd|hdr|hdr10|dv|sdr|web|webrip|web-dl|webdl|bluray|blu-ray|brrip|bdrip|hdtv|dvdrip|dvd|remux|" +
            "x264|x265|h264|h265|hevc|avc|xvid|divx|aac|aac2|ac3|eac3|dd|ddp|dd5|ddp5|dts|atmos|truehd|10bit|8bit|amzn|nf|dsnp|hulu|" +
            "hmax|max|atvp|pcok|roku|repack|proper|internal|limited|remastered|extended|unrated|uncut|multi|dual|dubbed|subbed|complete|-\\w+)$",
        RegexOption.IGNORE_CASE,
    )

    /** "Show - S01E02 - The Title.720p.WEB" -> "The Title". [name] is a file name without its extension. */
    fun episodeTitle(name: String, epNum: Int): String {
        val sep = name.indexOf(" - ")
        if (sep >= 0) return cleanTail(leadTokens.replaceFirst(name.substring(sep + 3), ""), epNum)
        return cleanTail(throughToken.replaceFirst(name, ""), epNum)
    }

    fun cleanTail(raw: String, epNum: Int): String {
        val words = ArrayList<String>()
        for (w in raw.replace('.', ' ').replace('_', ' ').split(' ')) {
            if (w.isEmpty()) continue
            if (junk.matches(w)) break
            words += w
        }
        return words.joinToString(" ").trim().ifEmpty { "Episode $epNum" }
    }
}
