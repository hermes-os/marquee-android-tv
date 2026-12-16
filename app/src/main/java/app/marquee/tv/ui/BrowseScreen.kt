package app.marquee.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import marquee.core.Kind
import marquee.core.Row as BrowseRow
import marquee.core.Spotlight

/** Home, Movies or TV Shows: the utility row, Home's hero, then the rows. */
@Composable
fun BrowseScreen(screen: Screen.Browse) {
    val ui = LocalUi.current
    val app = ui.app
    val memory = screen.memory
    var rows by remember { mutableStateOf<List<BrowseRow>?>(null) }
    var hero by remember { mutableStateOf<List<Spotlight>>(emptyList()) }
    LaunchedEffect(app.version, screen.tab) {
        when (screen.tab) {
            BrowseTab.HOME -> app.home().let { hero = it.hero; rows = it.rows }
            BrowseTab.MOVIES -> rows = app.movieRows()
            BrowseTab.SHOWS -> rows = app.showRows()
        }
    }
    val crumb = when (screen.tab) { BrowseTab.HOME -> ""; BrowseTab.MOVIES -> "Movies"; BrowseTab.SHOWS -> "TV Shows" }
    val hasHero = screen.tab == BrowseTab.HOME && hero.isNotEmpty()
    Column(Modifier.fillMaxSize()) {
        Header(crumb)
        if (app.catalog == null) {
            Waiting()
            UtilityBar(memory, screen.tab)
            LaunchedEffect(Unit) { memory.request("util/settings") }
            return@Column
        }
        val default = if (hasHero) "hero" else rows?.firstOrNull()?.let { cardKey(it, it.cards.first()) } ?: "util/home"
        BrowseColumn(
            rows, memory, default, headerCount = if (hasHero) 2 else 1,
            header = {
                item(key = "util") { UtilityBar(memory, screen.tab) }
                if (hasHero) item(key = "hero") { HeroCarousel(hero, memory) }
            },
            onClick = { openCard(ui, it) },
        )
        if (rows != null && rows!!.isEmpty() && !hasHero) Text("Nothing here for this profile yet.", Modifier.padding(48.dp), color = Palette.textSecondary)
    }
}

@Composable
private fun Waiting() {
    val status = LocalUi.current.app.status
    Column(Modifier.fillMaxWidth().padding(48.dp)) {
        Text(status.notice.ifEmpty { "Looking for your media server..." }, fontSize = 24.sp, color = Palette.text)
        Text(
            "At home the TV finds your Marquee or Tape Machine library by itself. Away from home, open Settings " +
                "to add a server at its Tailscale address (100.x.y.z or a MagicDNS name) or an HTTPS tunnel, and pair with a code.",
            fontSize = 16.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** The hero carousel: Left and Right move between spotlights, OK plays the one in front. */
@Composable
fun HeroCarousel(spots: List<Spotlight>, memory: FocusMemory) {
    val ui = LocalUi.current
    var index by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    if (index >= spots.size) index = 0
    val spot = spots[index]
    LaunchedEffect(spots, focused) {
        // Turns by itself while the remote is elsewhere.
        while (!focused && spots.size > 1) {
            delay(9000)
            index = (index + 1) % spots.size
        }
    }
    FocusTile(
        "hero", memory,
        onClick = {
            // Return plays the spotlight: a movie from its resume point, a show at its up-next episode.
            if (ui.app.mayOpen(spot.play)) ui.nav.push(Screen.Player(spot.play, ui.app.resumeAt(spot.play)))
        },
        modifier = Modifier
            .padding(horizontal = 48.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(300.dp)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> if (index > 0) { index--; true } else false
                    Key.DirectionRight -> if (index < spots.size - 1) { index++; true } else false
                    Key.Menu, Key.Info -> { ui.nav.push(Screen.Details(spot.id)); true }
                    else -> false
                }
            },
    ) {
        Box(Modifier.fillMaxSize()) {
            Art(spot.backdrop.ifEmpty { spot.poster }, Modifier.fillMaxSize(), maxWidth = 1280)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xE60D0B1A), Color(0x660D0B1A), Color.Transparent))))
            Column(Modifier.align(Alignment.CenterStart).padding(36.dp)) {
                Text(spot.category.uppercase(), fontSize = 14.sp, color = Palette.gold, letterSpacing = 3.sp)
                Text(spot.title, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 2)
                val sub = listOfNotNull(spot.year.takeIf { it > 0 }?.toString(), if (spot.kind == Kind.SHOW) "TV Show" else null).joinToString("  ·  ")
                if (sub.isNotEmpty()) Text(sub, fontSize = 18.sp, color = Palette.textSecondary)
                Text("OK to play  ·  Menu for details", fontSize = 14.sp, color = Palette.textTertiary, modifier = Modifier.padding(top = 18.dp))
            }
            Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
                spots.indices.forEach { i ->
                    Box(Modifier.padding(4.dp).size(if (i == index) 10.dp else 8.dp).clip(CircleShape).background(if (i == index) Palette.gold else Palette.textTertiary))
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
}
