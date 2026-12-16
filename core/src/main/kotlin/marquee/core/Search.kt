package marquee.core

import kotlin.math.abs

/**
 * Search: the desktop's SearchSession scoring over movie titles (and file
 * names), show names and episode titles. A one-character query matches title
 * prefixes only; the fuzzy pass (one edit) runs only when the exact pass found
 * nothing. Ported from marquee-roku `components/lib/Search.brs`.
 */
object Search {
    data class Results(val movies: List<String>, val shows: List<String>, val episodes: List<String>) {
        val isEmpty get() = movies.isEmpty() && shows.isEmpty() && episodes.isEmpty()
    }

    fun editDistanceOne(a: String, b: String): Boolean {
        if (a == b) return false
        if (a.length < 4 || b.length < 4) return false
        if (abs(a.length - b.length) > 1) return false
        if (a.length == b.length) return a.indices.count { a[it] != b[it] } == 1
        val (shorter, longer) = if (a.length > b.length) b to a else a to b
        var si = 0
        var li = 0
        var edits = 0
        while (si < shorter.length && li < longer.length) {
            if (shorter[si] == longer[li]) { si++; li++ } else { if (++edits > 1) return false; li++ }
        }
        return true
    }

    private fun tokenMatches(q: String, token: String, prefix: Boolean, fuzzy: Boolean): Boolean {
        if (if (prefix) token.startsWith(q) else token.contains(q)) return true
        return fuzzy && editDistanceOne(q, token)
    }

    private fun inOrder(qTokens: List<String>, tokens: List<String>, prefix: Boolean, fuzzy: Boolean): Boolean {
        if (qTokens.isEmpty()) return false
        var ti = 0
        for (q in qTokens) {
            var found = false
            while (ti < tokens.size) {
                if (tokenMatches(q, tokens[ti++], prefix, fuzzy)) { found = true; break }
            }
            if (!found) return false
        }
        return true
    }

    private fun score(q: String, qTokens: List<String>, text: String, tokens: List<String>, fam: String, base: Int, substring: Boolean, fuzzy: Boolean): Int {
        if (q.isEmpty()) return 0
        val compactQ = qTokens.joinToString("")
        if (text == q) return base + 120
        if (tokens.joinToString("") == compactQ) return base + 120
        if (fam.isNotEmpty()) {
            val cf = Text.tokens(Text.norm(fam)).joinToString("")
            if (cf == compactQ) return base + 105
            if (cf.contains(compactQ)) return base + 92
        }
        if (qTokens.size > 1 && inOrder(qTokens, tokens, true, false)) return base + 88
        if (tokens.any { it.startsWith(q) }) return base + 72
        if (fuzzy && qTokens.size > 1 && inOrder(qTokens, tokens, true, true)) return base + 44
        if (fuzzy && qTokens.size == 1 && q.length >= 4 && tokens.any { editDistanceOne(q, it) }) return base + 36
        if (substring) {
            if (text.startsWith(q) || text.contains(" $q")) return base + 58
            if (q.length >= 2 && text.contains(q)) return base + 24
            if (qTokens.size > 1 && inOrder(qTokens, tokens, false, false)) return base + 18
        }
        return 0
    }

    private class Hit(val score: Int, val type: Int)

    private fun match(q: String, qTokens: List<String>, title: String, fam: String, fileName: String, titleOnly: Boolean, fuzzy: Boolean): Hit? {
        val nt = Text.norm(title)
        val s = score(q, qTokens, nt, Text.tokens(nt), if (titleOnly) "" else fam, 900, !titleOnly, !titleOnly && fuzzy)
        if (s > 0) return Hit(s, 0)
        if (titleOnly || fileName.isEmpty()) return null
        val nf = Text.norm(fileName)
        val s2 = score(q, qTokens, nf, Text.tokens(nf), fam, 320, true, fuzzy)
        return if (s2 > 0) Hit(s2, 1) else null
    }

    private class Ranked(val id: String, val hit: Hit, val bk: String)

    private fun ids(list: List<Ranked>) =
        list.sortedWith(compareByDescending<Ranked> { it.hit.score }.thenBy { it.hit.type }.thenBy { it.bk }).map { it.id }

    private fun pass(vis: Visible, q: String, qTokens: List<String>, titleOnly: Boolean, fuzzy: Boolean): Results {
        val movies = vis.movies.mapNotNull { mv -> match(q, qTokens, mv.title, mv.fam, mv.file, titleOnly, fuzzy)?.let { Ranked(mv.id, it, mv.bk) } }
        val shows = ArrayList<Ranked>()
        val episodes = ArrayList<Ranked>()
        for (sh in vis.shows) {
            match(q, qTokens, sh.title, sh.fam, "", titleOnly, fuzzy)?.let { shows += Ranked(sh.id, it, sh.bk) }
            for (epId in sh.eps) {
                val ep = vis.lib.episode(epId) ?: continue
                if (ep.title.startsWith("Episode ")) continue
                match(q, qTokens, ep.title, "", "", titleOnly, fuzzy)?.let {
                    episodes += Ranked(ep.id, it, sh.bk + '\u0001' + Text.pad(ep.s.toLong(), 4) + Text.pad(ep.e.toLong(), 5))
                }
            }
        }
        return Results(ids(movies), ids(shows), ids(episodes))
    }

    /** Movies, shows and episodes in result order, over what the profile may see. */
    fun run(vis: Visible, query: String): Results {
        val q = Text.norm(query.trim())
        if (q.isEmpty()) return Results(emptyList(), emptyList(), emptyList())
        val qTokens = Text.tokens(q)
        val titleOnly = q.length == 1
        val res = pass(vis, q, qTokens, titleOnly, false)
        return if (res.isEmpty) pass(vis, q, qTokens, titleOnly, true) else res
    }
}
