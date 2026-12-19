package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpSize
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.TimeUnit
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
class ViewerClipboardRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val main get() = shadowOf(Looper.getMainLooper())
    private fun phone() = ClipData.newPlainText("fixture","phone text")

    private class Peer : DesktopViewer(NoHandle) {
        var supported = true
        var blocked = false
        var live = true
        var reads = 0
        var sends = 0
        var pastes = 0
        var bytes = byteArrayOf()
        val gate = CompletableDeferred<Boolean>()
        val reply = CompletableDeferred<ByteArray?>()
        private var first = true
        override fun width(): UShort = 640u
        override fun height(): UShort = 480u
        override fun typingAvailable() = false
        override fun connected() = live
        override fun disconnect() { live = false }
        override fun clipboardAvailable() = supported
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
        override suspend fun sendClipboardText(text: ByteArray): Boolean {
            sends++
            bytes = text
            return if (blocked) withContext(NonCancellable) { gate.await() } else gate.await()
        }
        override suspend fun pasteRemoteClipboard() { pastes++ }
        override suspend fun receiveClipboardText(): ByteArray? {
            reads++
            return if (blocked) withContext(NonCancellable) { reply.await() } else reply.await()
        }
    }

    private class Owner(private val peer: Peer) : Session(NoHandle) {
        override suspend fun openVnc(
            port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
        ): DesktopViewer {
            check(interactive && clipboard)
            return peer
        }

        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean, audio: Boolean,
            sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(imageMode == RdpImageMode.OFF)
            check(interactive && clipboard && !audio && sharedFile == null && security == RdpSecurity.NLA)
            return peer
        }
    }

    private fun scenario(latin1: Boolean = true, check: (ViewerClipboard,Peer) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = Peer()
        val clip = ViewerClipboard(scope,peer,latin1) { peer.live }
        try { check(clip,peer) } finally { clip.close(); scope.cancel() }
    }

    @Test fun onlyExplicitReviewedSendOnceAndClearAfterCompletion() = scenario { clip,peer ->
        clip.read { error("unexpected clipboard access") }
        clip.request()
        assertEquals(0,peer.reads)
        peer.supported = false
        clip.open()
        assertFalse(clip.showing)
        peer.supported = true
        clip.open()
        clip.read(::phone)
        val pending = checkNotNull(clip.preview)
        assertFalse(pending.remote)
        assertEquals(0,peer.sends)
        clip.read { error("unexpected second read") }
        repeat(2) { clip.confirm(pending) { error("unexpected phone write") } }
        assertTrue(clip.busy)
        assertNull(clip.preview)
        assertEquals("phone text",peer.bytes.decodeToString())
        clip.open()
        assertFalse(clip.showing)
        peer.gate.complete(true)
        main.idle()
        assertFalse(clip.busy)
        assertTrue(peer.bytes.all { it == 0.toByte() })
        assertEquals(1,peer.sends)
        assertEquals(0,peer.pastes)
        val receipt = checkNotNull(clip.pasteReceipt)
        assertTrue(clip.canPaste(receipt))
        assertTrue(clip.claimPaste(receipt))
        assertFalse(clip.claimPaste(receipt))
        assertNull(clip.pasteReceipt)
    }

    @Test fun expiredOrReplacedPasteReceiptCannotSendAKey() {
        for (reopen in listOf(false,true)) scenario { clip,peer ->
            clip.open()
            clip.read(::phone)
            clip.confirm(checkNotNull(clip.preview)) { false }
            assertNull(clip.pasteReceipt)
            peer.gate.complete(true)
            main.idle()
            val old = checkNotNull(clip.pasteReceipt)
            if (reopen) clip.open() else main.idleFor(31,TimeUnit.SECONDS)
            assertFalse(clip.claimPaste(old))
            assertEquals(0,peer.pastes)
        }
    }

    @Test fun staleDiscardedOrExpiredItemCannotBeConfirmed() = scenario { clip,peer ->
        repeat(3) { step ->
            clip.open()
            clip.read(::phone)
            val item = checkNotNull(clip.preview)
            when (step) {
                0 -> clip.discard()
                1 -> main.idleFor(31,TimeUnit.SECONDS)
                2 -> peer.live = false
            }
            clip.confirm(item) { error("unexpected write") }
            assertNull(clip.preview)
            assertTrue(item.bytes.all { it == 0.toByte() })
        }
        assertEquals(0,peer.sends)
    }

    @Test fun requestAllowsOneReviewedRemoteValueAndOneExplicitCopy() = scenario { clip,peer ->
        clip.open()
        repeat(2) { clip.request() }
        assertEquals(1,peer.reads)
        assertTrue(clip.busy)
        assertFalse(clip.showing)
        val bytes = "café".encodeToByteArray()
        peer.reply.complete(bytes)
        main.idle()
        val item = checkNotNull(clip.preview)
        assertTrue(item.remote)
        var copied = 0
        repeat(2) { clip.confirm(item) { value -> assertEquals("café",value); copied++; true } }
        assertEquals(1,copied)
        assertTrue(bytes.all { it == 0.toByte() })
        assertNull(clip.preview)
        assertEquals(0,peer.sends)
    }

    @Test fun discardLateRepliesAndClearCancelledTransfers() {
        scenario { clip,peer ->
            clip.open()
            clip.request()
            peer.live = false
            val bytes = "stale".encodeToByteArray()
            peer.reply.complete(bytes)
            main.idle()
            assertNull(clip.preview)
            assertTrue(bytes.all { it == 0.toByte() })
        }
        scenario { clip,peer ->
            clip.open()
            clip.read(::phone)
            clip.confirm(checkNotNull(clip.preview)) { false }
            clip.close()
            main.idle()
            assertTrue(peer.bytes.all { it == 0.toByte() })
        }
    }

    @Test fun neverReusesPreviousApprovalForAnotherDraft() = scenario { clip,peer ->
        clip.open()
        clip.read(::phone)
        val first = checkNotNull(clip.preview)
        clip.discard()
        clip.open()
        clip.read { ClipData.newPlainText("fixture","different") }
        val second = checkNotNull(clip.preview)
        clip.confirm(first) { error("stale approval") }
        assertSame(second,clip.preview)
        assertEquals(0,peer.sends)
        assertTrue(first.bytes.all { it == 0.toByte() })
    }

    @Test fun releaseWipesBlockedWritesAndQuarantinesLateReads() {
        for (receiving in listOf(false,true)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val peer = Peer().apply { blocked = true }
            val run = ViewerRun(scope,Owner(peer),5901u) { true }
            try {
                run.startVnc(ByteArray(4) { 65 },true,true)
                ui.waitUntil(10_000) { main.idle(); run.frame?.revision == 1 }
                val display = checkNotNull(run.frame)
                val clip = checkNotNull(run.clipboard(display) { true })
                clip.open()
                if (receiving) clip.request() else {
                    clip.read(::phone)
                    clip.confirm(checkNotNull(clip.preview)) { false }
                    assertEquals("phone text",peer.bytes.decodeToString())
                }
                assertTrue(clip.busy)
                if (receiving) run.detach(clip) else run.close()
                assertNull(run.clipboard(display) { true })
                assertFalse(peer.live)
                assertTrue(peer.bytes.all { it == 0.toByte() })
                val late = "late".encodeToByteArray()
                if (receiving) peer.reply.complete(late) else peer.gate.complete(true)
                main.idle()
                assertNull(clip.preview)
                assertFalse(clip.showing)
                if (receiving) assertTrue(late.all { it == 0.toByte() })
            } finally { run.close(); scope.cancel() }
        }
    }

    @Test fun unavailableRdpChannelNeverReadsAndFailedOfferOrTimeoutNeverClaimsSuccess() = scenario(false) { clip,peer ->
        clip.open()
        peer.supported = false
        clip.read { error("unexpected read before channel negotiation") }
        assertEquals(R.string.clip_unavailable,clip.message)
        peer.supported = true
        clip.open()
        clip.read(::phone)
        clip.confirm(checkNotNull(clip.preview)) { error("unexpected phone copy") }
        assertEquals(R.string.clip_rdp_offering,clip.message)
        peer.gate.complete(false)
        main.idle()
        assertEquals(R.string.clip_rdp_refused,clip.message)
        assertNull(clip.pasteReceipt)
        assertTrue(peer.bytes.all { it == 0.toByte() })
        clip.open()
        clip.request()
        assertEquals(R.string.clip_rdp_wait,clip.message)
        peer.reply.complete(null)
        main.idle()
        assertEquals(R.string.clip_rdp_empty,clip.message)
        assertNull(clip.preview)
    }

    @Test fun privateVncRequiresOptInAndDistinctReadReviewCopyAndSend() = exchange(false)
    @Test fun privateRdpRequiresOptInUnicodeOfferAndExplicitRemoteRequest() = exchange(true)

    private fun exchange(rdp: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val phone = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
        val peer = Peer()
        val ssh = Owner(peer)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val run = ViewerRun(scope,ssh,if (rdp) 3389u else 5901u) { true }
        var open by mutableStateOf(true)
        try {
            val denied = ByteArray(4) { 65 }
            if (rdp) run.startRdp(ByteArray(32) { 1 },"demo",denied,RdpSize.Small,false,RdpSecurity.NLA,true)
            else run.startVnc(denied,false,true)
            assertFalse(run.started)
            assertTrue(denied.all { it == 0.toByte() })
            activity.setContent {
                LauncherTheme {
                    if (open && rdp) RdpPanel(run,"test:22",{}) { open = false }
                    else if (open) VncPanel(run,"test:22","verified",{}) { open = false }
                }
            }
            ui.waitForIdle()
            val root = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
            root.dispatchWindowFocusChanged(true)
            fun press(label: String) {
                ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                ui.waitForIdle()
            }
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            if (rdp) {
                ui.onNode(hasSetTextAction()).performTextReplacement("12".repeat(32))
                press("I verified this RDP fingerprint")
                credentials[0].performTextInput("demo")
            }
            ui.onNodeWithText("Text clipboard").assertDoesNotExist()
            credentials[if (rdp) 1 else 0].performTextInput("demo")
            press("Allow input")
            press("Text clipboard")
            if (rdp) {
                press("Allow input")
                ui.onNodeWithText("Text clipboard").assertDoesNotExist()
                press("Allow input")
                press("Text clipboard")
            }
            press("Connect with input")
            assertTrue("Not started: " + run.failure,run.started)
            assertTrue("Clipboard not approved. Error: " + run.failure + " visible: " + open,run.clipboardApproved)
            ui.waitUntil(10_000) { main.idle(); run.frame?.revision == 1 }
            ui.waitForIdle()
            val text = if (rdp) "東京" else "phone text"
            phone.setPrimaryClip(ClipData.newPlainText("fixture",text))
            press("Send keys")
            ui.onNodeWithText("Send Ctrl + V").assertDoesNotExist()
            press("Cancel")
            press("Clipboard")
            ui.onNodeWithText(text).assertDoesNotExist()
            press("Read text from phone")
            ui.onNodeWithText(text).assertExists()
            assertEquals(0,peer.sends)
            press(if (rdp) "Offer to remote" else "Send to remote")
            assertEquals(text,peer.bytes.decodeToString())
            peer.gate.complete(true)
            ui.waitForIdle()
            if (rdp) ui.onNodeWithText("Delivery is not confirmed",substring = true).assertExists()
            assertEquals(0,peer.pastes)
            press("Send keys")
            ui.onNodeWithText("Send Ctrl + V").assertIsEnabled()
            assertEquals(0,peer.pastes)
            press("Send Ctrl + V")
            assertEquals(1,peer.pastes)
            assertEquals(1,peer.sends)
            assertEquals(0,peer.reads)
            assertEquals(text,phone.primaryClip?.getItemAt(0)?.text)
            press("Send keys")
            ui.onNodeWithText("Send Ctrl + V").assertDoesNotExist()
            press("Cancel")
            press("Clipboard")
            press(if (rdp) "Request remote text" else "Wait for remote copy")
            ui.onNodeWithContentDescription(if (rdp) "Remote RDP screen" else "Remote VNC screen").assertExists()
            peer.reply.complete("remote text".encodeToByteArray())
            ui.waitForIdle()
            ui.onNodeWithText("remote text").assertExists()
            assertEquals(text,phone.primaryClip?.getItemAt(0)?.text)
            press("Copy to phone")
            assertEquals("remote text",phone.primaryClip?.getItemAt(0)?.text)
            assertTrue(phone.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
            owner.pause()
            ui.waitForIdle()
            assertFalse(open)
            assertFalse(peer.connected())
        } finally {
            run.close()
            scope.cancel()
            if (open) owner.pause()
            owner.stop().destroy()
        }
    }
}
