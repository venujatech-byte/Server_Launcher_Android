package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SftpToolbarRoboTest {
    @get:Rule val ui = createComposeRule()

    @Test fun narrowExplorerKeepsAllEditingToolsVisibleWithAccessibleNames() = toolbar(288,true)

    @Test fun wideExplorerKeepsTheSameActionsInOneRow() = toolbar(358,false)

    private fun toolbar(width: Int,wraps: Boolean) {
        val activated = mutableListOf<ExplorerAction>()
        lateinit var disabledDelete: String
        lateinit var labels: List<String>
        ui.setContent {
            val actions = listOf(ExplorerAction.Folder,ExplorerAction.Upload,ExplorerAction.Copy,
                ExplorerAction.Cut,ExplorerAction.Paste,ExplorerAction.Rename)
            labels = actions.map { stringResource(it.label) }
            disabledDelete = stringResource(R.string.explorer_delete_unavailable)
            Box(Modifier.width(width.dp)) {
                FileExplorerToolbar(can = { it != ExplorerAction.Delete && it != ExplorerAction.Paste }) {
                    activated += it
                }
            }
        }
        ui.waitForIdle()
        val buttons = (labels + disabledDelete).map { ui.onNodeWithContentDescription(it).assertIsDisplayed() }
        val boxes = buttons.map { it.fetchSemanticsNode().boundsInRoot }
        for (box in boxes) check(box.width >= 47.5f && box.height >= 47.5f)
        check(boxes.drop(2).zipWithNext().all { (left,right) -> left.right <= right.left })
        if (wraps) check(boxes.take(2).all { it.bottom <= boxes[2].top })
        else check(boxes.all { it.center.y == boxes[0].center.y })
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).assertCountEquals(0)
        ui.onNodeWithText(labels[2]).assertDoesNotExist() // Copy is icon-only, but spoken.
        buttons[4].assertIsNotEnabled()
        buttons[6].assertIsNotEnabled()
        buttons[2].assertIsEnabled().performClick()
        buttons[5].assertIsEnabled().performClick()
        ui.runOnIdle { assertEquals(listOf(ExplorerAction.Copy,ExplorerAction.Rename),activated) }
    }
}
