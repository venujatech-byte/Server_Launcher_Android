package dev.serverlauncher.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActiveTransferCardRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun compactAndFullCardsNeverShowOneHundredBeforeConfirmationOrWhileStopping() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val start = TransferRow("fixture.bin",TransferType.Upload,1024u,done = 512u)
        var task by mutableStateOf(start)
        var compact by mutableStateOf(false)
        var cancelled = 0
        val indeterminate = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo.Indeterminate)
        fun progress(value: Int) = ui.onNodeWithText(activity.getString(R.string.explorer_percent,value))
        fun label(id: Int) = ui.onNodeWithText(activity.getString(id),substring = true)
        try {
            activity.setContent { LauncherTheme {
                if (compact) FileExplorerTransfer(task) {} else ActiveTransfer(task) { cancelled++ }
            } }
            for (summary in listOf(false,true)) {
                ui.runOnIdle { compact = summary; task = start }
                progress(50).assertIsDisplayed()
                ui.runOnIdle { task = start.copy(done = 1024u) }
                label(R.string.file_transfer_confirming).assertIsDisplayed()
                ui.onNode(indeterminate).assertIsDisplayed()
                progress(100).assertDoesNotExist()
                if (!summary) label(R.string.file_transfer_cancel).assertIsEnabled().performClick()
                ui.runOnIdle { task = task.copy(stopRequested = true) }
                label(R.string.file_transfer_stopping).assertIsDisplayed()
                label(R.string.file_transfer_confirming).assertDoesNotExist()
                ui.onNode(indeterminate).assertIsDisplayed()
                progress(100).assertDoesNotExist()
                if (!summary) label(R.string.file_transfer_cancel).assertIsNotEnabled()
            }
            assertEquals(1,cancelled)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
