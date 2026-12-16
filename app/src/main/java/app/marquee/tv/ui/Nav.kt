package app.marquee.tv.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/** The desktop's palette (marquee `qml/Theme.qml`). */
object Palette {
    val background = Color(0xFF0D0B1A)
    val surface = Color(0xFF1A1525)
    val surfaceLayer = Color(0xFF231D30)
    val focus = Color(0xFF7B5EA7)
    val accentBright = Color(0xFF9E86FF)
    val gold = Color(0xFFC9A84C)
    val goldGradient = Brush.horizontalGradient(listOf(Color(0xFFD4AF5C), Color(0xFFE8D08C), Color(0xFFC9A84C)))
    val text = Color(0xFFF5F0EB)
    val textSecondary = Color(0xFF9B8FB0)
    val textTertiary = Color(0xFF6B6178)
    val kidsBackground = Color(0xFF140E28)
    val kidsAccent = Color(0xFFFFD600)
    val warning = Color(0xFFFF804D)
}

@Composable
fun MarqueeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.focus,
            onPrimary = Palette.text,
            secondary = Palette.gold,
            background = Palette.background,
            onBackground = Palette.text,
            surface = Palette.surface,
            onSurface = Palette.text,
            surfaceVariant = Palette.surfaceLayer,
            onSurfaceVariant = Palette.textSecondary,
            border = Palette.focus,
        ),
        content = content,
    )
}

/** Which card had focus on a screen, so Back to it lands there again; and the screen's scroll positions. */
class FocusMemory {
    var focused: String? = null
    val list = LazyListState()
    val rows = HashMap<String, LazyListState>()
    private val requesters = HashMap<String, FocusRequester>()
    private val cards = HashSet<String>()

    /** Notes that [key] is a card in a row (not a button above the rows). */
    fun noteCard(key: String) {
        cards += key
    }

    fun wasCard(key: String) = key in cards

    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }
    fun rowState(rowId: String): LazyListState = rows.getOrPut(rowId) { LazyListState() }

    /** Asks for focus on [key]; false when it is not on screen. */
    fun request(key: String): Boolean {
        val r = requesters[key] ?: return false
        return try {
            r.requestFocus()
        } catch (e: IllegalStateException) {
            false
        }
    }
}

enum class BrowseTab { HOME, MOVIES, SHOWS }

/** The screens, as entries on the back stack. Each keeps its own focus memory. */
sealed class Screen {
    val memory = FocusMemory()

    object Profiles : Screen()
    data class Browse(val tab: BrowseTab) : Screen()
    data class Details(val id: String, val focusEpisode: String? = null) : Screen()
    object Search : Screen() {
        var query = ""
    }
    data class Player(val id: String, val resumeAt: Int, val restart: Boolean = false) : Screen()
    object Settings : Screen()
}

/** The back stack. Back pops; the last entry stays. */
class Navigator(start: Screen) {
    val stack = mutableStateListOf(start)
    val top: Screen get() = stack.last()

    fun push(s: Screen) {
        stack.add(s)
    }

    /** Replaces the whole stack (a profile was picked: Home is the new bottom). */
    fun reset(s: Screen) {
        stack.clear()
        stack.add(s)
    }

    /**
     * Moves between the browse tabs without growing the stack: Home stays at
     * the bottom (with its focus memory); Movies or TV Shows sit on it.
     */
    fun tab(tab: BrowseTab) {
        val cur = top
        if (cur is Screen.Browse && cur.tab == tab) return
        val home = stack.firstOrNull()?.takeIf { it is Screen.Browse && it.tab == BrowseTab.HOME } ?: Screen.Browse(BrowseTab.HOME)
        stack.clear()
        stack.add(home)
        if (tab != BrowseTab.HOME) stack.add(Screen.Browse(tab))
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.size - 1)
        return true
    }

    /** After a show's last episode: back to its show page, or open it. */
    fun popToShow(showId: String) {
        pop()
        val t = top
        if (!(t is Screen.Details && t.id == showId)) push(Screen.Details(showId))
    }
}
