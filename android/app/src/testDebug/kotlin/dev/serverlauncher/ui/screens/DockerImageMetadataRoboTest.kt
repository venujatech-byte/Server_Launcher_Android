package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class DockerImageMetadataRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun localMetadataDoesNotReadUntilExplicitlyOpenedFromTheSelectedImage() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val id = "sha256:" + "a".repeat(64)
        var reads = 0
        val engine = object : Session(NoHandle) {
            override fun connected() = !uniffiIsDestroyed
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = when (panel) {
                RemotePanel.ENGINE -> emptyList()
                RemotePanel.IMAGES -> listOf(PanelRow(id,"frontend:dev","82MB","",""))
                else -> error("Unexpected panel")
            }
            override suspend fun dockerDetail(view: DockerView, target: String, project: String): List<PanelRow> {
                assertEquals(id,target)
                assertEquals("",project)
                return when (view) {
                    DockerView.IMAGE_INFO -> emptyList()
                    DockerView.IMAGE_METADATA -> {
                        reads++
                        listOf(PanelRow("port:0","Image-declared port","80 / TCP","",""))
                    }
                    else -> error("Unexpected Docker query")
                }
            }
        }
        val config = HostConfig("image-metadata","Fixture","fixture.invalid",22u,"test","",true,false,30u,true)
        val info = Remote(config.address,22,config.user,"","–","–",true,"","SHA256:" + "A".repeat(43))
        val connection = Connection(Host(config.id,config.name,"","",false,info,config))
        val actions = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},connection = connection,
            covered = false,recent = emptyList(),record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },
            openServer = {},preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        val list = ui.onNode(hasScrollToIndexAction())
        fun press(label: String) {
            list.performScrollToNode(hasText(label))
            ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        try {
            runBlocking { connection.load(refresh = true) { _,_ -> engine } }
            activity.setContent { LauncherTheme { Docker(actions,config.name) } }
            press("Images")
            press("frontend:dev")
            assertEquals(0,reads)
            press("Local image metadata")
            list.performScrollToNode(hasText("80 / TCP"))
            ui.onNodeWithText("80 / TCP").assertIsDisplayed()
            assertEquals(1,reads)
            ui.onNodeWithContentDescription("Docker actions").assertDoesNotExist()
            ui.onNodeWithText("Published ports").assertDoesNotExist()
        } finally {
            connection.close()
            controller.pause().stop().destroy()
        }
    }
}
