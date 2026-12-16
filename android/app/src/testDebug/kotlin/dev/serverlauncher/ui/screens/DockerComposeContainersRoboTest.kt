package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** Actual Docker route, with no native transport/daemon operations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h700dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerComposeContainersRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Engine : Session(NoHandle) {
        val id = "ab".repeat(32)
        val requests = mutableListOf<Triple<DockerView,String,String>>()
        var answer: List<PanelRow>? = listOf(PanelRow(id,"fixture-web","not displayed","not displayed","running"))
        var delayed: CompletableDeferred<List<PanelRow>>? = null
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Test",0uL,null,null,1uL)
        override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
            assertEquals("",target)
            return when (panel) {
                RemotePanel.ENGINE -> emptyList()
                RemotePanel.COMPOSE -> listOf(
                    PanelRow("fixture","fixture","Compose","directory/one.yaml,directory/two.yaml","running(1)"),
                    PanelRow("directory/bad.yml","directory/bad.yml","Compose","not a label","")
                )
                else -> error("Unexpected panel")
            }
        }

        override suspend fun dockerDetail(view: DockerView, target: String, project: String): List<PanelRow> {
            val request = Triple(view,target,project)
            assertEquals(Triple(DockerView.COMPOSE_PROJECT_CONTAINERS,"fixture",""),request)
            requests += request
            delayed?.let { return withContext(NonCancellable) { it.await() } }
            return answer ?: throw RemoteException.Failed()
        }
    }

    @Test fun exactProjectLabelReadIsExplicitAndEmptyFilteredErrorAndLateResultsDiffer() {
        val app = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = app.get()
        val engine = Engine()
        val cfg = HostConfig("compose-fixture","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val remote = Remote(cfg.address,22,cfg.user,"","–","–",true,"","SHA256:" + "A".repeat(43))
        val connection = Connection(Host(cfg.id,cfg.name,"","",false,remote,cfg))
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = connection,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        val list = ui.onNode(hasScrollToIndexAction())
        val read = "Containers with this project label"
        val empty = "This Docker Engine reports no containers with this project label."
        fun see(text: String) { list.performScrollToNode(hasText(text)) }
        fun press(text: String) {
            see(text)
            ui.onNode(hasText(text) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun focus(focused: Boolean) {
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent))
                .callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        try {
            runBlocking { connection.load(refresh = true) { _, _ -> engine } }
            activity.setContent { LauncherTheme { Docker(a,cfg.name) } }
            focus(true)
            press("Compose projects")
            see("directory/bad.yml")
            ui.onNodeWithText("directory/bad.yml").assertHasNoClickAction()
            assertTrue(engine.requests.isEmpty())
            press("fixture")
            assertTrue(engine.requests.isEmpty())
            ui.onNodeWithText("Containers from other Compose files", substring = true).assertExists()
            ui.onNodeWithText("does not verify which file deployed", substring = true).assertExists()
            ui.onNodeWithText("directory/one.yaml,directory/two.yaml").assertDoesNotExist()
            ui.onNodeWithContentDescription("Actions").assertDoesNotExist()
            ui.onNodeWithContentDescription("Refresh Docker data").assertDoesNotExist()

            press(read)
            see("fixture-web")
            ui.onNodeWithText("fixture-web").assertHasNoClickAction()
            ui.onNodeWithText(engine.id).assertIsDisplayed()
            ui.onNodeWithText("running").assertIsDisplayed()
            ui.onNodeWithText("not displayed").assertDoesNotExist()
            ui.onNodeWithContentDescription("Filter by name, ID or state").performTextReplacement("not displayed")
            see("No results for this selection.")
            ui.onNodeWithText(empty).assertDoesNotExist()
            assertEquals(1,engine.requests.size)

            focus(false)
            focus(true)
            assertEquals(1,engine.requests.size)
            ui.runOnIdle { engine.answer = emptyList() }
            press(read)
            see(empty)
            assertEquals(2,engine.requests.size)

            focus(false)
            focus(true)
            ui.runOnIdle { engine.answer = null }
            press(read)
            see("Project label snapshot unavailable")
            ui.onNodeWithText(empty).assertDoesNotExist()
            ui.onNodeWithText(read).assertDoesNotExist()
            assertEquals(3,engine.requests.size)

            focus(false)
            focus(true)
            val delayed = CompletableDeferred<List<PanelRow>>()
            ui.runOnIdle { engine.delayed = delayed }
            press(read)
            assertEquals(4,engine.requests.size)
            focus(false)
            focus(true)
            ui.runOnIdle { delayed.complete(listOf(PanelRow(engine.id,"late result","","","running"))) }
            ui.waitForIdle()
            ui.onNodeWithText("late result").assertDoesNotExist()
            ui.onNodeWithText(read).assertExists()
            assertEquals(4,engine.requests.size)
        } finally {
            engine.delayed?.complete(emptyList())
            app.pause().stop().destroy()
            connection.close()
        }
    }
}
