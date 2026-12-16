package marquee.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs

/**
 * Interactive films: Black Mirror: Bandersnatch played the way Netflix runs
 * it, from a story map (`bandersnatch.json`, built from the MIT-licensed
 * BandersnatchInteractive map). The film is one all-segments master; the map
 * says where each segment sits in it, which moments each holds (choice
 * points, state impressions, the credits' exit) and which segment comes next.
 * Ported from marquee-roku `components/lib/Story.brs`.
 */
class StoryMap private constructor(
    val title: String,
    val initial: String,
    val runtime: Int,
    val matchTitles: List<String>,
    val matchYear: Int,
    val matchDuration: Double,
    val matchTolerance: Double,
    val segs: Map<String, Seg>,
    val moments: Map<String, List<Moment>>,
    val groups: Map<String, List<GroupEntry>>,
    val pre: Map<String, JsonElement>,
    val vars: List<Pair<String, Any>>,
) {
    class Seg(val s: Int, val e: Int, val n: String, val credits: Boolean)

    class Choice(val label: String, val seg: String?, val group: String?, val set: Map<String, Any>?)

    /** k: 'c' choice point, 'a' action, 'i' state impression. Times are ms on the master. */
    class Moment(
        val k: Char, val s: Int, val e: Int, val id: String, val show: Int, val hide: Int, val d: Int,
        val ch: List<Choice>, val now: Boolean, val set: Map<String, Any>?, val whenCond: JsonElement?,
        val action: String, val code: String?, val ok: Int, val fail: Int,
    )

    sealed class GroupEntry {
        class Segment(val seg: String, val whenPre: String?) : GroupEntry()
        class Group(val group: String, val whenPre: String?) : GroupEntry()
    }

    companion object {
        fun parse(text: String): StoryMap? = runCatching { parse(Json.parseToJsonElement(text).jsonObject) }.getOrNull()

        private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.int(): Int = (this as? JsonPrimitive)?.intOrNull ?: (this as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0

        private fun value(p: JsonElement): Any {
            val prim = p.jsonPrimitive
            return prim.booleanOrNull?.takeIf { !prim.isString } ?: prim.content
        }

        private fun sets(o: JsonElement?): Map<String, Any>? = (o as? JsonObject)?.mapValues { value(it.value) }

        private fun parse(root: JsonObject): StoryMap {
            val match = root["match"]!!.jsonObject
            val segs = root["segs"]!!.jsonObject.mapValues { (_, v) ->
                val o = v.jsonObject
                Seg(o["s"].int(), o["e"].int(), o["n"].str() ?: "", o["cr"].int() == 1)
            }
            val moments = root["moments"]!!.jsonObject.mapValues { (_, list) ->
                list.jsonArray.map { m ->
                    val o = m.jsonObject
                    Moment(
                        k = (o["k"].str() ?: "i")[0], s = o["s"].int(), e = o["e"].int(), id = o["id"].str() ?: "",
                        show = o["show"].int(), hide = o["hide"].int(), d = o["d"].int(),
                        ch = (o["ch"] as? JsonArray)?.map { c ->
                            val co = c.jsonObject
                            Choice(co["l"].str() ?: "", co["seg"].str(), co["g"].str(), sets(co["set"]))
                        } ?: emptyList(),
                        now = (o["now"] as? JsonPrimitive)?.booleanOrNull == true, set = sets(o["set"]),
                        whenCond = o["when"]?.takeIf { it !is JsonNull }, action = o["a"].str() ?: "",
                        code = o["code"].str(), ok = o["ok"].int(), fail = o["fail"].int(),
                    )
                }
            }
            val groups = root["groups"]!!.jsonObject.mapValues { (_, list) ->
                list.jsonArray.map { e ->
                    e.str()?.let { GroupEntry.Segment(it, it) } ?: run {
                        val o = e.jsonObject
                        val w = o["when"].str()
                        o["g"].str()?.let { GroupEntry.Group(it, w) } ?: GroupEntry.Segment(o["seg"].str()!!, w)
                    }
                }
            }
            return StoryMap(
                title = root["title"].str() ?: "", initial = root["initial"].str()!!, runtime = root["runtime"].int(),
                matchTitles = match["titles"]!!.jsonArray.map { it.str()!! }, matchYear = match["year"].int(),
                matchDuration = match["duration"]!!.jsonPrimitive.content.toDouble(),
                matchTolerance = match["tolerance"]!!.jsonPrimitive.content.toDouble(),
                segs = segs, moments = moments, groups = groups, pre = root["pre"]!!.jsonObject,
                vars = root["vars"]!!.jsonArray.map { p -> p.jsonArray[0].str()!! to value(p.jsonArray[1]) },
            )
        }

        /** Whether a library title may be a story film, before any map is read. */
        fun candidateTitle(title: String): Boolean = Text.norm(title).contains("bandersnatch")

        /** The map the app ships (core's resources: `marquee/bandersnatch.json`). */
        val bandersnatch: StoryMap? by lazy {
            StoryMap::class.java.getResourceAsStream("/marquee/bandersnatch.json")?.use { parse(it.readBytes().toString(Charsets.UTF_8)) }
        }

        /** The story map a library title plays from, or null for every ordinary film. */
        fun forTitle(title: String, year: Int): StoryMap? =
            if (!candidateTitle(title)) null else bandersnatch?.takeIf { it.matches(title, year) }
    }

    fun momentsOf(seg: String): List<Moment> = moments[seg] ?: emptyList()

    /** The film by its library title and year (the file's length decides at play time). */
    fun matches(title: String, year: Int): Boolean = year == matchYear && Text.norm(title) in matchTitles

    /** The file is the all-segments master: its length within the tolerance. */
    fun isMaster(durationSecs: Double): Boolean = durationSecs > 0 && abs(durationSecs - matchDuration) <= matchTolerance
}

/** The story state: the segment playing, Netflix's p_* variables, and the open choice point. */
class StoryState(var seg: String, val vars: MutableMap<String, Any>) {
    /** How far into the master the moments are processed, ms. */
    var at = 0
    /** The open choice point (index into the segment's moments) or -1. */
    var choice = -1
    /** The choice that will be taken: the default until a pick. */
    var pick = -1
    var picked = false
    /** Seconds of the story watched this time through. */
    var played = 0.0
}

object Story {
    const val SEEK_PAD_MS = 20
    const val LEAD_MS = 120

    sealed class Event {
        data class ChoiceOpen(val index: Int) : Event()
        data class ChoiceEnd(val index: Int) : Event()
        data class Action(val action: String) : Event()
    }

    class Advance(val seg: String, val from: Int, val to: Int) {
        val jump get() = to != from
    }

    fun new(map: StoryMap): StoryState = StoryState("", map.vars.associate { it }.toMutableMap()).also { enter(map, it, map.initial) }

    fun enter(map: StoryMap, st: StoryState, seg: String) {
        st.seg = seg
        st.at = map.segs[seg]!!.s - 1
        st.choice = -1
        st.pick = -1
        st.picked = false
    }

    fun openChoice(map: StoryMap, st: StoryState): StoryMap.Moment? =
        if (st.choice < 0) null else map.momentsOf(st.seg)[st.choice]

    /** Plays the segment up to [msIn]: the moments that start on the way start; a choice point ending before its segment closes. */
    fun tick(map: StoryMap, st: StoryState, msIn: Int): List<Event> {
        val events = ArrayList<Event>()
        val seg = map.segs[st.seg]!!
        val ms = if (msIn >= seg.e) seg.e - 1 else msIn
        if (ms <= st.at) return events
        val list = map.momentsOf(st.seg)
        for (i in list.indices) {
            val mo = list[i]
            if (mo.s > st.at && mo.s <= ms) {
                if (mo.whenCond == null || eval(map, st.vars, mo.whenCond)) {
                    mo.set?.let { st.vars.putAll(it) }
                    if (mo.k == 'c') {
                        st.choice = i
                        st.pick = mo.d
                        st.picked = false
                        events += Event.ChoiceOpen(i)
                    } else if (mo.k == 'a') {
                        events += Event.Action(mo.action)
                    }
                }
            }
            if (mo.k == 'c' && st.choice == i && mo.e < seg.e && mo.e > st.at && mo.e <= ms) {
                st.choice = -1
                st.pick = -1
                st.picked = false
                events += Event.ChoiceEnd(i)
            }
        }
        st.at = ms
        return events
    }

    enum class PickTiming { NONE, NOW, LATER }

    /** The viewer picks choice [index]: NOW on an ending's screen, LATER (at the segment's end) otherwise. */
    fun pick(map: StoryMap, st: StoryState, index: Int): PickTiming {
        val mo = openChoice(map, st) ?: return PickTiming.NONE
        if (index < 0 || index >= mo.ch.size) return PickTiming.NONE
        st.pick = index
        st.picked = true
        return if (mo.now) PickTiming.NOW else PickTiming.LATER
    }

    class Countdown(val visible: Boolean, val left: Double, val secs: Int)

    /** The choices show from the choice point's display time to its hide time, with a countdown over it. */
    fun countdown(mo: StoryMap.Moment, ms: Int): Countdown {
        if (ms < mo.show || ms >= mo.hide) return Countdown(false, 0.0, 0)
        val remaining = mo.hide - ms
        val secs = (remaining + 999) / 1000
        return Countdown(true, remaining.toDouble() / (mo.hide - mo.show), secs)
    }

    /** The success choice for the right digits, else the fail choice. */
    fun codeChoice(mo: StoryMap.Moment, digits: String): Int = if (digits == mo.code) mo.ok else mo.fail

    /** The segment after the current one ("" at the film's end). Sets the picked choice's state. */
    fun next(map: StoryMap, st: StoryState): String {
        var nxt = ""
        val mo = openChoice(map, st)
        if (mo != null && st.pick >= 0) {
            val c = mo.ch[st.pick]
            nxt = c.seg ?: c.group?.let { group(map, st.vars, it) } ?: ""
            c.set?.let { st.vars.putAll(it) }
        }
        if (nxt.isEmpty() && map.groups.containsKey(st.seg)) nxt = group(map, st.vars, st.seg)
        if (nxt.isEmpty()) nxt = map.segs[st.seg]!!.n
        if (nxt.isNotEmpty() && map.segs[nxt] == null) nxt = ""
        return nxt
    }

    /** Moves on to the next segment; null at the film's end. */
    fun advance(map: StoryMap, st: StoryState): Advance? {
        val from = map.segs[st.seg]!!.e
        val nxt = next(map, st)
        if (nxt.isEmpty()) return null
        enter(map, st, nxt)
        return Advance(nxt, from, map.segs[nxt]!!.s)
    }

    /** The first entry of a segment group whose precondition holds; "" when none does. */
    fun group(map: StoryMap, vars: Map<String, Any>, name: String): String {
        for (v in map.groups[name] ?: return "") {
            when (v) {
                is StoryMap.GroupEntry.Segment -> if (v.whenPre == null || check(map, vars, v.whenPre)) return v.seg
                is StoryMap.GroupEntry.Group -> if (v.whenPre == null || check(map, vars, v.whenPre)) return group(map, vars, v.group)
            }
        }
        return ""
    }

    /** A named precondition; one the map does not name holds. */
    fun check(map: StoryMap, vars: Map<String, Any>, id: String): Boolean {
        val cond = map.pre[id] ?: return true
        return eval(map, vars, cond)
    }

    fun eval(map: StoryMap, vars: Map<String, Any>, cond: JsonElement): Boolean = truth(value(map, vars, cond))

    /** Netflix's condition form: persistentState, not, and, or, eql, or a literal. */
    private fun value(map: StoryMap, vars: Map<String, Any>, cond: JsonElement): Any? {
        if (cond !is JsonArray) {
            val p = cond as? JsonPrimitive ?: return null
            return if (p.isString) p.content else p.booleanOrNull ?: p.content.toDoubleOrNull()
        }
        return when ((cond[0] as? JsonPrimitive)?.content) {
            "persistentState" -> vars[(cond[1] as JsonPrimitive).content]
            "not" -> !eval(map, vars, cond[1])
            "and" -> (1 until cond.size).all { eval(map, vars, cond[it]) }
            "or" -> (1 until cond.size).any { eval(map, vars, cond[it]) }
            "eql" -> same(value(map, vars, cond[1]), value(map, vars, cond[2]))
            // The reference player lets a form it does not know pass.
            else -> true
        }
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Boolean && b is Boolean -> a == b
        a is String && b is String -> a == b
        else -> false
    }

    private fun truth(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is String -> v.isNotEmpty()
        is Number -> v.toDouble() != 0.0
        else -> true
    }

    class Range(val lo: Int, val hi: Int)

    /** Back to the segment's start; on to the next moment not yet reached; not on at all while a choice counts down unanswered. */
    fun seekRange(map: StoryMap, st: StoryState): Range {
        val seg = map.segs[st.seg]!!
        var hi = seg.e - 1000
        for (mo in map.momentsOf(st.seg)) if (mo.s > st.at && mo.s < hi) hi = mo.s
        val mo = openChoice(map, st)
        if (mo != null && !st.picked && st.at < mo.hide && st.at < hi) hi = st.at
        if (hi < seg.s) hi = seg.s
        return Range(seg.s, hi)
    }

    /** The player sought back to [ms]: an open choice point that starts after it closes. */
    fun seek(map: StoryMap, st: StoryState, ms: Int): List<Event> {
        val events = ArrayList<Event>()
        if (ms > st.at) return events
        val mo = openChoice(map, st)
        if (mo != null && mo.s > ms) {
            events += Event.ChoiceEnd(st.choice)
            st.choice = -1
            st.pick = -1
            st.picked = false
        }
        st.at = ms - 1
        return events
    }

    fun boundaryDue(map: StoryMap, st: StoryState, ms: Int) = map.segs[st.seg]!!.e - ms <= LEAD_MS

    /** Ms from a report at [ms] until the move is due; -1 when more than 1.5 s away or already due. */
    fun timerMs(map: StoryMap, st: StoryState, ms: Int): Int {
        val remaining = map.segs[st.seg]!!.e - ms - LEAD_MS
        return if (remaining <= 0 || remaining > 1500) -1 else remaining
    }

    // ---------- leaving and coming back ----------

    /** "1|" item "|" segment "|" position ms (base 36) "|" played s (base 36) "|" one char per variable. */
    fun encode(map: StoryMap, st: StoryState, itemId: String, posMs: Int): String {
        val chars = StringBuilder()
        for ((name, def) in map.vars) {
            val v = st.vars[name]
            chars.append(
                when {
                    v is Boolean -> if (v) '1' else '0'
                    v is String && v.length == 1 -> v[0]
                    def is Boolean -> if (def) '1' else '0'
                    else -> def.toString().firstOrNull() ?: '0'
                },
            )
        }
        return "1|$itemId|${st.seg}|${posMs.coerceAtLeast(0).toString(36)}|${st.played.toInt().toString(36)}|$chars"
    }

    class Saved(val story: StoryState, val posMs: Int)

    /** The saved story of [itemId], or null (none, another film's, or a map that changed under it). */
    fun decode(map: StoryMap, text: String?, itemId: String): Saved? {
        if (text.isNullOrEmpty()) return null
        val parts = text.split('|')
        if (parts.size != 6 || parts[0] != "1" || parts[1] != itemId) return null
        if (map.segs[parts[2]] == null) return null
        val chars = parts[5]
        if (chars.length != map.vars.size) return null
        val vars = HashMap<String, Any>()
        map.vars.forEachIndexed { i, (name, def) -> vars[name] = if (def is Boolean) chars[i] == '1' else chars[i].toString() }
        val st = StoryState("", vars)
        st.played = (parts[4].toIntOrNull(36) ?: return null).toDouble()
        enter(map, st, parts[2])
        return Saved(st, parts[3].toIntOrNull(36) ?: return null)
    }

    /** Where a saved story starts again: where it was left, or from the start of the choice point it was left in. */
    fun resumeMs(map: StoryMap, st: StoryState, posMs: Int): Int {
        val seg = map.segs[st.seg]!!
        var p = if (posMs < seg.s || posMs >= seg.e) seg.s else posMs
        for (mo in map.momentsOf(st.seg)) if (mo.k == 'c' && mo.s <= p && p < mo.e) p = mo.s
        st.at = p - 1
        return p
    }

    /** The time watched this time through, held under the nominal length until an ending's credits. */
    fun progressSecs(map: StoryMap, st: StoryState): Int = st.played.toInt().coerceIn(0, maxOf(0, map.runtime - 60))

    // ---------- a whole path, for the tests ----------

    class Path(val path: List<String>, val end: String, val seen: List<String>)

    /** Plays the story the way the player does, taking [picks] (choice point id, label or code) in order. */
    fun playPath(map: StoryMap, picks: List<Pair<String, String>>, limit: Int): Path {
        val st = new(map)
        val path = arrayListOf(st.seg)
        val seen = ArrayList<String>()
        val queue = ArrayDeque(picks)
        while (path.size <= limit) {
            val seg = map.segs[st.seg]!!
            val list = map.momentsOf(st.seg)
            var jumpNow = false
            for (mo in list) {
                for (ev in tick(map, st, mo.s)) {
                    if (ev is Event.Action) return Path(path, ev.action, seen)
                    if (ev is Event.ChoiceOpen) {
                        val open = list[ev.index]
                        seen += open.id
                        val want = queue.firstOrNull()
                        if (want != null && want.first == open.id) {
                            val idx = if (open.code != null) codeChoice(open, want.second) else open.ch.indexOfFirst { it.label == want.second }
                            if (idx >= 0) {
                                queue.removeFirst()
                                jumpNow = pick(map, st, idx) == PickTiming.NOW
                            }
                        }
                    }
                }
                if (jumpNow) break
            }
            if (!jumpNow) tick(map, st, seg.e - 1)
            val adv = advance(map, st) ?: return Path(path, "film", seen)
            path += adv.seg
        }
        return Path(path, "long", seen)
    }
}
