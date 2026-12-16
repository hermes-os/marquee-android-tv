package app.marquee.tv

import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.marquee.tv.data.AndroidDiscovery
import app.marquee.tv.data.AndroidNetLog
import app.marquee.tv.data.ImageLoader
import app.marquee.tv.data.Store
import app.marquee.tv.player.ExoPlayback
import app.marquee.tv.state.AppState
import app.marquee.tv.ui.BrowseTab
import app.marquee.tv.ui.MarqueeRoot
import app.marquee.tv.ui.Navigator
import app.marquee.tv.ui.Screen
import app.marquee.tv.ui.Ui
import kotlinx.coroutines.MainScope
import marquee.core.net.UrlConnectionHttp

/** One app state for the process: the library, the profiles and the sync loop. */
class MarqueeApplication : Application() {
    val app: AppState by lazy {
        lateinit var state: AppState
        state = AppState(
            store = Store(this),
            http = UrlConnectionHttp(),
            discover = AndroidDiscovery(this),
            scope = MainScope(),
            deviceName = (Build.MODEL ?: "").ifEmpty { "Android TV" },
            log = AndroidNetLog { state.settings.secrets() },
        )
        state.also { it.start(runSync = false) }
    }
    val images: ImageLoader by lazy { ImageLoader(this, UrlConnectionHttp()) { app.authFor(it) } }
}

class MainActivity : ComponentActivity() {
    private val graph get() = application as MarqueeApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = graph.app
        val nav = Navigator(if (app.profile != null) Screen.Browse(BrowseTab.HOME) else Screen.Profiles)
        val ui = Ui(app, nav, graph.images)
        setContent {
            MarqueeRoot(ui) { ExoPlayback(this, { app.authFor(it) }, passthrough = app.settings.audio != "stereo") }
        }
    }

    /** The library is kept in step while the app is on screen. */
    override fun onStart() {
        super.onStart()
        graph.app.resumeSync()
    }

    override fun onStop() {
        super.onStop()
        graph.app.stop()
    }
}
