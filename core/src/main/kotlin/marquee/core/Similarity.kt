package marquee.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * More Like This, Because You Watched and the hero's near-duplicate test:
 * the desktop's SimilarityIndex over one library's movies.
 * Ported from marquee-roku `components/lib/Similar.brs`.
 */
class Similarity private constructor(
    private val profiles: List<Profile>,
    private val byId: Map<String, Profile>,
    private val weights: Map<String, Double>,
) {
    private val ranked = HashMap<String, List<String>>()

    private class Profile(
        val id: String, val year: Int, val mt: Long, val fam: String, val bk: String,
        val dir: String, val hasDir: Boolean, val genres: List<String>, val gset: Set<String>,
        val castRank: Map<String, Int>, val castNames: Set<String>, val tokens: Set<String>,
        val va: Double?, val decade: Int, val hol: Int,
    )

    private class Scored(val id: String, val sc: Double, val pr: Double, val mt: Long, val yd: Int, val bk: String)

    companion object {
        private val stopWords = setOf(
            "about", "after", "again", "against", "along", "also", "and", "are", "away", "because", "been", "but",
            "can", "for", "from", "has", "have", "her", "his", "into", "its", "new", "not", "off", "one", "out",
            "over", "she", "the", "their", "them", "then", "they", "this", "through", "two", "who", "will", "with", "when",
        )

        fun build(movies: List<Movie>): Similarity {
            val df = HashMap<String, Int>()
            val profiles = ArrayList<Profile>()
            for (mv in movies) {
                val genres = mv.n.g.sorted()
                genres.forEach { df[it] = (df[it] ?: 0) + 1 }
                val f = mv.facts
                val castRank = LinkedHashMap<String, Int>()
                val castNames = HashSet<String>()
                val tokens = LinkedHashSet<String>()
                var hasDir = false
                var va: Double? = null
                if (f != null) {
                    hasDir = f.director.isNotEmpty()
                    mv.n.c.forEachIndexed { rank, nn ->
                        castNames += nn
                        if (nn.isNotEmpty() && nn !in castRank) castRank[nn] = rank
                    }
                    if (f.overview.isNotEmpty()) {
                        for (w in Text.tokens(Text.norm(f.overview))) if (w.length >= 3 && w !in stopWords) tokens += w
                    }
                    if (f.rating >= 0) va = f.rating
                }
                profiles += Profile(
                    mv.id, mv.year, mv.mt, mv.fam, mv.bk, if (hasDir) mv.n.dr else "", hasDir, genres, mv.n.gset,
                    castRank, castNames, tokens, va, if (mv.year > 0) (mv.year / 10) * 10 else -1, mv.hol,
                )
            }
            val total = maxOf(1, profiles.size)
            val weights = df.mapValues { (_, n) -> minOf(96.0, 18 + ln((total + 1).toDouble() / (n + 1)) * 72) }
            return Similarity(profiles, profiles.associateBy { it.id }, weights)
        }

        private fun prior(va: Double?) = (va ?: 0.0) * 8

        private fun olderGenreWeight(g: String): Int = when (g) {
            "science fiction", "sci fi", "fantasy", "animation", "family", "horror", "mystery" -> 70
            "adventure", "comedy", "thriller", "crime", "music", "musical" -> 46
            "action", "drama" -> 28
            else -> 36
        }

        private val indexOrder = Comparator<Scored> { a, b ->
            when {
                a.sc != b.sc -> b.sc.compareTo(a.sc)
                a.pr != b.pr -> b.pr.compareTo(a.pr)
                a.mt != b.mt -> b.mt.compareTo(a.mt)
                a.yd != b.yd -> a.yd.compareTo(b.yd)
                else -> a.id.compareTo(b.id)
            }
        }
        private val olderOrder = Comparator<Scored> { a, b ->
            if (a.sc != b.sc) b.sc.compareTo(a.sc) else a.bk.compareTo(b.bk)
        }

        /** More Like This for a show: shared franchise first, then shared genres; browse order on a tie. */
        fun similarShows(shows: List<Show>, source: Show, limit: Int): List<String> {
            if (limit <= 0) return emptyList()
            val sg = source.n.gset
            return shows.asSequence().filter { it.id != source.id }.mapNotNull { sh ->
                var sc = 0
                if (source.fam.isNotEmpty() && source.fam == sh.fam) sc += 1000
                for (g in sh.n.g) if (g in sg) sc += olderGenreWeight(g)
                if (sc > 0) Scored(sh.id, sc.toDouble(), 0.0, 0, 0, sh.bk) else null
            }.sortedWith(olderOrder).take(limit).map { it.id }.toList()
        }
    }

    private fun indexScore(s: Profile, c: Profile): Double {
        var base = 0.0
        if (s.fam.isNotEmpty() && s.fam == c.fam) {
            base += 260
            if (s.year > 0 && c.year > 0) {
                val bonus = 55 - abs(c.year - s.year) * 2.5
                if (bonus > 0) base += bonus
            }
        }
        if (s.dir.isNotEmpty() && s.dir == c.dir) base += 150
        var cast = 0.0
        for ((name, a) in s.castRank) {
            val b = c.castRank[name] ?: continue
            val best = minOf(a, b)
            val worst = maxOf(a, b)
            cast += maxOf(18.0, (135 - best * 22 - worst * 8).toDouble())
        }
        base += minOf(cast, 240.0)
        for (g in s.genres) if (g in c.gset) base += weights[g] ?: 24.0
        if (s.tokens.isNotEmpty() && c.tokens.isNotEmpty()) {
            val (small, large) = if (c.tokens.size < s.tokens.size) c.tokens to s.tokens else s.tokens to c.tokens
            val shared = small.count { it in large }
            if (shared > 0) base += (shared / sqrt((s.tokens.size * c.tokens.size).toDouble())) * 90
        }
        if (base <= 0) return 0.0
        var score = base
        if (s.va != null && c.va != null) {
            val v = 22 - abs(s.va - c.va) * 3
            if (v > 0) score += v
        }
        return score + prior(c.va)
    }

    private fun olderScore(s: Profile, c: Profile, sourceIsHoliday: Boolean): Int {
        var score = 0
        if (s.fam.isNotEmpty() && s.fam == c.fam) {
            score += 1000
            if (s.year > 0 && c.year > 0) {
                val b = 80 - abs(c.year - s.year) * 4
                if (b > 0) score += b
            }
        }
        for (g in s.genres) if (g in c.gset) score += olderGenreWeight(g)
        if (s.hasDir && c.hasDir && s.dir == c.dir) score += 160
        score += minOf(160, s.castNames.count { it in c.castNames } * 32)
        if (s.decade >= 0 && s.decade == c.decade) score += 20
        if (sourceIsHoliday && c.hol > 0) score += 120
        return score
    }

    private fun yearDistance(year: Int, source: Int) = if (year <= 0 || source <= 0) 99999 else abs(year - source)

    /** The movies most like [sourceId], best first, at most twelve. Kept per source. */
    fun ranked(sourceId: String): List<String> {
        ranked[sourceId]?.let { return it }
        val s = byId[sourceId] ?: return emptyList()
        if (profiles.size < 2) return emptyList()
        val out = profiles.asSequence().filter { it.id != s.id }.mapNotNull { c ->
            val sc = indexScore(s, c)
            if (sc > 0) Scored(c.id, sc, prior(c.va), c.mt, yearDistance(c.year, s.year), c.bk) else null
        }.sortedWith(indexOrder).take(12).map { it.id }.toList()
        ranked[sourceId] = out
        return out
    }

    /** The index's twelve first, then the older rule's ranking of the rest; at most [limit]; never the source. */
    fun similarIds(sourceId: String, limit: Int): List<String> {
        val s = byId[sourceId] ?: return emptyList()
        if (limit <= 0) return emptyList()
        val out = ArrayList<String>()
        val seen = hashSetOf(sourceId)
        for (id in ranked(sourceId)) {
            if (seen.add(id)) {
                out += id
                if (out.size == limit) return out
            }
        }
        val rest = profiles.asSequence().filter { it.id != s.id && it.id !in seen }.mapNotNull { c ->
            val sc = olderScore(s, c, s.hol > 0)
            if (sc > 0) Scored(c.id, sc.toDouble(), 0.0, 0, 0, c.bk) else null
        }.sortedWith(olderOrder).take(limit - out.size).map { it.id }
        out += rest
        return out
    }
}
