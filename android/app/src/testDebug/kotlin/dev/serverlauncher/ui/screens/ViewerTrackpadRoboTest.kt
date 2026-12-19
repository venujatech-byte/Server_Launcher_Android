package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.*
import org.junit.Assert.*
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
@Config(sdk = [36],qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
class ViewerTrackpadRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun padMovesWithoutClickAndIsClosedByLossOfTheExactWindow() = checkPad(control = true)
    @Test fun viewOnlyDoesNotExposeAMotionPad() = checkPad(control = false)

    private fun checkPad(control: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val moves = mutableListOf<ViewerPointerPoint>()
        var clicks = 0
        val peer = object : DesktopViewer(NoHandle) {
            override fun width(): UShort = 640u
            override fun height(): UShort = 480u
            override fun connected() = true
            override fun disconnect() {}
            override fun typingAvailable() = false
            override suspend fun nextFrame(): List<DesktopRect> = awaitCancellation()
            override suspend fun movePointer(x: UShort, y: UShort) { moves += ViewerPointerPoint(x,y) }
            override suspend fun click(x: UShort, y: UShort, button: UByte) { clicks++ }
        }
        val ssh = object : Session(NoHandle) {
            override suspend fun openVnc(
                port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
            ): DesktopViewer {
                check(interactive == control && !clipboard)
                return peer
            }
        }
        val run = ViewerRun(scope,ssh,5901u) { true }
        val button = activity.getString(R.string.viewer_trackpad)
        val padLabel = activity.getString(R.string.viewer_trackpad_label)
        val frameLabel = activity.getString(R.string.vnc_display)
        try {
            activity.setContent { LauncherTheme { VncPanel(run,"demo:22","verified",{}) {} } }
            ui.waitForIdle()
            viewerWindowFocus(true)
            ui.runOnIdle {
                run.startVnc(byteArrayOf(65),control = control)
                checkNotNull(run.frame).paint(listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1))))
            }
            val entry = ui.onNodeWithText(button)
            val screen = ui.onNodeWithContentDescription(frameLabel).assertIsDisplayed()
            val pad = ui.onNodeWithContentDescription(padLabel)
            if (!control) {
                entry.assertDoesNotExist()
                screen.performTouchInput { click(center) }
                ui.runOnIdle { assertTrue(moves.isEmpty()); assertEquals(0,clicks) }
                return
            }
            entry.assertIsEnabled().performClick()
            pad.assertIsDisplayed().performTouchInput { click(center) }
            screen.performTouchInput { click(center); longClick(center) }
            ui.runOnIdle { assertTrue(moves.isEmpty()); assertEquals(0,clicks) }
            pad.performTouchInput { swipe(center,Offset(center.x + 50f,center.y),200L) }
            ui.runOnIdle {
                assertTrue(moves.isNotEmpty())
                assertTrue(moves.all { it.x.toInt() in 321..639 && it.y == 240.toUShort() })
                assertEquals(0,clicks)
            }
            val sent = moves.size
            viewerWindowFocus(false)
            pad.assertDoesNotExist()
            ui.runOnIdle { assertNotNull(run.frame) }
            viewerWindowFocus(true)
            pad.assertDoesNotExist()
            ui.runOnIdle { assertEquals(sent,moves.size); assertEquals(0,clicks) }
            screen.performTouchInput { click(center) }
            ui.runOnIdle { assertEquals(sent,moves.size); assertEquals(1,clicks) }
        } finally {
            run.close()
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }
}
