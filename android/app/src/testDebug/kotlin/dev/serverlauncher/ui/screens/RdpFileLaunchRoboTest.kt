package dev.serverlauncher.ui.screens

import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.*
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

/** Real protected dialog, in-memory snapshot and NoHandle transports. No server or phone files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class RdpFileLaunchRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private enum class Action { Send, NoChannel, Cancel, LostFocus, ChangeMode, ChangePin, Stale }
    private class Owner(val action: Action) : Session(NoHandle) {
        var calls = 0
        var live = true
        val hold = CompletableDeferred<Unit>()
        lateinit var secret: ByteArray
        lateinit var file: ByteArray
        val peer = object : DesktopViewer(NoHandle) {
            var done = false
            override fun disconnect() { done = true }
            override fun connected() = !done
            override fun width(): UShort = 1024u
            override fun height(): UShort = 768u
            override suspend fun nextFrame(): List<DesktopRect> = awaitCancellation()
        }

        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean, audio: Boolean,
            sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(imageMode == RdpImageMode.OFF)
            calls++
            file = checkNotNull(sharedFile)
            secret = password
            assertFalse(interactive || clipboard || audio)
            assertEquals(if (action == Action.Send) RdpSecurity.XRDP_TLS else RdpSecurity.NLA,security)
            assertArrayEquals(ByteArray(32) { 0x12 },expectedSha256)
            assertEquals("LAB\\demo",user)
            assertArrayEquals("dummy".encodeToByteArray(),password)
            assertArrayEquals(byteArrayOf(5,4,3),file)
            if (action == Action.NoChannel) throw RemoteException.DriveUnavailable()
            withContext(NonCancellable) { hold.await() }
            return peer
        }
    }

    @Test fun explicitXrdpFileOfferWipesDuringCancelledOpenAndClosesLatePeer() = review(Action.Send)
    @Test fun missingDriveChannelCannotRetryWithoutFile() = review(Action.NoChannel)
    @Test fun cancelAndFocusLossReleaseWithoutOpening() {
        review(Action.Cancel)
        review(Action.LostFocus)
    }
    @Test fun changingApprovedModeOrPinRevokesSelection() {
        review(Action.ChangeMode)
        review(Action.ChangePin)
    }
    @Test fun staleSessionCannotUseDisplayedApproval() = review(Action.Stale)

    private fun review(action: Action) {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ssh = Owner(action)
        val file = RdpDocument(ssh,SystemClock.elapsedRealtime()).apply {
            read(byteArrayOf(5,4,3).inputStream())
        }
        val run = ViewerRun(scope,ssh,3389u,document = file) { ssh.live }
        var open by mutableStateOf(true)
        val events = mutableListOf<ActivityResultCode>()
        try {
            activity.get().setContent {
                LauncherTheme {
                    if (open) RdpPanel(run,"demo@host.test:22",{ events += it },"SHA256:"+"A".repeat(43)) {
                        open = false
                    }
                }
            }
            ui.waitForIdle()
            viewerWindowFocus(true)
            fun press(label: String) {
                ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                ui.waitForIdle()
            }
            if (action == Action.Send) press("xrdp TLS only")
            ui.onNode(hasSetTextAction()).performTextReplacement("12".repeat(32))
            press("I verified this RDP fingerprint")
            val fields = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            fields[0].performTextInput("LAB\\demo")
            fields[1].performTextInput("dummy")
            if (action == Action.ChangePin || action == Action.ChangeMode) {
                press(if (action == Action.ChangePin) "Review a different certificate" else "xrdp TLS only")
                assertFalse(open)
                assertEquals(0,ssh.calls)
                assertFalse(file.available(ssh,SystemClock.elapsedRealtime()))
                return
            }
            press("Review file access")
            val pending = checkNotNull(run.pendingFileLogin)
            fields.assertCountEquals(0)
            ui.onNodeWithText("dummy",substring = true).assertDoesNotExist()
            ui.onNodeWithText("User: LAB\\demo",substring = true).assertExists()
            ui.onNodeWithText("Shared.bin · 3 bytes · read-only").assertExists()
            assertEquals(0,ssh.calls)
            assertTrue(events.isEmpty())
            when (action) {
                Action.LostFocus -> viewerWindowFocus(false)
                Action.Cancel -> press("Cancel")
                Action.Stale -> { ssh.live = false; press("Share and connect") }
                else -> press("Share and connect")
            }
            ui.waitForIdle()
            assertFalse(file.available(ssh,SystemClock.elapsedRealtime()))
            assertNull(run.pendingFileLogin)
            when (action) {
                Action.Send -> {
                    assertEquals(1,ssh.calls)
                    assertEquals(listOf(ActivityResultCode.Started),events)
                    viewerWindowFocus(false)
                    ui.waitForIdle()
                    assertTrue(ssh.secret.all { it == 0.toByte() })
                    assertTrue(ssh.file.all { it == 0.toByte() })
                    ssh.hold.complete(Unit)
                    shadowOf(Looper.getMainLooper()).idle()
                    assertFalse(ssh.peer.connected())
                    assertTrue(ssh.peer.uniffiIsDestroyed)
                }
                Action.NoChannel -> {
                    assertEquals(1,ssh.calls)
                    assertEquals(R.string.rdp_drive_unavailable,run.failure)
                    assertTrue(ssh.file.all { it == 0.toByte() })
                    assertEquals(listOf(ActivityResultCode.Started,ActivityResultCode.Failed),events)
                }
                else -> {
                    assertFalse(open)
                    assertEquals(0,ssh.calls)
                    assertTrue(events.isEmpty())
                }
            }
            assertTrue(pending.password.all { it == 0.toByte() })
        } finally {
            run.close()
            ssh.hold.complete(Unit)
            scope.cancel()
            activity.pause().stop().destroy()
        }
    }
}
