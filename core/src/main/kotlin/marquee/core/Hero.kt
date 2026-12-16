package marquee.core

/** One hero spotlight: [play] is the title Return plays (a show's up-next episode). */
data class Spotlight(
    val category: String,
    val key: String,
    val kind: Kind,
    val id: String,
    val play: String,
    val title: String,
    val year: Int,
    val poster: String,
    val backdrop: String,
)

/**
 * Home's hero carousel: the desktop's hero_spotlight. Up to five spotlights
 * in this order: Continue Watching, Featured, Holiday Pick, Recently Added,
 * From the Vault, then Smart Picks. A title appears once; a movie too much
 * like one already shown waits behind the others.
 * Ported from marquee-roku `components/lib/Hero.brs`.
 */
object Hero {
    const val TARGET = 5

    private class Candidate(
        val key: String, val isShow: Boolean, val item: Title, val n: Norm, val play: String,
        val date: Long, val fam: String, val bk: String, val hol: Int, val year: Int, val dur: Int,
    ) {
        var score = 0.0
        var rank = 0.0
        val profile: HeroProfile by lazy {
            HeroProfile(fam, n.dr, n.c.take(2).filter { it.isNotEmpty() }.toSet(), n.gset)
        }
    }

    private class HeroProfile(val fam: String, val dir: String, val cast: Set<String>, val genres: Set<String>)

    private fun nearDuplicate(a: HeroProfile, b: HeroProfile): Boolean {
        if (a.fam.isNotEmpty() && a.fam == b.fam) return true
        if (a.cast.any { it in b.cast }) return true
        if (a.dir.isNotEmpty() && a.dir == b.dir && a.genres.any { it in b.genres }) return true
        return false
    }

    private fun nearest(vis: Visible, id: String): Set<String> =
        vis.nearest.getOrPut(id) { vis.sim.ranked(id).take(4).toSet() }

    private fun tooSimilar(vis: Visible, cand: Candidate, used: List<Candidate>): Boolean {
        for (chosen in used) {
            if (chosen.isShow != cand.isShow) {
                if (nearDuplicate(chosen.profile, cand.profile)) return true
            } else if (cand.isShow) {
                if (cand.fam.isNotEmpty() && chosen.fam == cand.fam) return true
            } else {
                if (cand.item.id in nearest(vis, chosen.item.id)) return true
                if (chosen.item.id in nearest(vis, cand.item.id)) return true
            }
        }
        return false
    }

    /** The first title not shown yet and not too much like one that is (the first 40 judged). */
    private fun firstAvailable(vis: Visible, list: List<Candidate>, usedKeys: Set<String>, used: List<Candidate>): Candidate? {
        var judged = 0
        for (c in list) {
            if (c.key in usedKeys) continue
            if (!tooSimilar(vis, c, used)) return c
            if (++judged >= 40) break
        }
        return list.firstOrNull { it.key !in usedKeys }
    }

    /** Home's hero, kept with the derived rows: built again only when they were or Continue Watching's first card changed. */
    fun home(state: Rows.State, vis: Visible, ws: Map<String, Watch>, clock: Clock): List<Spotlight> {
        val cw = Rows.continueWatching(vis, ws, clock.now)
        val first = cw.firstOrNull()?.let { "${it.kind}:${it.id}" } ?: ""
        val sig = state.derivedSig + "|" + first
        state.hero?.let { if (state.heroSig == sig) return it }
        val hero = build(vis, ws, clock, state.derived?.taste, cw)
        state.hero = hero
        state.heroSig = sig
        state.heroBuilds++
        return hero
    }

    fun build(vis: Visible, ws: Map<String, Watch>, clock: Clock, taste: Rows.Taste?, cwIn: List<Card>? = null): List<Spotlight> {
        val lib = vis.lib
        val out = ArrayList<Spotlight>()
        val pool = ArrayList<Candidate>()
        for (mv in vis.movies) {
            pool += Candidate(mv.id, false, mv, mv.n, mv.id, mv.mt, mv.fam, mv.bk, mv.hol, mv.year, WatchRules.duration(mv, ws))
        }
        for (sh in vis.shows) {
            val up = maxOf(0, Shows.upNextIndex(lib, sh, ws))
            val firstEp = lib.byId[sh.eps[0]]!!
            pool += Candidate("show:" + sh.id, true, sh, sh.n, sh.eps[up], sh.mt, sh.fam, sh.bk, sh.hol, sh.year, WatchRules.duration(firstEp, ws))
        }
        if (pool.isEmpty()) return out
        val newest = pool.maxOf { it.date }
        for (c in pool) {
            c.score = Rows.heroScore(c.item, c.dur, c.date, newest)
            // A show is judged by its first episode, the item that stands for it.
            val artId = if (c.isShow) (c.item as Show).eps[0] else c.item.id
            val boost = if (taste != null && !WatchRules.watched(ws, artId)) Rows.clampedAffinity(taste, c.item) else 0.0
            c.rank = c.score + boost
        }
        val quality = pool.sortedWith(compareByDescending<Candidate> { Rows.thousandths(it.rank) }.thenBy { it.bk })
        val usedKeys = HashSet<String>()
        val used = ArrayList<Candidate>()
        fun append(c: Candidate, category: String, play: String) {
            out += Spotlight(
                category, c.key, if (c.isShow) Kind.SHOW else Kind.MOVIE, c.item.id, play, c.item.title, c.year,
                when (val it = c.item) { is Movie -> it.poster; is Show -> it.poster; else -> "" },
                when (val it = c.item) { is Movie -> it.backdrop; is Show -> it.backdrop; else -> "" },
            )
            usedKeys += c.key
            used += c
        }

        val cw = cwIn ?: Rows.continueWatching(vis, ws, clock.now)
        cw.firstOrNull()?.let { card ->
            val key = if (card.kind == CardKind.EPISODE) "show:" + lib.episode(card.id)?.showId else card.id
            pool.firstOrNull { it.key == key }?.let { append(it, "Continue Watching", card.id) }
        }
        firstAvailable(vis, quality, usedKeys, used)?.let { append(it, "Featured", it.play) }
        firstAvailable(vis, quality.filter { it.hol > 0 && it.key !in usedKeys }, usedKeys, used)?.let { append(it, "Holiday Pick", it.play) }
        val recent = pool.filter { it.key !in usedKeys }.sortedWith(
            compareByDescending<Candidate> { it.date }.thenByDescending { Rows.thousandths(it.score) }.thenBy { it.bk },
        )
        firstAvailable(vis, recent, usedKeys, used)?.let { append(it, "Recently Added", it.play) }
        firstAvailable(vis, quality.filter { it.year in 1..1999 && it.key !in usedKeys }, usedKeys, used)?.let { append(it, "From the Vault", it.play) }
        while (out.size < TARGET) {
            val c = firstAvailable(vis, quality, usedKeys, used) ?: break
            append(c, "Smart Pick", c.play)
        }
        return out
    }
}
