package app.marquee.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import marquee.core.Card
import marquee.core.CardKind
import marquee.core.Row as BrowseRow

private val keyboard = listOf("abcdef", "ghijkl", "mnopqr", "stuvwx", "yz1234", "567890")

/**
 * Search with the remote: a letter grid the D-pad walks, the query above it,
 * and the results (movies, shows, episodes) updating as letters go in. A
 * hardware keyboard or the remote's number keys type too.
 */
@Composable
fun SearchScreen(screen: Screen.Search) {
    val ui = LocalUi.current
    val memory = screen.memory
    var query by remember { mutableStateOf(screen.query) }
    var rows by remember { mutableStateOf<List<BrowseRow>>(emptyList()) }
    fun type(text: String) {
        query = (query + text).take(40)
        screen.query = query
    }
    LaunchedEffect(query, ui.app.version) {
        delay(150)
        val r = ui.app.search(query)
        rows = listOfNotNull(
            r.movies.takeIf { it.isNotEmpty() }?.let { ids -> BrowseRow("results-movies", "Movies", ids.take(40).map { Card(CardKind.MOVIE, it) }, ids.size) },
            r.shows.takeIf { it.isNotEmpty() }?.let { ids -> BrowseRow("results-shows", "TV Shows", ids.take(40).map { Card(CardKind.SHOW, it) }, ids.size) },
            r.episodes.takeIf { it.isNotEmpty() }?.let { ids -> BrowseRow("results-episodes", "Episodes", ids.take(40).map { Card(CardKind.EPISODE, it) }, ids.size) },
        )
    }
    Column(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val c = e.utf16CodePoint
            when {
                e.key == Key.Backspace -> { query = query.dropLast(1); screen.query = query; true }
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == ' '.code -> { type(c.toChar().lowercase()); true }
                else -> false
            }
        },
    ) {
        Header("Search")
        Row(Modifier.fillMaxSize().padding(top = 16.dp)) {
            Column(Modifier.width(420.dp).padding(start = 48.dp)) {
                Text(
                    query.ifEmpty { "Movies, shows and episodes" }, fontSize = 26.sp, fontWeight = FontWeight.SemiBold,
                    color = if (query.isEmpty()) Palette.textTertiary else Palette.text, modifier = Modifier.padding(bottom = 16.dp).testTag("search-query"),
                )
                keyboard.forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        line.forEach { ch ->
                            FocusTile("key/$ch", memory, { type(ch.toString()) }, Modifier.size(54.dp)) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(ch.uppercase(), fontSize = 20.sp) }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ActionButton("Space", "key/space", memory, { type(" ") }, Modifier.width(110.dp))
                    ActionButton("Delete", "key/delete", memory, { query = query.dropLast(1); screen.query = query }, Modifier.width(110.dp))
                    ActionButton("Clear", "key/clear", memory, { query = ""; screen.query = "" }, Modifier.width(110.dp))
                }
            }
            Box(Modifier.fillMaxWidth()) {
                if (query.isNotBlank() && rows.isEmpty()) Text("No matches.", fontSize = 20.sp, color = Palette.textSecondary, modifier = Modifier.padding(24.dp))
                BrowseColumn(rows, memory, "key/a", headerCount = 0, header = {}, onClick = { openCard(ui, it) })
            }
        }
    }
    LaunchedEffect(Unit) { if (memory.focused == null || memory.focused!!.startsWith("key/")) memory.request(memory.focused ?: "key/a") }
}

/** "Who's watching?": each profile with its own watch history and rows; add or remove one. */
@Composable
fun ProfilesScreen(screen: Screen.Profiles) {
    val ui = LocalUi.current
    val app = ui.app
    val memory = screen.memory
    var editing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val newName = rememberTextFieldState()
    var newKids by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("MARQUEE", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Palette.gold, letterSpacing = 6.sp)
        Text(if (editing) "Remove a profile" else "Who's watching?", fontSize = 40.sp, color = Palette.text, modifier = Modifier.padding(top = 32.dp, bottom = 32.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            app.profiles.forEach { p ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FocusTile("profile/${p.id}", memory, {
                        if (editing) {
                            app.deleteProfile(p.id)
                        } else {
                            app.selectProfile(p.id)
                            ui.nav.reset(Screen.Browse(BrowseTab.HOME))
                        }
                    }, Modifier.size(150.dp)) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(p.name.take(1).uppercase(), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = if (p.kids) Palette.kidsAccent else Palette.accentBright)
                        }
                    }
                    Text(p.name, fontSize = 20.sp, color = Palette.text, modifier = Modifier.padding(top = 10.dp))
                    if (p.kids) Text("Kids", fontSize = 14.sp, color = Palette.kidsAccent)
                }
            }
            if (app.profiles.size < marquee.core.Profiles.MAX && !editing) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FocusTile("profile/add", memory, { adding = true }, Modifier.size(150.dp)) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("+", fontSize = 64.sp, color = Palette.textSecondary) }
                    }
                    Text("Add profile", fontSize = 20.sp, color = Palette.textSecondary, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
        if (adding) {
            Column(Modifier.padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TextEntry("Name", newName, "profile/name", memory, Modifier.width(420.dp), maxLength = 24)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 16.dp)) {
                    ActionButton(if (newKids) "Kids profile: On" else "Kids profile: Off", "profile/kids", memory, { newKids = !newKids }, selected = newKids)
                    ActionButton("Save", "profile/save", memory, {
                        app.addProfile(newName.text.toString(), newKids)
                        adding = false
                        newName.clearText()
                        newKids = false
                    })
                    ActionButton("Cancel", "profile/cancel", memory, { adding = false })
                }
            }
        } else if (app.profiles.size > 1) {
            ActionButton(if (editing) "Done" else "Remove a profile", "profile/edit", memory, { editing = !editing }, Modifier.padding(top = 40.dp))
        }
    }
    LaunchedEffect(Unit) { memory.request(memory.focused ?: "profile/${app.profile?.id ?: app.profiles.firstOrNull()?.id}") }
}
