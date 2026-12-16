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

    private fun actions(workspace: String, connection: Connection?, go: (Page) -> Unit = {}, panel: () -> Unit = {}) =
        Actions(go = go,back = {},panel = panel,review = {},workspace = workspace,
            save = {},delete = {},unlock = { error("unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = connection,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})

    @Test fun manualAndUnverifiedProfilesCannotOpenThePrivateViewer() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val cfg = HostConfig("id","Demo","host.test",22u,"user","",true,true,30u,false)
        val host = Host(cfg.id,cfg.name,"","",false,config = cfg)
        val navigation = mutableListOf<Page>()
        val a = actions(cfg.id,Connection(host),go = { navigation += it })
        try {
            activity.get().setContent { LauncherTheme { Desktop(a,cfg.name) } }
            ui.waitForIdle()
            ui.onNodeWithText("Built-in VNC over SSH").assertDoesNotExist()
            ui.onNodeWithText("Built-in RDP over SSH").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Open built-in RDP").assertDoesNotExist()
            press("VNC")
            ui.onNodeWithText("Built-in RDP over SSH").assertDoesNotExist()
            ui.onNodeWithText("Built-in VNC over SSH").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Open built-in VNC").assertDoesNotExist()
            assertTrue(navigation.isEmpty())
            press("Verify and connect to this SSH host")
            assertEquals(listOf(Page.Overview),navigation)
            press("Copy address only")
            ui.onNodeWithText("Turn off Copy address only below",substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Open built-in VNC").assertDoesNotExist()
            ui.onNodeWithText("Choose an external viewer").assertDoesNotExist()
            ui.onNodeWithText("Copy address").performScrollTo().assertIsDisplayed()
            press("Copy address only")
            ui.onNodeWithText("Choose an external viewer").performScrollTo().assertIsDisplayed()
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(2)[0].performTextReplacement("other.test")
            ui.waitForIdle()
            ui.onNodeWithText("For private viewing",substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Open built-in VNC").assertDoesNotExist()
            ui.onNodeWithText("Verify and connect to this SSH host").assertDoesNotExist()
            assertNull(a.connection?.session)
            assertEquals(listOf(Page.Overview),navigation)
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun phoneWorkspaceShowsBuiltInPrerequisiteBeforeOptionalExternalViewer() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        var picker = 0
        val a = actions("phone",null,panel = { picker++ })
        try {
            activity.get().setContent { LauncherTheme { Desktop(a,"This phone") } }
            ui.onNodeWithText("Built-in RDP over SSH").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("No separate app is needed.",substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Open built-in RDP").assertDoesNotExist()
            assertEquals(0,picker)
            press("Choose an SSH host")
            assertEquals(1,picker)
            ui.onNodeWithText("Optional external viewer").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Choose an external viewer").performScrollTo().assertIsDisplayed()
        } finally { activity.pause().stop().destroy() }
    }
}
