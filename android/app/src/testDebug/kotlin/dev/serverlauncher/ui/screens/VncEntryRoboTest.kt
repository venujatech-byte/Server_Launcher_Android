package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.HostConfig

/** Production Desktop entry, without any Native session or authorization to open one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
class VncEntryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun press(label: String) {
        ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
        ui.waitForIdle()
    }

    @Test fun manualAndUnverifiedProfilesCannotOpenThePrivateViewer() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val cfg = HostConfig("id","Demo","host.test",22u,"user","",true,true,30u,false)
        val host = Host(cfg.id,cfg.name,"","",false,config = cfg)
        val navigation = mutableListOf<Page>()
        val a = Actions(go = { navigation += it },back = {},panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = { error("unexpected unlock") },trust = { _,_,_ -> },
            preview = false, identity = {},connection = Connection(host),covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        try {
            activity.get().setContent { LauncherTheme { Desktop(a,cfg.name) } }
            ui.waitForIdle()
            ui.onNodeWithText("VNC over SSH").assertDoesNotExist()
            ui.onNodeWithText("RDP over SSH").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Review private connection").assertDoesNotExist()
            press("VNC")
            ui.onNodeWithText("RDP over SSH").assertDoesNotExist()
            ui.onNodeWithText("VNC over SSH").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Review private connection").assertDoesNotExist()
            assertTrue(navigation.isEmpty())
            press("Connect to the saved SSH host first")
            assertEquals(listOf(Page.Overview),navigation)
            press("Manual connection")
            ui.onNodeWithText("VNC over SSH").assertDoesNotExist()
            ui.onNodeWithText("Copy address").performScrollTo().assertIsDisplayed()
            press("Manual connection")
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(2)[0].performTextReplacement("other.test")
            ui.waitForIdle()
            ui.onNodeWithText("For private viewing",substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Review private connection").assertDoesNotExist()
            ui.onNodeWithText("Connect to the saved SSH host first").assertDoesNotExist()
            assertNull(a.connection?.session)
            assertEquals(listOf(Page.Overview),navigation)
        } finally { activity.pause().stop().destroy() }
    }
}
