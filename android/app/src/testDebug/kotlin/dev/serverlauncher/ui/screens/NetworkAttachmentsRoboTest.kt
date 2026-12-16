package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

/** A synthetic verified SSH session; the actual Docker UI never reaches a daemon in this test. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
class NetworkAttachmentsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Engine : Session(NoHandle) {
        val network = "ab".repeat(32)
        val member = "cd".repeat(32)
        @Volatile var attachmentReads = 0
        var result: List<PanelRow>? = listOf(PanelRow(member,"Fixture member","","192.0.2.9/24\n2001:db8::9/64",""))
        override fun connected() = true
        override fun retire() = Unit
        override suspend fun summary() = Summary("Test",0uL,null,null,1uL)
        override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = when (panel) {
            RemotePanel.ENGINE -> emptyList()
            RemotePanel.NETWORKS -> listOf(PanelRow(network,"Fixture bridge","bridge","",""))
            else -> error("Unexpected panel")
        }
        override suspend fun dockerDetail(view: DockerView, target: String, project: String): List<PanelRow> {
            assertEquals(network,target)
            assertEquals("",project)
            return when (view) {
                DockerView.NETWORK_INFO -> emptyList()
                DockerView.NETWORK_ATTACHMENTS -> {
                    attachmentReads++
                    result ?: throw RemoteException.Permission()
                }
                else -> error("Unexpected detail")
            }
        }
    }

    @Test fun onlySelectedNetworkCanShowReadOnlyRowsAndUnavailableIsNotEmpty() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val engine = Engine()
        val cfg = HostConfig("network-fixture","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val remote = Remote(cfg.address,22,cfg.user,"","–","–",true,"","SHA256:" + "A".repeat(43))
        val connection = Connection(Host(cfg.id,cfg.name,"","",false,remote,cfg))
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = connection,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        val inventory = ui.onNode(hasScrollToIndexAction())
        fun see(label: String) = inventory.performScrollToNode(hasText(label))
        fun press(label: String) {
            see(label)
            ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun waitFor(label: String) = ui.waitUntil(8_000) {
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            runBlocking { connection.load(refresh = true) { _, _ -> engine } }
            controller.get().setContent { LauncherTheme { Docker(a,cfg.name) } }
            ui.waitForIdle()
            assertEquals(0,engine.attachmentReads)
            ui.onNodeWithText("View attachments").assertDoesNotExist()
            press("Networks")
            press("Fixture bridge")
            assertEquals(0,engine.attachmentReads)
            press("View attachments")
            waitFor("1 of 1 shown")
            assertEquals(1,engine.attachmentReads)
            see("Fixture member")
            ui.onNodeWithText("Fixture member").assertHasNoClickAction()
            ui.onNodeWithText("192.0.2.9/24\n2001:db8::9/64").assertIsDisplayed()
            ui.onNodeWithText(engine.member).assertIsDisplayed()
            ui.onNodeWithContentDescription("Actions").assertDoesNotExist()
            val search = ui.onNodeWithContentDescription("Filter by name, ID or state")
            search.performTextReplacement("not found")
            see("No results for this selection.")
            val empty = "This Docker Engine reports no attached containers for this network."
            ui.onNodeWithText(empty).assertDoesNotExist()
            assertEquals(1,engine.attachmentReads)
            search.performTextReplacement("")
            ui.runOnIdle { engine.result = emptyList() }
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            waitFor(empty)
            assertEquals(2,engine.attachmentReads)
            ui.runOnIdle { engine.result = null }
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            waitFor("Network attachments unavailable")
            ui.onNodeWithText(empty).assertDoesNotExist()
            assertEquals(3,engine.attachmentReads)
        } finally {
            connection.close()
            controller.pause().stop().destroy()
        }
    }
}
