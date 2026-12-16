package app.marquee.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.marquee.tv.data.ImageLoader
import app.marquee.tv.state.AppState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import marquee.core.Card
import marquee.core.CardKind
import marquee.core.Episode
import marquee.core.Movie
import marquee.core.Row
import marquee.core.Show
import marquee.core.SourceState
import marquee.core.WatchRules

/** What every screen reaches: the app state, the back stack and the pictures. */
class Ui(val app: AppState, val nav: Navigator, val images: ImageLoader?)

val LocalUi = staticCompositionLocalOf<Ui> { error("no Ui") }

@Composable
fun ProvideUi(ui: Ui, content: @Composable () -> Unit) = CompositionLocalProvider(LocalUi provides ui, content = content)

/** A picture from the library (or the server), loaded off the UI thread; nothing while it loads. */
@Composable
fun Art(url: String, modifier: Modifier = Modifier, maxWidth: Int = 400, scale: ContentScale = ContentScale.Crop) {
    val ui = LocalUi.current
    val resolved = ui.app.artUrl(url)
    val bitmap by produceState(ui.images?.cached(resolved, maxWidth), resolved) {
        if (value == null && resolved.isNotEmpty()) value = ui.images?.load(resolved, maxWidth)
    }
    Box(modifier.background(Palette.surfaceLayer)) {
        bitmap?.let { Image(it, contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize()) }
    }
}

/** A focusable tile with the theme's focus ring, remembered by [key] in [memory]. */
@Composable
fun FocusTile(
    key: String,
    memory: FocusMemory,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(8.dp),
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .focusRequester(memory.requester(key))
            .onFocusChanged { if (it.isFocused) memory.focused = key }
            .testTag(key),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = Palette.surface, focusedContainerColor = Palette.surfaceLayer, contentColor = Palette.text, focusedContentColor = Palette.text),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Palette.accentBright), shape = shape)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
    ) { content() }
}

/** A text button in the theme. */
@Composable
fun ActionButton(label: String, key: String, memory: FocusMemory, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    FocusTile(key, memory, onClick, modifier.height(56.dp)) {
        Row(Modifier.fillMaxHeight().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected) Text("✓  ", color = Palette.gold, fontSize = 18.sp)
            Text(label, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val utilityKeys = listOf("search", "shuffle", "home", "movies", "shows", "settings", "profile")

/** The pinned utility row: row zero on every browse screen. */
@Composable
fun UtilityBar(memory: FocusMemory, current: BrowseTab?) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val kids = ui.app.profile?.kids == true
    val tiles: List<Pair<String, () -> Unit>> = listOf(
        "Search" to { ui.nav.push(Screen.Search) },
        "Play Something" to {
            scope.launch {
                // Movie-only, and silent when nothing can play.
                ui.app.playSomething()?.let { ui.nav.push(Screen.Player(it.id, ui.app.resumeAt(it.id))) }
            }
        },
        "Home" to { ui.nav.tab(BrowseTab.HOME) },
        "Movies" to { ui.nav.tab(BrowseTab.MOVIES) },
        "TV Shows" to { ui.nav.tab(BrowseTab.SHOWS) },
        "Settings" to { ui.nav.push(Screen.Settings) },
        (ui.app.profile?.name ?: "Profile") to { ui.nav.push(Screen.Profiles) },
    )
    LazyRow(
        state = memory.rowState("util"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp),
    ) {
        itemsIndexed(tiles, key = { i, _ -> "util/$i" }) { i, (label, action) ->
            val key = "util/" + utilityKeys[i]
            val active = (i == 2 && current == BrowseTab.HOME) || (i == 3 && current == BrowseTab.MOVIES) || (i == 4 && current == BrowseTab.SHOWS)
            FocusTile(key, memory, action, Modifier.size(width = 150.dp, height = 64.dp)) {
                Box(Modifier.fillMaxSize().background(if (active) Palette.focus.copy(alpha = 0.35f) else Color.Transparent), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = if (i == 6 && kids) Palette.kidsAccent else Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The header: the gold wordmark, where the library comes from when something is wrong, and who is watching. */
@Composable
fun Header(crumb: String = "") {
    val ui = LocalUi.current
    val status = ui.app.status
    Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("MARQUEE", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.gold, letterSpacing = 6.sp)
        if (crumb.isNotEmpty()) Text("   $crumb", fontSize = 20.sp, color = Palette.textSecondary)
        Spacer(Modifier.weight(1f))
        val notice = status.notice
        if (notice.isNotEmpty() && status.state != SourceState.OK) {
            Text(notice, fontSize = 16.sp, color = if (status.state == SourceState.SEARCHING) Palette.textSecondary else Palette.warning, modifier = Modifier.testTag("status-notice"))
            Spacer(Modifier.width(24.dp))
        }
        ui.app.profile?.let { Text(it.name, fontSize = 18.sp, color = if (it.kids) Palette.kidsAccent else Palette.textSecondary) }
    }
}

/** What a card shows: its title, its line under it, its picture and how far it was watched. */
class CardFace(val title: String, val line: String, val art: String, val wide: Boolean, val progress: Int)

fun cardFace(app: AppState, card: Card): CardFace? {
    val t = app.library.byId[card.id] ?: return null
    return when (t) {
        is Movie -> CardFace(t.title, if (t.year > 0) t.year.toString() else "", t.poster, false, WatchRules.progressPct(app.watch, t.id))
        is Show -> CardFace(t.title, "${t.seasons.size} season${if (t.seasons.size == 1) "" else "s"}", t.poster, false, 0)
        is Episode -> {
            val show = app.library.show(t.showId)
            CardFace(show?.title ?: t.title, "${t.label}  ${if (t.title.startsWith("Episode ")) "" else t.title}".trim(), t.thumb, true, WatchRules.progressPct(app.watch, t.id))
        }
    }
}

/** Opens what a card stands for: a movie's details, a show at that episode, a show page. */
fun openCard(ui: Ui, card: Card) {
    if (!ui.app.mayOpen(card.id)) return
    when (card.kind) {
        CardKind.MOVIE -> ui.nav.push(Screen.Details(card.id))
        CardKind.SHOW -> ui.nav.push(Screen.Details(card.id))
        CardKind.EPISODE -> (ui.app.library.byId[card.id] as? Episode)?.let { ui.nav.push(Screen.Details(it.showId, it.id)) }
    }
}

@Composable
fun MediaCard(key: String, card: Card, memory: FocusMemory, onClick: () -> Unit) {
    val ui = LocalUi.current
    val face = cardFace(ui.app, card) ?: return
    SideEffect { memory.noteCard(key) }
    val w: Dp = if (face.wide) 260.dp else 150.dp
    val h: Dp = if (face.wide) 146.dp else 225.dp
    Column(Modifier.width(w)) {
        FocusTile(key, memory, onClick, Modifier.size(w, h)) {
            Box(Modifier.fillMaxSize()) {
                Art(face.art, Modifier.fillMaxSize(), maxWidth = if (face.wide) 520 else 300)
                if (face.art.isEmpty() || ui.images == null) {
                    Text(face.title, Modifier.align(Alignment.Center).padding(8.dp), fontSize = 15.sp, color = Palette.textSecondary, maxLines = 3)
                }
                if (face.progress in 1..99) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color(0x99000000)))
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(face.progress / 100f).height(5.dp).background(Palette.gold))
                }
            }
        }
        Text(face.title, fontSize = 14.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        if (face.line.isNotEmpty()) Text(face.line, fontSize = 12.sp, color = Palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

fun cardKey(row: Row, card: Card) = "${row.id}/${card.id}"

/** A browse row: its title and its cards. */
@Composable
fun CardRow(row: Row, memory: FocusMemory, onClick: (Card) -> Unit) {
    Column(Modifier.padding(top = 14.dp)) {
        Text(row.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, modifier = Modifier.padding(start = 48.dp, bottom = 8.dp))
        LazyRow(
            state = memory.rowState(row.id),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
        ) {
            itemsIndexed(row.cards, key = { _, c -> c.id }) { _, c -> MediaCard(cardKey(row, c), c, memory) { onClick(c) } }
        }
    }
}

/**
 * Rows under a header (the utility bar first), with the focus kept across
 * Back and across a list that recomposes: the card that had focus gets it
 * again; one that left the list hands it to its row's first card, else to
 * the first row, else to [defaultKey].
 */
@Composable
fun BrowseColumn(
    rows: List<Row>?,
    memory: FocusMemory,
    defaultKey: String,
    headerCount: Int,
    header: LazyListScope.() -> Unit,
    onClick: (Card) -> Unit,
) {
    LazyColumn(state = memory.list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
        header(this)
        rows?.forEach { row -> item(key = "row/" + row.id) { CardRow(row, memory, onClick) } }
    }
    LaunchedEffect(rows) {
        if (rows == null) return@LaunchedEffect
        restoreFocus(memory, rows, defaultKey, headerCount)
    }
}

/**
 * Puts focus back where [memory] says it was, scrolling the list and the row
 * to it first. A card that left its row hands focus to the row's first card,
 * one whose row went to the first row; a header control (the utility row,
 * the hero, a page's buttons) that is not there any more to [defaultKey].
 */
suspend fun restoreFocus(memory: FocusMemory, rows: List<Row>, defaultKey: String, headerItems: Int) {
    class Spot(val key: String, val row: Int, val card: Int)
    val spots = ArrayList<Spot>()
    val want = memory.focused
    val firstRow = rows.indexOfFirst { it.cards.isNotEmpty() }
    if (want != null) {
        val rowId = want.substringBefore('/')
        val r = rows.indexOfFirst { it.id == rowId }
        when {
            r >= 0 && rows[r].cards.isNotEmpty() -> {
                val c = rows[r].cards.indexOfFirst { it.id == want.substringAfter('/') }.coerceAtLeast(0)
                spots += Spot(cardKey(rows[r], rows[r].cards[c]), r, c)
            }
            // A card whose row went (Continue Watching emptied): the first row.
            r >= 0 || memory.wasCard(want) -> if (firstRow >= 0) spots += Spot(cardKey(rows[firstRow], rows[firstRow].cards[0]), firstRow, 0)
            else -> spots += Spot(want, -1, -1)
        }
    }
    spots += Spot(defaultKey, -1, -1)
    if (firstRow >= 0) spots += Spot(cardKey(rows[firstRow], rows[firstRow].cards[0]), firstRow, 0)
    for (spot in spots) {
        if (spot.row >= 0) {
            memory.list.scrollToItem(headerItems + spot.row)
            memory.rowState(rows[spot.row].id).scrollToItem(spot.card)
        } else if (memory.list.firstVisibleItemIndex >= headerItems) {
            memory.list.scrollToItem(0)
        }
        // The item composes on one of the next frames.
        repeat(10) {
            if (memory.request(spot.key)) return
            delay(16)
        }
    }
}
