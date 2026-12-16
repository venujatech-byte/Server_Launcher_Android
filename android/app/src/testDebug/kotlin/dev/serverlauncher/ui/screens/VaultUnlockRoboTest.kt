package dev.serverlauncher.ui.screens

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** No native keys or real biometric prompt. The challenge never approves an operation. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class VaultUnlockRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun press(label: String) {
        ui.onNode(hasText(label) and hasClickAction()).performClick()
        ui.waitForIdle()
    }

    @Test fun completeKeyAndMatchingPasswordAreRequiredBeforeDeviceReview() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val host = owner.get()
        var prompts = 0
        var showing by mutableStateOf(true)
        val gate = DeviceAccess(Challenge { 0L }) { prompts++ }
        val owners = VaultLease.owners
        val ticket = owners.claim(owners.state.value)
        assertNotEquals(0L, ticket)
        try {
            host.setContent {
                CompositionLocalProvider(LocalAccess provides gate) {
                    LauncherTheme { if (showing) VaultUnlock({ fail("unexpected login") }, ticket) }
                }
            }
            ui.onNodeWithText("Unlock your vault").assertIsDisplayed()
            assertTrue(host.window.attributes.flags and FLAG_SECURE != 0)
            press("Forgot your passphrase?")
            press("Review reset")
            ui.onNodeWithText("Check vault access").assertIsDisplayed()
            val code = "0011-2233-4455-6677-8899-AABB-CCDD-EEFF"
            val pass = "temporary phrase"
            val fields = ui.onAllNodes(hasSetTextAction()).assertCountEquals(3)
            ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertCountEquals(3)
            fields[0].performTextInput(code)
            fields[1].performTextInput(pass)
            fields[2].performTextInput("does not match")
            press("Review reset")
            ui.onNodeWithText("The passwords must match.").assertIsDisplayed()
            fields[2].performTextClearance()
            fields[2].performTextInput(pass)
            press("Review reset")
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            assertEquals(0, prompts)
            press("Reset passphrase")
            assertEquals(1, prompts)
            press("Cancel")
            ui.onNodeWithText("Unlock your vault").assertIsDisplayed()
            ui.onNode(hasSetTextAction()).assertTextEquals("")
            ui.onNode(hasSetTextAction()).performTextInput(pass)
            // This fixture never opens native storage. Retire the displayed prompt only.
            assertTrue(owners.beginClose(ticket))
            press("Unlock")
            assertEquals(1, prompts)
            ui.runOnIdle { showing = false }
            ui.waitForIdle()
            assertEquals(0, host.window.attributes.flags and FLAG_SECURE)
        } finally {
            owner.pause().stop().destroy()
            owners.beginClose(ticket)
            owners.closed(ticket)
        }
    }
}
