package dev.serverlauncher.ui.screens

import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.AndroidDocument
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
import uniffi.server_launcher_core.*

/** NoHandle fakes cannot connect to anything; no native credential or network access. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class VncPanelRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : DesktopViewer(NoHandle) {
        var retired = 0
        var clicks = 0
        var keys = 0
        val idle = CompletableDeferred<Unit>()
        val patch = byteArrayOf(1,2,3,-1)
        private var first = true
        override fun typingAvailable() = true
        override fun width(): UShort = 640u
        override fun height(): UShort = 480u
        override fun connected() = retired == 0
        override fun disconnect() { retired++ }
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) { idle.await(); return emptyList() }
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,patch))
        }
        override suspend fun click(x: UShort, y: UShort, button: UByte) {
            check(x.toInt() in 317..323 && y.toInt() in 237..243 && button.toInt() in listOf(1,3))
            clicks++
        }
        override suspend fun press(keysym: UInt) {
            check(keysym == 0xff0du)
            keys++
        }
    }

    private class Owner(private val opening: suspend () -> Unit = {}) : Session(NoHandle) {
        val peer = Peer()
        var calls = 0
        var mayControl = false
        lateinit var bytes: ByteArray
        override suspend fun openVnc(port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean): DesktopViewer {
            check(!clipboard)
            check(port == 5901u.toUShort() && password.size == 4)
            calls++
            mayControl = interactive
            bytes = password
            opening()
            return peer
        }
    }

    private fun press(text: String) {
        ui.onNode(hasText(text) and hasClickAction()).performClick()
        ui.waitForIdle()
    }

    @Test fun defaultViewOnlyDisconnectsOnPause() = exercise(false)
    @Test fun controlRequiresOptInAndStopsOnExit() = exercise(true)
    @Test fun reviewOnlyWithPreparedPngAndAbortedOnPause() = exercise(false,true)

    @Test fun refusedOrRetiredHandshakeDoesNotRetryOrKeepItsInput() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val refused = Owner { throw RemoteException.Permission() }
            val run = ViewerRun(scope,refused,5901u) { true }
            repeat(2) {
                val input = ByteArray(4) { 65 }
                run.startVnc(input,false)
                assertTrue(input.all { it == 0.toByte() })
            }
            assertEquals(1,refused.calls)
            assertEquals(R.string.vnc_rejected,run.failure)
            val pending = Owner { awaitCancellation() }
            val cancelled = ViewerRun(scope,pending,5901u) { true }
            cancelled.startVnc(ByteArray(4) { 65 },true)
            cancelled.close()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(pending.bytes.all { it == 0.toByte() })
            assertNull(cancelled.frame)
            val stale = Owner()
            val blocked = ViewerRun(scope,stale,5901u) { false }
            val bytes = ByteArray(4) { 65 }
            blocked.startVnc(bytes,false)
            assertEquals(0,stale.calls)
            assertTrue(bytes.all { it == 0.toByte() })
            assertEquals(R.string.vnc_offline,blocked.failure)
        } finally { scope.cancel() }
    }

    @Test fun idleFrameAlsoChecksWhetherTheSshWorkspaceWasRetired() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var valid = true
        val ssh = Owner()
        val run = ViewerRun(scope,ssh,5901u) { valid }
        try {
            run.startVnc(ByteArray(4) { 65 },true)
            ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); run.frame?.revision == 1 }
            valid = false
            run.key(0xff0du)
            ssh.peer.idle.complete(Unit)
            ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); run.frame == null }
            assertEquals(0,ssh.peer.keys)
            assertEquals(1,ssh.peer.retired)
            assertEquals(R.string.vnc_offline,run.failure)
        } finally { run.close(); scope.cancel() }
    }

    private fun exercise(interactive: Boolean, png: Boolean = false) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val ssh = Owner()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val destination = if (png) AndroidDocument(Uri.parse("content://pick/document/1"),"review.png",0u) else null
        val run = ViewerRun(scope,ssh,5901u,destination) { true }
        val log = mutableListOf<ActivityResultCode>()
        var open by mutableStateOf(true)
        try {
            activity.setContent {
                LauncherTheme {
                    if (open) VncPanel(run,"host.test:22 · user","Synthetic fingerprint",
                        { log += it }) { open = false }
                }
            }
            ui.waitForIdle()
            assertTrue(activity.window.attributes.flags and FLAG_SECURE != 0)
            ui.onNodeWithText("Remote loopback · 127.0.0.1:5901",substring = true).assertExists()
            ui.onNode(hasText("Connect view only") and hasClickAction()).assertIsNotEnabled()
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).performTextInput("demo")
            if (interactive) press("Allow input")
            assertEquals(0,ssh.calls)
            press(if (interactive) "Connect with input" else "Connect view only")
            ui.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                run.frame?.revision == 1 && ssh.peer.patch.all { it == 0.toByte() }
            }
            ui.waitForIdle()
            assertEquals(1,ssh.calls)
            assertTrue(ssh.bytes.all { it == 0.toByte() })
            assertEquals(interactive,ssh.mayControl)
            assertEquals(listOf(ActivityResultCode.Started,ActivityResultCode.Success),log)
            val image = checkNotNull(run.frame).image.asAndroidBitmap()
            assertEquals(0xff030201.toInt(),image.getPixel(0,0))
            press("Zoom 2×")
            press("Zoom 4×")
            press("Fit screen")
            assertSame(image,run.frame?.image?.asAndroidBitmap())
            val screen = ui.onNodeWithContentDescription("Remote VNC screen").assertIsDisplayed()
            screen.performTouchInput { click(center) }
            ui.waitForIdle()
            if (interactive) {
                screen.performTouchInput { longClick(center) }
                ui.waitForIdle()
                // Keep the existing named keys reachable in the compact, unscrolled row.
                ui.onNode(hasText("Enter") and hasClickAction())
                    .assertIsDisplayed().assertIsEnabled().performClick()
                ui.waitForIdle()
                assertEquals(2,ssh.peer.clicks)
                assertEquals(1,ssh.peer.keys)
                press("Disconnect")
            } else {
                ui.onNodeWithText("Enter").assertDoesNotExist()
                ui.onNodeWithText("Send keys").assertDoesNotExist()
                run.key(0xff0du)
                assertEquals(0,ssh.peer.clicks)
                assertEquals(0,ssh.peer.keys)
                if (png) {
                    press("Review PNG")
                    ui.onNodeWithContentDescription("Frozen remote frame").assertIsDisplayed()
                    ui.onNodeWithText("review.png",substring = true).assertExists()
                    ui.onNodeWithText("Save PNG").assertIsDisplayed()
                    ui.onNodeWithContentDescription("Remote VNC screen").assertDoesNotExist()
                    press("Discard frame")
                    ui.onNodeWithContentDescription("Remote VNC screen").assertIsDisplayed()
                    assertEquals(0xff030201.toInt(),image.getPixel(0,0))
                    press("Review PNG")
                    assertTrue(activity.window.attributes.flags and FLAG_SECURE != 0)
                } else ui.onNodeWithText("Review PNG").assertDoesNotExist()
                owner.pause()
                ui.waitForIdle()
                ui.onNodeWithText("Save PNG").assertDoesNotExist()
            }
            assertFalse(open)
            assertNull(run.frame)
            assertEquals(1,ssh.peer.retired)
            assertTrue(ssh.peer.uniffiIsDestroyed)
            assertEquals(Color.BLACK,image.getPixel(0,0))
            run.click(320u,240u,1u)
            run.key(0xff0du)
            assertEquals(if (interactive) 2 else 0,ssh.peer.clicks)
            assertEquals(if (interactive) 1 else 0,ssh.peer.keys)
        } finally {
            run.close()
            scope.cancel()
            if (interactive) owner.pause()
            owner.stop().destroy()
        }
    }
}
