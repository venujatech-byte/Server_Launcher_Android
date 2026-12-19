package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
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
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class DockerPullImageRecheckRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun successfulBuildOpensOnlyTheLatestCheckedIdAndRetiresLateImageDetails() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val tag = "registry.example:5000/team/demo:release"
        val receipt = EngineJob(EngineChange.Build, 1L, ExecutionOutput(exitCode = 0), reviewedBuildTag = tag)
        val originalId = "sha256:" + "a".repeat(64)
        val movedId = "sha256:" + "b".repeat(64)
        val receiptOwner = mutableStateOf(true)
        val held = CompletableDeferred<Unit>()
        var tagReads = 0
        val ids = mutableListOf<String>()
        fun row(name: String, value: String) = PanelRow(name, name, value, "", "")
        val owner = object : Session(NoHandle) {
            override suspend fun checkDockerBuildImage(tag: String): String {
                assertEquals(receipt.successfulBuildImageTag, tag)
                return if (++tagReads == 1) originalId else movedId
            }

            override suspend fun inspectCheckedBuildImage(target: String): List<PanelRow> {
                ids += target
                return when (ids.size) {
                    1 -> listOf(row("Id", movedId), row("Size", "wrong image size"))
                    2 -> listOf(row("Id", originalId), row("Size", "12345"), row("Env", "not allowed"))
                    3 -> withContext(NonCancellable) {
                        held.await()
                        listOf(row("Id", movedId), row("Size", "late image size"))
                    }
                    else -> error("Unexpected detail read or retry")
                }
            }
        }
        fun s(res: Int) = activity.getString(res)
        val check = ui.onNode(hasText(s(R.string.engine_check_current_build_tag)) and hasClickAction())
        val view = ui.onNode(hasText(s(R.string.engine_view_current_build_image)) and hasClickAction())
        try {
            activity.setContent {
                LauncherTheme {
                    Column {
                        DockerImageTagCheck(checkNotNull(receipt.successfulBuildImageTag), owner,
                            pull = false, successfulBuild = true) { receiptOwner.value }
                    }
                }
            }
            ui.runOnIdle {
                val root = checkNotNull(activity.window.decorView.parent)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, tagReads)
            view.assertDoesNotExist()
            ui.onNodeWithText(s(R.string.engine_successful_build_image_note)).assertIsDisplayed()
            check.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText(originalId).isDisplayed() }
            assertTrue(ids.isEmpty())

            view.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText(s(R.string.engine_current_build_image_unavailable)).isDisplayed() }
            ui.onNodeWithText("wrong image size").assertDoesNotExist()
            view.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText("12345").isDisplayed() }
            ui.onNodeWithText("not allowed").assertDoesNotExist()

            check.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText(movedId).isDisplayed() }
            ui.onNodeWithText("12345").assertDoesNotExist()
            view.performClick()
            ui.waitUntil(5_000) { ids.size == 3 }
            assertEquals(listOf(originalId, originalId, movedId), ids)
            ui.runOnIdle { receiptOwner.value = false }
            held.complete(Unit)
            ui.waitForIdle()
            ui.onNodeWithText("late image size").assertDoesNotExist()
            view.assertDoesNotExist()
            assertEquals(0L, receipt.result.exitCode ?: -1L)
        } finally {
            held.complete(Unit)
            controller.pause().stop().destroy()
        }
    }

    @Test fun exactPullTagIsObservedOnItsOriginalEngineButCannotChangeTheOutcome() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val tag = "registry.example:5000/team/demo:next"
        val receipt = EngineJob(EngineChange.Pull,1L,ExecutionOutput(),reviewedPullTag = tag)
        val present = "sha256:" + "a".repeat(64)
        val delayed = "sha256:" + "b".repeat(64)
        val held = CompletableDeferred<Unit>()
        var reads = 0
        val owner = object : Session(NoHandle) {
            override suspend fun checkDockerBuildImage(tag: String): String {
                assertEquals(receipt.reviewedPullTag,tag)
                return when (++reads) {
                    1 -> present
                    2 -> error("No supported local image")
                    3 -> withContext(NonCancellable) { held.await(); delayed }
                    else -> error("Unexpected read or retry")
                }
            }
        }
        val different = object : Session(NoHandle) {
            override suspend fun checkDockerBuildImage(tag: String): String =
                error("The other authenticated engine must never receive this receipt's request")
        }
        val active = mutableStateOf<Session>(owner)
        fun s(resource: Int) = activity.getString(resource)
        val recheck = ui.onNode(hasText(s(R.string.engine_build_recheck)) and hasClickAction())
        try {
            activity.setContent {
                LauncherTheme {
                    Column {
                        DockerImageTagCheck(checkNotNull(receipt.uncertainImageTag),owner,pull = true) {
                            active.value === owner
                        }
                    }
                }
            }
            ui.runOnIdle {
                val root = checkNotNull(activity.window.decorView.parent)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0,reads)
            ui.onNodeWithText(s(R.string.engine_pull_recheck_note)).assertIsDisplayed()
            recheck.assertIsEnabled().performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText(present).isDisplayed() }
            assertNull(receipt.result.exitCode)

            recheck.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText(s(R.string.engine_build_recheck_unavailable)).isDisplayed() }
            ui.onNodeWithText(present).assertDoesNotExist()
            assertEquals(2,reads)
            assertNull(receipt.result.exitCode)

            recheck.performClick()
            ui.waitUntil(5_000) { reads == 3 }
            ui.runOnIdle { active.value = different }
            held.complete(Unit)
            ui.waitForIdle()
            ui.onNodeWithText(delayed).assertDoesNotExist()
            recheck.assertDoesNotExist()
            assertEquals(3,reads)
            assertNull(receipt.result.exitCode)
        } finally {
            held.complete(Unit)
            controller.pause().stop().destroy()
        }
    }
}
