package dev.serverlauncher.ui.screens

import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.RdpSize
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

/** Typed NoHandle fakes only: no certificate fetch, native session, password store or network. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class RdpPanelRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : DesktopViewer(NoHandle) {
        var retired = false
        var soundStops = 0
        override fun audioAvailable() = false // Never create a real Android speaker in a UI test.
        override fun stopAudio() { soundStops++ }
        val pixels = CompletableDeferred<Unit>()
        private var first = true
        override fun width(): UShort = 1280u
        override fun height(): UShort = 720u
        override fun connected() = !retired
        override fun disconnect() { retired = true }
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            pixels.await()
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
    }

    private class Owner(private val rejection: RemoteException? = null) : Session(NoHandle) {
        val peer = Peer()
        var calls = 0
        var audioRequested = false
        var used: RdpSecurity? = null
        var request: Triple<String,UShort,UShort>? = null
        lateinit var input: ByteArray
        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean, audio: Boolean,
            sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(imageMode == RdpImageMode.OFF)
            check(!clipboard && sharedFile == null)
            audioRequested = audio
            calls++
            used = security
            request = Triple(user,width,height)
            input = password
            check(expectedSha256.contentEquals(ByteArray(32) { 0x12 }))
            check(user == "LAB\\demo" && password.size == 4)
            check(width.toInt() == 1280 && height.toInt() == 720 && !interactive)
            rejection?.let { throw it }
            return peer
        }
    }

    private fun button(label: String) = ui.onNode(hasText(label) and hasClickAction())
    private fun press(label: String) {
        button(label).performScrollTo().performClick()
        ui.waitForIdle()
    }

    @Test fun certificateBeforeSignInAndChangingItDropsBothFields() = exercise()
    @Test fun trustRejectionIsTerminalAndDoesNotAutoRetry() = exercise(RemoteException.Trust())
    @Test fun xrdpNeedsFreshReviewAndDoesNotRetainCredentials() = exercise(xrdp = true)
    @Test fun xrdpRefusalNeverSwitchesToAnotherMode() = exercise(RemoteException.Trust(), xrdp = true)
    @Test fun soundIsIndependentOfViewOnlyAndAnUnsupportedPeerStillDisplays() = exercise(sound = true)
    @Test fun nlaBeforeCertificateRejectionIsDistinct() = exercise(RemoteException.RdpNegotiation())
    @Test fun xrdpBeforeCertificateRejectionIsDistinct() = exercise(RemoteException.RdpNegotiation(), xrdp = true)

    @Test fun editorDefaultsStillNeedCertificateAndFreshPasswordBeforeOneViewOnlyLogin() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val ssh = Owner()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val run = ViewerRun(scope,ssh,3389u,defaults = ViewerEditorDefaults(
            RdpSecurity.XRDP_TLS,RdpSize.Wide,"LAB\\demo")) { true }
        try {
            activity.get().setContent { LauncherTheme { RdpPanel(run,"same host",{}) {} } }
            button("xrdp TLS only").assertIsSelected()
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            credentials.assertCountEquals(0)
            assertEquals(0,ssh.calls)
            ui.onNode(hasSetTextAction()).performTextReplacement("12".repeat(32))
            press("I verified this RDP fingerprint")
            button("Connect view only").assertIsNotEnabled()
            credentials[1].performScrollTo().performTextInput("demo")
            press("Connect view only")
            ui.waitUntil(5000) { ssh.calls == 1 }
            assertEquals(RdpSecurity.XRDP_TLS,ssh.used)
            assertFalse(ssh.audioRequested)
            assertEquals(Triple("LAB\\demo",1280.toUShort(),720.toUShort()),ssh.request)
        } finally {
            run.close()
            scope.cancel()
            activity.pause().stop().destroy()
        }
    }

    @Test fun replacingTheViewerInvalidatesEvenASameModeReview() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val ssh = Owner()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var run by mutableStateOf(ViewerRun(scope,ssh,3389u) { true })
        try {
            owner.get().setContent { LauncherTheme { RdpPanel(run,"same host",{}) {} } }
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            val confirm = "I verified this RDP fingerprint"
            ui.onNode(hasSetTextAction()).performTextReplacement("12".repeat(32))
            press(confirm)
            credentials[0].performTextInput("temporary")
            credentials[1].performTextInput("discard")
            press("Allow input")
            press("Text clipboard")
            press("Play remote sound")
            ui.runOnIdle { run = ViewerRun(scope,ssh,3389u) { true } }
            credentials.assertCountEquals(0)
            ui.onNode(hasSetTextAction()).assertTextEquals("")
            button(confirm).assertIsNotEnabled()
            ui.onNode(hasSetTextAction()).performTextReplacement("12".repeat(32))
            press(confirm)
            credentials[0].assertTextEquals("")
            credentials[1].assertTextEquals("")
            ui.onNodeWithText("Text clipboard").assertDoesNotExist()
            button("Play remote sound").assertIsOff()
            button("Connect view only").assertIsNotEnabled()
            assertEquals(0,ssh.calls)
        } finally {
            run.close()
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }

    private fun exercise(rejection: RemoteException? = null, xrdp: Boolean = false, sound: Boolean = false) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val ssh = Owner(rejection)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val run = ViewerRun(scope,ssh,3389u) { true }
        val events = mutableListOf<ActivityResultCode>()
        var open by mutableStateOf(true)
        try {
            activity.setContent {
                LauncherTheme {
                    if (open) RdpPanel(run,"host.test:22 · user",{ events += it }) { open = false }
                }
            }
            ui.waitForIdle()
            assertTrue(activity.window.attributes.flags and FLAG_SECURE != 0)
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            val confirm = "I verified this RDP fingerprint"
            button("TLS + NLA").assertIsSelected()
            button("xrdp TLS only").assertIsNotSelected()
            fun approve() {
                credentials.assertCountEquals(0)
                val digest = ui.onNode(hasSetTextAction())
                digest.assertTextEquals("")
                digest.performTextReplacement("12".repeat(20))
                button(confirm).assertIsNotEnabled()
                digest.performTextReplacement("SHA256:" + "A".repeat(43))
                button(confirm).assertIsNotEnabled()
                digest.performTextReplacement("12".repeat(32))
                assertEquals(0,ssh.calls)
                press(confirm)
                credentials.assertCountEquals(2)
                button("Connect view only").assertIsNotEnabled()
            }
            approve()
            credentials[0].performTextInput("temporary")
            credentials[1].performTextInput("discard")
            if (xrdp) {
                press("xrdp TLS only")
                button("xrdp TLS only").assertIsSelected()
                ui.onNodeWithText("RDP · xrdp TLS only").assertIsDisplayed()
                ui.onNodeWithText("inside pinned TLS over SSH",substring = true).assertExists()
            } else press("Review a different certificate")
            approve()
            credentials[0].assertTextEquals("")
            credentials[1].assertTextEquals("")
            credentials[0].performTextInput("LAB\\demo")
            credentials[1].performTextInput("test")
            button("Play remote sound").assertIsOff()
            if (sound) press("Play remote sound")
            press("1280×720")
            assertEquals(0,ssh.calls)
            press("Connect view only")
            assertEquals(sound, ssh.audioRequested)
            assertEquals(1,ssh.calls)
            assertEquals(if (xrdp) RdpSecurity.XRDP_TLS else RdpSecurity.NLA,ssh.used)
            assertTrue(ssh.input.all { it == 0.toByte() })
            credentials.assertCountEquals(0)
            ui.onNodeWithText("TLS + NLA").assertDoesNotExist()
            ui.onNodeWithText("xrdp TLS only").assertDoesNotExist()
            if (rejection != null) {
                val trust = activity.getString(R.string.rdp_untrusted)
                if (rejection is RemoteException.RdpNegotiation) {
                    assertEquals(R.string.rdp_negotiation,run.failure)
                    ui.onNodeWithText("RDP stopped before the certificate check. Check that the server supports the selected security mode. No fallback was tried.").assertIsDisplayed()
                    ui.onNodeWithText(trust).assertDoesNotExist()
                } else {
                    assertEquals(R.string.rdp_untrusted,run.failure)
                    ui.onNodeWithText(trust).assertIsDisplayed()
                }
                val title = if (xrdp) R.string.rdp_xrdp_title else R.string.rdp_nla_title
                ui.onNodeWithText(activity.getString(title)).assertIsDisplayed()
                assertEquals(listOf(ActivityResultCode.Started,ActivityResultCode.Failed),events)
                ui.onNodeWithText("Connect view only").assertDoesNotExist()
                ui.onNodeWithText("Choose an external viewer").assertDoesNotExist()
                assertNull(run.frame)
            } else {
                assertEquals(listOf(ActivityResultCode.Started),events)
                ui.onNodeWithContentDescription("Remote RDP screen").assertDoesNotExist()
                ssh.peer.pixels.complete(Unit)
                ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); run.frame?.revision == 1 }
                ui.waitForIdle()
                ui.onNodeWithContentDescription("Remote RDP screen").assertIsDisplayed()
                assertEquals(if (sound) 1 else 0, ssh.peer.soundStops)
                if (sound) ui.onNodeWithText("Remote sound unavailable", substring = true).assertIsDisplayed()
                ui.onNodeWithText("Enter").assertDoesNotExist()
                assertEquals(listOf(ActivityResultCode.Started,ActivityResultCode.Success),events)
                button("Disconnect").performClick()
                ui.waitForIdle()
                assertTrue(ssh.peer.retired)
                assertTrue(ssh.peer.uniffiIsDestroyed)
                assertNull(run.frame)
            }
            assertEquals(1,ssh.calls)
        } finally {
            run.close()
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }

    @Test fun wrongPortOrMissingPreapprovalCannotDispatch() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ssh = Owner(RemoteException.Trust())
        try {
            for ((port,pin) in listOf(5901 to ByteArray(32) { 1 },3389 to ByteArray(32),3389 to ByteArray(20))) {
                val run = ViewerRun(scope,ssh,port.toUShort()) { true }
                val bytes = ByteArray(4) { 65 }
                run.startRdp(pin,"demo",bytes,RdpSize.Small,false,RdpSecurity.NLA)
                assertTrue(bytes.all { it == 0.toByte() })
                assertFalse(run.started)
            }
            assertEquals(0,ssh.calls)
        } finally { scope.cancel() }
    }
}
