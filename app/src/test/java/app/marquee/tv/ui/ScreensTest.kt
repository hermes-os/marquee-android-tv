package app.marquee.tv.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.marquee.tv.data.Store
import app.marquee.tv.state.AppState
import app.marquee.tv.testing.FakePlayback
import app.marquee.tv.testing.TestLibrary
import app.marquee.tv.testing.appState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The screens with the remote: focus, Back, the Kids gate, search and the player. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppState
    private lateinit var nav: Navigator
    private val films = ArrayList<FakePlayback>()

    private fun launch(start: Screen = Screen.Profiles, profile: String? = null) {
        val store = Store(ApplicationProvider.getApplicationContext(), null)
        store.saveCatalog(TestLibrary.catalog())
        app = appState(store)
        app.start(runSync = false)
        profile?.let { app.selectProfile(it) }
        nav = Navigator(start)
        rule.setContent { MarqueeRoot(Ui(app, nav, null)) { FakePlayback().also { films += it } } }
        rule.waitForIdle()
    }

    @After fun stop() = app.stop()

    private fun tagEndsWith(suffix: String) = SemanticsMatcher("testTag ends with $suffix") {
        it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.endsWith(suffix) == true
    }

    private fun waitFor(text: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForTag(m: SemanticsMatcher) = rule.waitUntil(5000) { rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }

    /** The remote: focus a control and press OK on it. */
    private fun ok(tag: String) {
        val node = rule.onNodeWithTag(tag)
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        node.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
    }

    /** A D-pad key to whatever has focus. */
    private fun dpad(key: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun focusedTag(): String? = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null } }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test fun `who's watching, then Home with the hero, the rows and the utility row`() {
        launch()
        rule.onNodeWithText("Who's watching?").assertExists()
        rule.onNodeWithTag("profile/a").assertIsFocused()
        ok("profile/a")
        assertTrue(nav.top is Screen.Browse)
        waitForTag(hasTestTag("hero"))
        rule.waitUntil(3000) { focusedTag() == "hero" }
        rule.onNodeWithTag("util/search").assertExists()
        // Down from the hero is the first row's first card; Up twice is the utility row.
        dpad(Key.DirectionDown)
        val card = focusedTag()!!
        assertTrue(card, card.contains('/') && !card.startsWith("util/"))
        dpad(Key.DirectionUp)
        assertEquals("hero", focusedTag())
        dpad(Key.DirectionUp)
        assertTrue(focusedTag()!!.startsWith("util/"))
    }

    @Test fun `OK on a card opens it, and Back lands on the same card again`() {
        launch(Screen.Browse(BrowseTab.MOVIES), profile = "a")
        waitForTag(tagEndsWith("/matrix"))
        val card = rule.onAllNodes(tagEndsWith("/matrix")).onFirst()
        card.performSemanticsAction(SemanticsActions.RequestFocus)
        card.assertIsFocused()
        card.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(Screen.Details("matrix"), nav.top)
        waitFor("Play")
        rule.onNodeWithTag("action/play").assertIsFocused()
        back()
        waitForTag(tagEndsWith("/matrix"))
        rule.waitUntil(3000) { runCatching { rule.onAllNodes(tagEndsWith("/matrix")).onFirst().assertIsFocused() }.isSuccess }
        // Up to the utility row, along to Settings, OK; then Back lands on the tile again.
        while (focusedTag()?.startsWith("util/") != true) dpad(Key.DirectionUp)
        while (focusedTag() != "util/settings") dpad(Key.DirectionRight)
        dpad(Key.DirectionCenter)
        assertEquals(Screen.Settings, nav.top)
        back()
        rule.waitUntil(3000) { focusedTag() == "util/settings" }
    }

    @Test fun `a Kids profile sees no film for adults and no server controls`() {
        launch(Screen.Browse(BrowseTab.HOME), profile = "b")
        waitForTag(tagEndsWith("/paddington"))
        assertTrue(rule.onAllNodes(tagEndsWith("/halloween")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(tagEndsWith("/matrix")).fetchSemanticsNodes().isEmpty())
        // A film for adults reached some other way does not open.
        rule.runOnUiThread { nav.push(Screen.Details("halloween")) }
        waitFor("This title is not available.")
        back()
        ok("util/settings")
        waitFor("Test connection")
        assertTrue(rule.onAllNodesWithText("Add a server (Tailscale, tunnel or address)...").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Pair with a code").fetchSemanticsNodes().isEmpty())
    }

    @Test fun `search finds a film as the letters go in`() {
        launch(Screen.Search, profile = "a")
        rule.waitUntil(3000) { focusedTag() == "key/a" }
        for (k in listOf("m", "a", "t")) ok("key/$k")
        rule.onNodeWithTag("search-query").assertExists()
        waitFor("The Matrix")
        rule.onNodeWithText("Movies").assertExists()
        ok("key/delete")
        rule.onNodeWithText("ma").assertExists()
        ok("key/clear")
        rule.onNodeWithText("Movies, shows and episodes").assertExists()
    }

    @Test fun `a show page offers to start watching and lists the season`() {
        launch(Screen.Details("bluey"), profile = "a")
        waitFor("Start Watching")
        waitFor("Season 1")
        rule.waitUntil(3000) { focusedTag() == "action/play" }
        rule.onAllNodes(tagEndsWith("season-1/bluey-s1e3")).onFirst().assertExists()
        ok("action/play")
        rule.waitForIdle()
        assertEquals("bluey-s1e1", (nav.top as Screen.Player).id)
    }

    @Test fun `Play opens the player, and Back saves the place and returns to the film`() {
        launch(Screen.Details("matrix"), profile = "a")
        waitFor("Play")
        ok("action/play")
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(500)
        rule.waitUntil(5000) { films.isNotEmpty() && films.last().opened.isNotEmpty() }
        val film = films.last()
        rule.runOnUiThread { film.advance(125_000) }
        rule.mainClock.advanceTimeBy(200)
        rule.onNodeWithTag("hud").assertExists()
        rule.onNodeWithTag("player").performKeyInput { pressKey(Key.Back) }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag("player").performKeyInput { pressKey(Key.Back) }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(Screen.Details("matrix"), nav.top)
        assertTrue(film.released)
        assertEquals(125, app.resumeAt("matrix"))
        rule.mainClock.autoAdvance = true
        waitFor("Resume from 2:05")
        // The Play button is now Resume: focus goes to it, not to a row below.
        rule.waitUntil(3000) { focusedTag() == "action/resume" }
    }

    @Test fun `the app going to the background frees the player and keeps the place`() {
        launch(Screen.Details("matrix"), profile = "a")
        waitFor("Play")
        ok("action/play")
        rule.waitUntil(5000) { films.isNotEmpty() && films.last().opened.isNotEmpty() }
        val film = films.last()
        rule.runOnUiThread { film.advance(300_000) }
        rule.waitForIdle()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(film.released)
        assertEquals(300, app.resumeAt("matrix"))
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertEquals("back on the film's page, not a dead player", Screen.Details("matrix"), nav.top)
    }
}
