package app.marquee.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import marquee.core.Card
import marquee.core.CardKind
import marquee.core.Episode
import marquee.core.Movie
import marquee.core.Row
import marquee.core.Show
import marquee.core.Shows
import marquee.core.Text as T
import marquee.core.Title
import marquee.core.WatchRules

private class Action(val key: String, val label: String, val run: () -> Unit)

/** A movie's or an episode's details, or a show page with a row per season; More Like This on both. */
@Composable
fun DetailsScreen(screen: Screen.Details) {
    val ui = LocalUi.current
    val app = ui.app
    val memory = screen.memory
    // A direct lookup goes through the profile's gate too.
    val t = app.title(screen.id)
    if (t == null) {
        Column(Modifier.fillMaxSize().padding(48.dp)) {
            Header()
            Text("This title is not available.", fontSize = 22.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 24.dp))
        }
        return
    }
    var similar by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(t.id, app.version) { similar = app.moreLikeThis(t) }
    val ws = app.watch
    val actions = actionsFor(ui, t, ws)
    val rows = ArrayList<Row>()
    if (t is Show) {
        for (season in t.seasons) rows += Row("season-${season.n}", "Season ${season.n}", season.eps.map { Card(CardKind.EPISODE, it) }, season.eps.size)
    }
    similar?.takeIf { it.isNotEmpty() }?.let { ids ->
        rows += Row("more-like-this", "More Like This", ids.map { Card(if (t is Movie) CardKind.MOVIE else CardKind.SHOW, it) }, ids.size)
    }
    val default = screen.focusEpisode?.let { ep ->
        (t as? Show)?.seasons?.firstOrNull { ep in it.eps }?.let { "season-${it.n}/$ep" }
    } ?: "action/${actions.first().key}"
    if (memory.focused == null) memory.focused = default
    val backdrop = when (t) {
        is Movie -> t.backdrop.ifEmpty { t.poster }
        is Show -> t.backdrop.ifEmpty { t.poster }
        is Episode -> t.thumb
    }
    Box(Modifier.fillMaxSize()) {
        Art(backdrop, Modifier.fillMaxSize(), maxWidth = 1280)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xB30D0B1A), Color(0xF20D0B1A), Palette.background))))
        BrowseColumn(
            rows = if (similar == null && t !is Show) null else rows,
            memory = memory,
            defaultKey = "action/${actions.first().key}",
            headerCount = 2,
            header = {
                item(key = "info") { Info(t) }
                item(key = "actions") {
                    LazyRow(
                        state = memory.rowState("actions"),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 12.dp),
                    ) {
                        itemsIndexed(actions, key = { _, a -> a.key }) { _, a -> ActionButton(a.label, "action/${a.key}", memory, a.run) }
                    }
                }
            },
            onClick = { c ->
                when {
                    t is Show && c.kind == CardKind.EPISODE -> ui.nav.push(Screen.Details(c.id))
                    else -> openCard(ui, c)
                }
            },
        )
        if (similar == null && t !is Show) LaunchedEffect(Unit) { memory.request("action/${actions.first().key}") }
    }
}

@Composable
private fun Info(t: Title) {
    val ui = LocalUi.current
    val lib = ui.app.library
    Column(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 36.dp)) {
        Text("MARQUEE", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.gold, letterSpacing = 4.sp)
        val (title, line, overview, people) = when (t) {
            is Movie -> listOf(
                t.title,
                listOfNotNull(t.year.takeIf { it > 0 }?.toString(), T.runtimeLabel(WatchRules.runtime(t, ui.app.watch)).ifEmpty { null },
                    t.genres.take(3).joinToString(", ").ifEmpty { null }, t.facts?.rating?.takeIf { it >= 0 }?.let { "★ %.1f".format(java.util.Locale.ROOT, it) }).joinToString("  ·  "),
                t.facts?.overview ?: "",
                listOfNotNull(t.facts?.director?.takeIf { it.isNotEmpty() }?.let { "Director: $it" }, t.facts?.cast?.take(4)?.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Cast: $it" }).joinToString("   "),
            )
            is Show -> listOf(
                t.title,
                listOfNotNull(t.year.takeIf { it > 0 }?.toString(), "${t.seasons.size} season${if (t.seasons.size == 1) "" else "s"}", "${t.eps.size} episodes", t.genres.take(3).joinToString(", ").ifEmpty { null }).joinToString("  ·  "),
                t.facts?.overview ?: "",
                "",
            )
            is Episode -> listOf(
                t.title,
                listOfNotNull(lib.show(t.showId)?.title, t.label).joinToString("  ·  "),
                t.overview,
                "",
            )
        }
        Text(title, fontSize = 44.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
        if (line.isNotEmpty()) Text(line, fontSize = 18.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 4.dp))
        if (overview.isNotEmpty()) Text(overview, fontSize = 17.sp, color = Palette.text, maxLines = 4, modifier = Modifier.padding(top = 12.dp).width(900.dp))
        if (people.isNotEmpty()) Text(people, fontSize = 15.sp, color = Palette.textSecondary, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
        val pct = if (t is Show) 0 else WatchRules.progressPct(ui.app.watch, t.id)
        if (pct in 1..99) Box(Modifier.padding(top = 12.dp).width(300.dp).height(5.dp).background(Palette.surfaceLayer)) {
            Box(Modifier.fillMaxWidth(pct / 100f).fillMaxHeight().background(Palette.gold))
        }
    }
}

private fun actionsFor(ui: Ui, t: Title, ws: Map<String, marquee.core.Watch>): List<Action> {
    val app = ui.app
    val nav = ui.nav
    val out = ArrayList<Action>()
    fun play(id: String, at: Int) = nav.push(Screen.Player(id, at))
    when (t) {
        is Show -> {
            val up = Shows.upNextIndex(app.library, t, ws)
            val cont = Shows.continueIndex(app.library, t, ws)
            val idx = if (cont >= 0) cont else maxOf(up, 0)
            val ep = app.library.episode(t.eps[idx])
            if (ep != null) {
                val started = t.eps.any { WatchRules.hasState(ws, it) }
                val label = when {
                    !started -> "Start Watching"
                    up < 0 && cont < 0 -> "Watch Again: ${ep.label}"
                    else -> "Continue: ${ep.label}"
                }
                out += Action("play", label) { play(ep.id, WatchRules.resumeAt(ws, ep.id)) }
            }
            if (t.eps.isNotEmpty() && t.eps.any { WatchRules.hasState(ws, it) }) {
                out += Action("first", "From the First Episode") { app.restart(t.eps[0]); play(t.eps[0], 0) }
            }
        }
        else -> {
            val story = app.savedStory(t)
            val resume = WatchRules.resumeAt(ws, t.id)
            when {
                story != null -> {
                    out += Action("resume", "Continue the story") { play(t.id, resume) }
                    out += Action("restart", "Start over") { app.storyStartOver(t); play(t.id, 0) }
                }
                resume > 0 -> {
                    out += Action("resume", "Resume from ${T.clock(resume.toLong())}") { play(t.id, resume) }
                    out += Action("restart", "Play from the beginning") { app.restart(t.id); play(t.id, 0) }
                }
                else -> out += Action("play", "Play") { play(t.id, 0) }
            }
            if (WatchRules.watched(ws, t.id)) out += Action("unwatch", "Mark unwatched") { app.markUnwatched(t.id) }
            else out += Action("watch", "Mark watched") { app.markWatched(t.id) }
            if (t is Episode) out += Action("show", "Go to show") { nav.push(Screen.Details(t.showId, t.id)) }
        }
    }
    return out
}
