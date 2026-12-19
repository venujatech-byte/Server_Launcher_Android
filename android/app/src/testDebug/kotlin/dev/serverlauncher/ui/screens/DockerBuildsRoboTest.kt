package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h920dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerBuildsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun filteredRowsOpenTheActualReceiptAndSessionLossClearsTheView() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val tracked = mutableStateOf(true)
        val failed = EngineJob(EngineChange.Build, 3, ExecutionOutput(exitCode = 1), "test:failed")
        val unknown = EngineJob(EngineChange.Build, 2, ExecutionOutput(), "test:unknown")
        val pull = EngineJob(EngineChange.Pull, 1, ExecutionOutput(exitCode = 0), "test:pull")
        var opened: EngineJob? = null
        var newBuild = 0
        var allJobs = 0
        try {
            owner.get().setContent {
                LauncherTheme {
                    DockerBuilds("Device", tracked.value, listOf(failed, unknown, pull),
                        { opened = it }, { allJobs++ }, { newBuild++ }, {}, {}, {})
                }
            }
            ui.onNodeWithText("test:pull").assertDoesNotExist()
            // Unknown is also a badge: the filter is the first clickable node with that label.
            ui.onAllNodes(hasText("Unknown") and hasClickAction()).onFirst().performClick()
            ui.onNodeWithText("test:failed").assertDoesNotExist()
            ui.onNodeWithText("test:unknown").performScrollTo().performClick()
            ui.runOnIdle { assertSame(unknown, opened) }
            ui.onNodeWithText("All jobs").performScrollTo().performClick()
            ui.onNodeWithText("New build").performClick()
            ui.runOnIdle {
                assertEquals(1, allJobs)
                assertEquals(1, newBuild)
                tracked.value = false
            }
            ui.onNodeWithText("test:unknown").assertDoesNotExist()
            ui.onNodeWithText("New build").assertIsNotEnabled()
            ui.onNodeWithText("No results from a current SSH session.").assertExists()
        } finally {
            owner.pause().stop().destroy()
        }
    }
}
