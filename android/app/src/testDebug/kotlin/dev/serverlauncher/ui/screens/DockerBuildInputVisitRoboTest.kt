package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.*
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h920dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerBuildInputVisitRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun snapshot(body: String) = DockerBuildInputs(
        DockerBuildInput(DockerBuildInputState.READABLE, body),
        DockerBuildInput(DockerBuildInputState.READABLE, ".env\n"),
        DockerBuildInput(DockerBuildInputState.MISSING, null),
        listOf("Dockerfile","src"), false,
    )

    private class Peer : Session(NoHandle) {
        val folders = mutableListOf<String>()
        var prepares = 0
        val replies = List(2) { CompletableDeferred<DockerBuildInputs>() }
        override fun connected() = true
        override fun retire() = Unit
        override suspend fun summary() = Summary("Fixture Linux",0uL,null,null,1uL)
        override suspend fun previewDraftDockerInputs(folder: String): DockerBuildInputs {
            folders += folder
            return withContext(NonCancellable) { replies[folders.lastIndex].await() }
        }
        override fun prepareDockerPlan(action: DockerPlan, target: String, value: String,
            options: ContainerOptions?): ReviewedTask? {
            prepares++
            return null
        }
    }

    @Test fun previewReadsOnlyTheExactDraftOnRequestAndNeverEntersBuildReview() {
        val seen = VaultLease.owners.state.value
        val vault = VaultLease.owners.claim(seen).also { check(it != 0L) }
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val host = HostConfig("build-inputs-fixture","Fixture host","engine.invalid",22u,"tester","",true,false,30u,true)
        val info = Remote(host.address,22,host.user,"","","",true,"","SHA256:" + "A".repeat(43))
        fun connection(peer: Peer) = Connection(Host(host.id,host.name,"","",false,info,host)).also {
            runBlocking { it.load(refresh = true) { _, _ -> peer } }
        }
        fun actions(connection: Connection) = Actions(go = {},back = {},panel = {},review = {},
            workspace = host.id,save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,
            identity = {},connection = connection,covered = false,recent = emptyList(),record = {},integration = null,
            servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},preferences = LauncherPreferences(null),
            lock = {},canRestore = false,restored = {})
        val first = Peer()
        val next = Peer()
        val owned = connection(first)
        val replacement = connection(next)
        val active = mutableStateOf(actions(owned))
        fun s(id: Int) = activity.getString(id)
        fun press(id: Int) = ui.onNode(hasText(s(id)) and hasClickAction()).performClick()
        val folder = ui.onNodeWithContentDescription(s(R.string.engine_directory))
        val tag = ui.onNodeWithContentDescription(s(R.string.engine_tag_name))
        try {
            activity.setContent {
                LauncherTheme {
                    DockerBuildForm(active.value,host.name,{}, { _, _, _ -> error("No build was requested") })
                }
            }
            ui.runOnIdle {
                Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            }
            shadowOf(Looper.getMainLooper()).idle()
            folder.performTextReplacement("/srv/demo")
            ui.onNode(hasText(s(R.string.engine_review_build_files)) and hasClickAction()).assertDoesNotExist()
            folder.performTextReplacement("projects/demo")
            tag.performTextReplacement("demo:release")
            press(R.string.engine_review_build_files)
            ui.waitForIdle()
            assertTrue(first.folders.isEmpty())
            press(R.string.project_build_inputs_read)
            ui.waitUntil(5_000) { first.folders.size == 1 }
            assertEquals(listOf("projects/demo"),first.folders)
            ui.runOnIdle { first.replies[0].complete(snapshot("FROM fixture/demo\n")) }
            ui.waitUntil(5_000) { ui.onNodeWithText("FROM fixture/demo",substring = true).isDisplayed() }
            press(R.string.project_build_inputs_ignore)
            ui.onNodeWithText(".env",substring = true).assertExists()
            press(R.string.project_build_inputs_context)
            ui.onNodeWithText("src").assertExists()
            ui.onNodeWithText(s(R.string.project_build_inputs_context_note)).assertExists()
            ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            folder.assertTextEquals("projects/demo")
            tag.assertTextEquals("demo:release")
            folder.performTextReplacement("projects/after")
            press(R.string.engine_review_build_files)
            ui.onNodeWithText("FROM fixture/demo",substring = true).assertDoesNotExist()
            press(R.string.project_build_inputs_read)
            ui.waitUntil(5_000) { first.folders.size == 2 }
            ui.runOnIdle { active.value = actions(replacement) }
            ui.waitForIdle()
            ui.runOnIdle { first.replies[1].complete(snapshot("FROM retired\n")) }
            ui.waitForIdle()
            ui.onNodeWithText(s(R.string.project_build_inputs_unavailable)).assertExists()
            ui.onNodeWithText("FROM fixture/demo",substring = true).assertDoesNotExist()
            ui.onNodeWithText("FROM retired",substring = true).assertDoesNotExist()
            assertEquals(listOf("projects/demo","projects/after"),first.folders)
            assertTrue(next.folders.isEmpty())
            assertEquals(0,first.prepares + next.prepares)
        } finally {
            (first.replies + next.replies).forEach { it.complete(snapshot("FROM retired\n")) }
            owned.close()
            replacement.close()
            controller.pause().stop().destroy()
            if (VaultLease.owners.beginClose(vault)) VaultLease.owners.closed(vault)
        }
    }
}
