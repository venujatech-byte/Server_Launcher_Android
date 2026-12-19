package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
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
import org.robolectric.shadows.ShadowDialog
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class ViewerTextRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : DesktopViewer(NoHandle) {
        val gate = CompletableDeferred<Unit>()
        val switchGate = CompletableDeferred<Unit>()
        var switches = 0
        var supportsText = true
        override fun typingAvailable() = supportsText
        var sent = 0
        var other = 0
        var retired = false
        var bytes = byteArrayOf()
        private var first = true

        override fun width(): UShort = 640u
        override fun height(): UShort = 480u
        override fun connected() = !retired
        override fun disconnect() { retired = true }
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
        override suspend fun typeText(text: ByteArray) {
            sent++
            bytes = text
            gate.await()
        }
        override suspend fun switchWindows() {
            switches++
            switchGate.await()
        }
        override suspend fun press(keysym: UInt) { other++ }
        override suspend fun click(x: UShort, y: UShort, button: UByte) { other++ }
    }

    private class Owner : Session(NoHandle) {
        val peer = Peer()
        var valid = true
        override suspend fun openVnc(port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean): DesktopViewer = peer
    }

    private fun withRun(interactive: Boolean = true, supportsText: Boolean = true, check: (ViewerRun,Owner) -> Unit) {
        val ssh = Owner()
        ssh.peer.supportsText = supportsText
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val run = ViewerRun(scope,ssh,5901u) { ssh.valid }
        try {
            run.startVnc(ByteArray(4) { 65 },interactive)
            ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); run.frame?.revision == 1 }
            check(run,ssh)
        } finally { run.close(); scope.cancel() }
    }

    @Test fun keysStillWorkWithoutUnicodeText() = withRun(supportsText = false) { run,ssh ->
        assertFalse(run.typingAvailable)
        run.text("ordinary")
        run.key(0xff0du)
        assertEquals(0,ssh.peer.sent)
        assertEquals(1,ssh.peer.other)
    }

    @Test fun rejectsViewOnlyUnsupportedAndStaleInput() {
        withRun(false) { run,ssh -> run.text("hello"); assertEquals(0,ssh.peer.sent) }
        withRun { run,ssh ->
            for (value in listOf("", "a\nb", "a\tb", "\ud800", "x".repeat(129))) run.text(value)
            ssh.valid = false
            run.text("ordinary")
            assertEquals(0,ssh.peer.sent)
            assertFalse(run.inputBusy)
        }
    }

    @Test fun noAutomaticEnterDuplicatesInterleavingOrRetainedBytes() = withRun { run,ssh ->
        val peer = ssh.peer
        run.text("hello café 🚲")
        assertTrue(run.inputBusy)
        assertEquals("hello café 🚲",peer.bytes.decodeToString())
        run.text("repeat")
        run.click(1u,1u,1u)
        run.key(0xff0du)
        assertEquals(1,peer.sent)
        assertEquals(0,peer.other)
        peer.gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(peer.bytes.all { it == 0.toByte() })
        assertFalse(run.inputBusy)
        assertEquals(1,peer.sent)
        assertEquals(0,peer.other)
    }

    @Test fun cancelledSendClearsBytesAndCannotRetry() = withRun { run,ssh ->
        run.text("line")
        run.close()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ssh.peer.bytes.all { it == 0.toByte() })
        run.text("new line")
        assertEquals(1,ssh.peer.sent)
    }

    @Test fun switchWindowsRequiresOneExplicitSendAndNoTextCapability() = withRun(supportsText = false) { run,ssh ->
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        var open by mutableStateOf(true)
        try {
            owner.get().setContent {
                LauncherTheme {
                    if (open) VncPanel(run,"server.test:22","test pin",{}) { open = false }
                }
            }
            ui.waitForIdle()
            ShadowDialog.getLatestDialog()?.window?.decorView?.dispatchWindowFocusChanged(true)
            ui.waitForIdle()
            fun button(label: String) = ui.onNode(hasText(label) and hasClickAction())
            fun press(label: String) { button(label).performClick(); ui.waitForIdle() }
            ui.onNodeWithText("Type text").assertDoesNotExist()
            press("Send keys")
            ui.onNodeWithText("Switch windows").assertIsDisplayed()
            assertEquals(0,ssh.peer.switches)
            press("Cancel")
            assertEquals(0,ssh.peer.switches)
            press("Send keys")
            press("Send Alt + Tab")
            assertEquals(1,ssh.peer.switches)
            assertTrue(run.inputBusy)
            button("Send keys").assertIsNotEnabled()
            ui.onNodeWithText("Send Alt + Tab").assertDoesNotExist()
            ssh.peer.switchGate.complete(Unit)
            ui.waitForIdle()
            assertFalse(run.inputBusy)
            press("Send keys")
            owner.pause()
            ui.waitForIdle()
            assertFalse(open)
            ui.onNodeWithText("Send Alt + Tab").assertDoesNotExist()
            assertEquals(1,ssh.peer.switches)
            assertEquals(0,ssh.peer.other)
            assertEquals(0,ssh.peer.sent)
        } finally {
            if (open) owner.pause()
            owner.stop().destroy()
        }
    }

    @Test fun switchWindowsRejectsViewOnlyAndStaleViewer() {
        withRun(false) { run,ssh ->
            run.switchWindows(checkNotNull(run.frame))
            assertEquals(0,ssh.peer.switches)
        }
        withRun { run,ssh ->
            val display = checkNotNull(run.frame)
            ssh.valid = false
            run.switchWindows(display)
            run.close()
            run.switchWindows(display)
            assertEquals(0,ssh.peer.switches)
        }
    }

    @Test fun protectedDraftWaitsForExplicitSendAndDiscardsOnPause() = withRun { run,ssh ->
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        var open by mutableStateOf(true)
        try {
            owner.get().setContent {
                LauncherTheme {
                    if (open) VncPanel(run,"server.test:22","test pin",{}) { open = false }
                }
            }
            ui.waitForIdle()
            ShadowDialog.getLatestDialog()?.window?.decorView?.dispatchWindowFocusChanged(true)
            ui.waitForIdle()
            fun press(label: String) {
                ui.onNode(hasText(label) and hasClickAction()).performClick()
                ui.waitForIdle()
            }
            press("Type text")
            ui.onNodeWithContentDescription("Text to type").performTextInput("not sent")
            press("Discard")
            assertEquals(0,ssh.peer.sent)
            press("Type text")
            ui.onNodeWithText("Send").assertIsNotEnabled()
            ui.onNodeWithContentDescription("Text to type").performTextInput("visible")
            assertEquals(0,ssh.peer.sent)
            press("Send")
            assertEquals("visible",ssh.peer.bytes.decodeToString())
            ssh.peer.gate.complete(Unit)
            ui.waitForIdle()
            press("Type text")
            ui.onNodeWithContentDescription("Text to type").performTextInput("discard")
            owner.pause()
            ui.waitForIdle()
            ui.onNodeWithContentDescription("Text to type").assertDoesNotExist()
            assertFalse(open)
            assertEquals(1,ssh.peer.sent)
            assertTrue(ssh.peer.bytes.all { it == 0.toByte() })
        } finally {
            if (open) owner.pause()
            owner.stop().destroy()
        }
    }
}
