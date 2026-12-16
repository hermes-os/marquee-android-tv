package app.marquee.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.marquee.tv.player.Playback

/** The app's screens on the back stack, the theme, and Back. */
@Composable
fun MarqueeRoot(ui: Ui, makePlayback: () -> Playback) {
    MarqueeTheme {
        ProvideUi(ui) {
            val top = ui.nav.top
            val kids = ui.app.profile?.kids == true
            Box(Modifier.fillMaxSize().background(if (kids) Palette.kidsBackground else Palette.background)) {
                key(System.identityHashCode(top)) {
                    if (top is Screen.Player) {
                        PlayerScreen(top, makePlayback)
                    } else {
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                            when (top) {
                                is Screen.Profiles -> ProfilesScreen(top)
                                is Screen.Browse -> BrowseScreen(top)
                                is Screen.Details -> DetailsScreen(top)
                                is Screen.Search -> SearchScreen(top)
                                is Screen.Settings -> SettingsScreen(top)
                                is Screen.Player -> Unit
                            }
                        }
                    }
                }
            }
            // The player takes Back itself (menus, then controls, then leave).
            BackHandler(enabled = ui.nav.stack.size > 1 && top !is Screen.Player) { ui.nav.pop() }
        }
    }
}
