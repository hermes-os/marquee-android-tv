package marquee.core

/**
 * Watch progress: the desktop player's rules for what a position means.
 *  - Watched at nine tenths, or inside the last five minutes of a title
 *    longer than five minutes.
 *  - A resume point only from 120 s in, and never for a title under five
 *    minutes. A position that is neither writes nothing, so a stop before
 *    120 s keeps an older point. No expiry.
 * Ported from marquee-roku `components/lib/Watch.brs` (the registry's compact
 * form is not needed: the TV keeps watch state in SQLite).
 */
object WatchRules {
    const val CREDITS_S = 300
    const val MIN_RESUME_S = 120
    const val MIN_RESUMABLE_LENGTH_S = 300

    fun watchedToTheEnd(p: Int, d: Int): Boolean {
        if (d <= 0) return false
        if (p.toLong() * 10 >= d.toLong() * 9) return true
        return d > CREDITS_S && d - p <= CREDITS_S
    }

    fun isResumePoint(p: Int, d: Int): Boolean {
        val shortTitle = d in 1 until MIN_RESUMABLE_LENGTH_S
        return p >= MIN_RESUME_S && !shortTitle
    }

    /** Records a position the player reported. Returns the new record, or null when nothing changes. */
    fun record(ws: WatchState, id: String, p: Int, d: Int, now: Long): Watch? {
        if (id.isEmpty() || p <= 0) return null
        val completed = watchedToTheEnd(p, d)
        val nearlyAll = d > 0 && p.toLong() * 10 >= d.toLong() * 9
        if (!isResumePoint(p, d) && !(completed && nearlyAll)) return null
        val rec = if (completed) Watch(0, d, true, now) else Watch(p, d, false, now)
        ws[id] = rec
        return rec
    }

    /** The film played to its end. */
    fun finished(ws: WatchState, id: String, d: Int, now: Long): Watch = Watch(0, d, true, now).also { ws[id] = it }

    fun markWatched(ws: WatchState, id: String, now: Long): Watch = Watch(0, ws[id]?.d ?: 0, true, now).also { ws[id] = it }

    /**
     * Not watched and no resume point, kept as a record with the time it was
     * cleared: a server's older watched mark must not bring it back, and the
     * server learns of it with the next push. Rows read it as untouched.
     */
    fun markUnwatched(ws: WatchState, id: String, now: Long): Watch = Watch(0, ws[id]?.d ?: 0, false, now).also { ws[id] = it }

    /** Play from the beginning: the resume point goes back to the start. */
    fun restart(ws: WatchState, id: String, now: Long): Watch? {
        val v = ws[id] ?: return null
        if (v.w || v.p == 0) return null
        return v.copy(p = 0, t = now).also { ws[id] = it }
    }

    fun watched(ws: Map<String, Watch>, id: String) = ws[id]?.w == true
    fun hasProgress(ws: Map<String, Watch>, id: String) = ws[id]?.let { !it.w && it.p > 0 } == true
    fun hasState(ws: Map<String, Watch>, id: String) = ws[id]?.let { it.w || it.p > 0 } == true
    fun last(ws: Map<String, Watch>, id: String): Long = ws[id]?.t ?: 0
    fun resumeAt(ws: Map<String, Watch>, id: String): Int = if (hasProgress(ws, id)) ws[id]!!.p else 0

    fun progressPct(ws: Map<String, Watch>, id: String): Int {
        val v = ws[id] ?: return 0
        if (v.w) return 100
        if (v.d <= 0 || v.p <= 0) return 0
        return minOf(100, (100L * v.p / v.d).toInt())
    }

    /**
     * The file's length when the player learned it, else the length the
     * server measured, else the runtime it reports; 0 unknown.
     */
    fun runtime(item: Title, ws: Map<String, Watch>): Int {
        ws[item.id]?.d?.takeIf { it > 0 }?.let { return it }
        val len = when (item) { is Movie -> item.len; is Episode -> item.len; else -> 0 }
        if (len > 0) return len
        val facts = when (item) { is Movie -> item.facts; is Show -> item.facts; else -> null }
        return (facts?.runtime ?: 0) * 60
    }

    /** The length the player recorded; 0 unknown. */
    fun duration(item: Title, ws: Map<String, Watch>): Int = ws[item.id]?.d?.takeIf { it > 0 } ?: 0

    /**
     * Takes what [incoming] has that is newer than the local record (by when
     * it was played; a tie keeps the local one). Returns the ids that changed.
     */
    fun merge(ws: WatchState, incoming: Map<String, Watch>): List<String> {
        val changed = ArrayList<String>()
        for ((id, v) in incoming) {
            val cur = ws[id]
            if (cur == null || v.t > cur.t) {
                val d = if (v.d <= 0 && cur != null) cur.d else v.d
                ws[id] = Watch(if (v.w) 0 else v.p, d, v.w, v.t)
                changed += id
            }
        }
        return changed
    }
}
