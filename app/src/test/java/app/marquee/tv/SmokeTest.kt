package app.marquee.tv

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.tv.material3.Text
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmokeTest {
    @get:Rule val rule = createComposeRule()
    @Test fun shows() {
        rule.setContent { Text("hello") }
        rule.onNodeWithText("hello").assertIsDisplayed()
    }
}
