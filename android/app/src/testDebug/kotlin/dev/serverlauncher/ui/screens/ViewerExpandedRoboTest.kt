package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpSize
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
import org.robolectric.shadows.ShadowDialog
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36],qualifiers = "en-rUS-w640dp-h320dp-land-mdpi",fontScale = 1.5f)
class ViewerExpandedRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun rdpExpansionGivesTheFrameMoreRoomAndBackRestoresFreshControl() = openAndExpand(rdp = true)
    @Test fun vncViewOnlyStaysViewOnlyAfterExpansionAndCanStillDisconnect() = openAndExpand(rdp = false)

    private fun openAndExpand(rdp: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val activity = owner.get()
        val events = mutableListOf<String>()
        var opens = 0
        var disconnects = 0
        val peer = object : DesktopViewer(NoHandle) {
            override fun width(): UShort = 1280u
            override fun height(): UShort = 720u
            override fun connected() = disconnects == 0
            override fun disconnect() { disconnects++ }
            override fun typingAvailable() = false
            override suspend fun nextFrame(): List<DesktopRect> = awaitCancellation()
            override suspend fun press(keysym: UInt) { events += "key:$keysym" }
            override suspend fun click(x: UShort, y: UShort, button: UByte) { events += "click" }
        }
        val ssh = object : Session(NoHandle) {
            override suspend fun openVnc(
                port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
            ): DesktopViewer {
                check(!interactive && !clipboard)
                opens++
                return peer
            }
            override suspend fun openRdp(
                expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
                height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean,
                audio: Boolean, sharedFile: ByteArray?, imageMode: RdpImageMode,
            ): DesktopViewer {
                check(width == 1280.toUShort() && height == 720.toUShort() && interactive && security == RdpSecurity.NLA && !clipboard && !audio &&
                    sharedFile == null && imageMode == RdpImageMode.OFF)
                opens++
                return peer
            }
        }
        val run = ViewerRun(scope,ssh,if (rdp) 3389u else 5901u) { true }
        val display = activity.getString(if (rdp) R.string.rdp_display else R.string.vnc_display)
        val expanded = activity.getString(R.string.viewer_expanded_display_label,display)
        val entry = activity.getString(R.string.viewer_expand_display)
        val exit = activity.getString(R.string.viewer_exit_expanded)
        val disconnect = activity.getString(R.string.vnc_disconnect)
        try {
            activity.setContent {
                LauncherTheme { ViewerPanel(run,"Desktop",display,"demo:22",{}, {}) {} }
            }
            ui.waitForIdle()
            viewerWindowFocus(true)
            lateinit var original: ViewerFrame
            ui.runOnIdle {
                if (rdp) run.startRdp(ByteArray(32) { 7 },"demo",byteArrayOf(65),
                    RdpSize.Wide,true,RdpSecurity.NLA)
                else run.startVnc(byteArrayOf(65),control = false)
                original = checkNotNull(run.frame)
                original.paint(listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1))))
            }
            val normalView = ui.onNodeWithContentDescription(display)
            val startBounds = normalView.getUnclippedBoundsInRoot()
            val oldEsc = if (rdp) ui.onNodeWithText("Esc").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action else null
            val oldEnter = ui.onNodeWithText(entry).assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action
            ui.onNodeWithText(entry).performClick()
            val canvas = ui.onNodeWithContentDescription(expanded).assertIsDisplayed()
            val larger = canvas.getUnclippedBoundsInRoot()
            assertTrue(larger.height > startBounds.height)
            assertTrue(larger.width > startBounds.width)
            val exitButton = ui.onNodeWithText(exit).assertIsDisplayed()
            val disconnectButton = ui.onNodeWithText(disconnect).assertIsDisplayed()
            assertTrue(exitButton.getUnclippedBoundsInRoot().bottom <= larger.top)
            assertTrue(disconnectButton.getUnclippedBoundsInRoot().bottom <= larger.top)
            ui.onNodeWithText("Esc").assertDoesNotExist()
            canvas.performTouchInput { click(center); longClick(Offset(center.x/2,center.y/2)) }
            ui.runOnIdle {
                oldEsc?.invoke()
                assertTrue(events.isEmpty())
                assertEquals(1,opens)
                assertSame(original,run.frame)
                checkNotNull(ShadowDialog.getLatestDialog()).onBackPressed()
            }
            normalView.assertIsDisplayed()
            ui.runOnIdle {
                oldEnter?.invoke()
                oldEsc?.invoke()
                assertTrue(events.isEmpty())
                assertEquals(0,disconnects)
                assertSame(original,run.frame)
            }
            normalView.assertIsDisplayed()
            if (rdp) ui.onNodeWithText("Esc").performClick()
            else ui.onNodeWithText("Esc").assertDoesNotExist()
            ui.runOnIdle { assertEquals(if (rdp) listOf("key:65307") else emptyList<String>(),events) }
            ui.onNodeWithText(entry).performClick()
            ui.onNodeWithText(exit).performClick()
            normalView.assertIsDisplayed()
            ui.onNodeWithText(entry).performClick()
            ui.onNodeWithText(disconnect).performClick()
            ui.runOnIdle {
                assertEquals(1,opens)
                assertEquals(1,disconnects)
                assertNull(run.frame)
            }
        } finally {
            run.close()
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }
}
