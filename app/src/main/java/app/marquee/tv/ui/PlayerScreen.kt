package app.marquee.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.marquee.tv.player.ExoPlayback
import app.marquee.tv.player.Playback
import app.marquee.tv.player.PlayerController
import app.marquee.tv.player.PlayerHost
import app.marquee.tv.state.AppState
import app.marquee.tv.state.StreamSource
import kotlinx.coroutines.delay
import marquee.core.Episode
import marquee.core.RemoteKey
import marquee.core.ServerAddress
import marquee.core.Shows
import marquee.core.Story
import marquee.core.StoryMap
import marquee.core.Text as T
import marquee.core.Title
import marquee.core.Watch

/** The remote's keys as the player reads them; null for keys it leaves alone. */
fun remoteKey(key: Key): RemoteKey? = when (key) {
    Key.DirectionLeft -> RemoteKey.LEFT
    Key.DirectionRight -> RemoteKey.RIGHT
    Key.DirectionUp -> RemoteKey.UP
    Key.DirectionDown -> RemoteKey.DOWN
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> RemoteKey.OK
    Key.Back, Key.Escape -> RemoteKey.BACK
    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause, Key.Spacebar -> RemoteKey.PLAY
    Key.MediaRewind -> RemoteKey.REWIND
    Key.MediaFastForward -> RemoteKey.FAST_FORWARD
    Key.Menu, Key.Info, Key.MediaAudioTrack, Key.Captions -> RemoteKey.MENU
    else -> null
}

/** The bridge from the player's rules to the app. */
class AppPlayerHost(private val app: AppState, private val nav: Navigator) : PlayerHost {
    override suspend fun stream(t: Title, convert: Boolean, fromS: Int): StreamSource? = if (app.mayOpen(t.id)) app.stream(t, convert, fromS) else null
    override fun length(t: Title): Int = app.knownLength(t)
    override fun record(id: String, posS: Int, durS: Int) = app.recordPosition(id, posS, durS)
    override fun finished(id: String, durS: Int) = app.finished(id, durS)
    override fun nextEpisode(ep: Episode): Episode? = Shows.nextEpisode(app.library, app.visible, ep)
    override fun resumeAt(id: String): Int = app.resumeAt(id)
    override fun storyMap(t: Title): StoryMap? = app.storyMapFor(t)
    override fun savedStory(t: Title): Story.Saved? = app.savedStory(t)
    override fun saveStory(text: String, progress: Watch?, itemId: String) = app.saveStory(text, progress, itemId)
    override fun storyDone(itemId: String, runtimeSecs: Int) = app.storyDone(itemId, runtimeSecs)
    override fun captionsDefault(): Boolean? = when (app.settings.cc) { "on" -> true; "off" -> false; else -> app.settings.lastCc }
    override fun captionsChosen(on: Boolean) = app.updateSettings { it.copy(lastCc = on) }
    override fun unreachable() = app.kick()
    override fun serverName(): String = app.settings.current?.let { ServerAddress.label(it) } ?: app.catalog?.server?.name?.ifEmpty { null } ?: "the media server"
    override fun showTitle(ep: Episode): String = app.library.show(ep.showId)?.title ?: ""
    override fun pushSoon() = app.pushWatchSoon()
    override fun exit(showId: String?) {
        if (nav.top !is Screen.Player) return
        if (showId != null) nav.popToShow(showId) else nav.pop()
    }
}

@Composable
fun PlayerScreen(screen: Screen.Player, makePlayback: () -> Playback) {
    val ui = LocalUi.current
    val app = ui.app
    val scope = rememberCoroutineScope()
    val playback = remember(screen) { makePlayback() }
    val controller = remember(screen) { PlayerController(playback, AppPlayerHost(app, ui.nav), scope, app.nowMs) }
    val focus = remember { FocusRequester() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(screen) {
        val t = app.title(screen.id)
        if (t == null) {
            ui.nav.pop()
            return@LaunchedEffect
        }
        controller.load(t, if (screen.restart) 0 else screen.resumeAt, autoPlayed = false)
        focus.requestFocus()
        while (true) {
            controller.tick(app.nowMs())
            delay(40)
        }
    }
    // Leaving the screen (Back, the end, a new screen) or the app going to the background
    // saves the place and releases the player: the decoder and the network go at once.
    DisposableEffect(screen) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller.release()
                if (ui.nav.top === screen) ui.nav.pop()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.release()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("player")
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                val k = remoteKey(e.key) ?: return@onPreviewKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> if (e.nativeKeyEvent.repeatCount == 0) controller.key(k, true) else true
                    KeyEventType.KeyUp -> controller.key(k, false)
                    else -> false
                }
            }
            .focusable(),
    ) {
        (playback as? ExoPlayback)?.let { exo ->
            AndroidView(factory = { ctx -> PlayerView(ctx).apply { useController = false; player = exo.exo; keepScreenOn = true } }, modifier = Modifier.fillMaxSize())
        }
        if (controller.covered) Box(Modifier.fillMaxSize().background(Color.Black))
        controller.message?.let {
            Text(it, fontSize = 24.sp, color = Palette.text, modifier = Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(20.dp).testTag("player-message"))
        }
        controller.storyOverlay?.let { StoryChoices(it, Modifier.align(Alignment.BottomCenter)) }
        if (controller.hud) Hud(controller, Modifier.align(Alignment.BottomCenter))
        controller.menu?.let { entries ->
            Column(Modifier.align(Alignment.CenterEnd).width(460.dp).fillMaxHeight().background(Color(0xE60D0B1A)).padding(32.dp).testTag("track-menu")) {
                Text("Audio and subtitles", fontSize = 24.sp, color = Palette.text, modifier = Modifier.padding(bottom = 16.dp))
                entries.forEachIndexed { i, e ->
                    val focused = i == controller.menuFocus
                    Text(
                        (if (e.selected) "✓ " else "   ") + e.label, fontSize = 19.sp,
                        color = if (focused) Palette.text else Palette.textSecondary,
                        modifier = Modifier.fillMaxWidth().background(if (focused) Palette.focus else Color.Transparent, RoundedCornerShape(6.dp)).padding(12.dp),
                    )
                }
            }
        }
        if (controller.nextCardShown) {
            Column(Modifier.align(Alignment.BottomEnd).padding(48.dp).background(Color(0xE61A1525), RoundedCornerShape(10.dp)).padding(20.dp).testTag("next-card")) {
                Text("Next episode in ${controller.nextCardSeconds}", fontSize = 20.sp, color = Palette.text)
                controller.next?.let { Text("${it.label}  ${it.title}", fontSize = 16.sp, color = Palette.textSecondary) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                    Chip("Play now", controller.nextCardFocus == 0)
                    Chip("Hide", controller.nextCardFocus == 1)
                }
            }
        }
        if (controller.stillShown) {
            Column(Modifier.align(Alignment.Center).background(Color(0xF21A1525), RoundedCornerShape(10.dp)).padding(32.dp).testTag("still-watching"), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Still watching?", fontSize = 30.sp, color = Palette.text)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 20.dp)) {
                    Chip("Continue watching", controller.stillFocus == 0)
                    Chip("Stop", controller.stillFocus == 1)
                }
            }
        }
    }
}

@Composable
private fun Chip(label: String, focused: Boolean) {
    Text(
        label, fontSize = 18.sp, color = Palette.text,
        modifier = Modifier.background(if (focused) Palette.focus else Palette.surfaceLayer, RoundedCornerShape(6.dp)).padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

@Composable
private fun Hud(c: PlayerController, modifier: Modifier) {
    Column(modifier.fillMaxWidth().background(Color(0xCC0D0B1A)).padding(horizontal = 48.dp, vertical = 28.dp).testTag("hud")) {
        Text(c.heading, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
        if (c.subheading.isNotEmpty()) Text(c.subheading, fontSize = 16.sp, color = Palette.textSecondary)
        val pos = c.scrubPreview ?: c.positionS
        val dur = c.durationS
        Box(Modifier.padding(top = 14.dp).fillMaxWidth().height(6.dp).background(Palette.surfaceLayer)) {
            if (dur > 0) Box(Modifier.fillMaxWidth((pos / dur).toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(Palette.gold))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(T.clock(pos.toLong()) + if (c.paused) "   Paused" else "", fontSize = 16.sp, color = Palette.textSecondary, modifier = Modifier.testTag("hud-position"))
            Spacer(Modifier.weight(1f))
            // No length yet (the server is still converting a film it gave none for): no time left.
            if (dur > 0) Text("-" + T.clock((dur - pos).toLong().coerceAtLeast(0)), fontSize = 16.sp, color = Palette.textSecondary)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("← 10 s   → 30 s   hold to scrub   ↑ audio & subtitles", fontSize = 14.sp, color = Palette.textTertiary)
            if (c.next != null && !c.storyActive) Chip("Next Episode", c.hudNextFocused)
        }
    }
}

/** An interactive film's choices: Left and Right move, OK picks; the bar runs down to the default. */
@Composable
private fun StoryChoices(o: marquee.core.StoryPlayback.Overlay, modifier: Modifier) {
    Column(modifier.fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 80.dp, vertical = 36.dp).testTag("story-choices"), horizontalAlignment = Alignment.CenterHorizontally) {
        val code = o.moment.code
        if (code != null) {
            Text(o.digits.padEnd(code.length, '_').chunked(1).joinToString(" "), fontSize = 36.sp, color = Palette.gold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
                (0..9).forEach { d -> Chip(d.toString(), d == o.focus && o.picked < 0) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                o.moment.ch.forEachIndexed { i, ch ->
                    val shown = if (o.picked >= 0) i == o.picked else i == o.focus
                    Text(
                        ch.label, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                        color = if (shown) Palette.text else Palette.textSecondary,
                        modifier = Modifier.background(if (shown) Palette.focus else Color.Transparent, RoundedCornerShape(6.dp)).padding(horizontal = 28.dp, vertical = 14.dp),
                    )
                }
            }
        }
        if (o.countdown.visible) Box(Modifier.padding(top = 18.dp).width(600.dp).height(4.dp).background(Palette.surfaceLayer)) {
            Box(Modifier.fillMaxWidth(o.countdown.left.toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(Palette.text))
        }
    }
}
