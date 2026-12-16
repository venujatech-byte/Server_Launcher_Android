package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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

/** Synthetic protocol/bitmap only; no credentials, image files or live server. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class ViewerImagePreviewRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val main get() = shadowOf(Looper.getMainLooper())

    private class Peer : DesktopViewer(NoHandle) {
        var live = true
        var requests = 0
        var reply = CompletableDeferred<ClipboardImage?>()
        var progress: ClipboardImageProgress? = null
        private var first = true
        override fun width(): UShort = 8u
        override fun height(): UShort = 8u
        override fun typingAvailable() = false
        override fun connected() = live
        override fun disconnect() { live = false }
        override fun imagePreviewAvailable() = live
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
        override suspend fun receiveClipboardImage(observer: ClipboardImageProgress?): ClipboardImage? {
            requests++
            progress = observer
            return withContext(NonCancellable) { reply.await() }
        }
    }

    private class Owner(val peer: Peer) : Session(NoHandle) {
        var approvals = 0
        var enabled = false
        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean,
            audio: Boolean, sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(expectedSha256.size == 32 && user == "fixture" && interactive && security == RdpSecurity.NLA)
            check(!clipboard && !audio && sharedFile == null)
            approvals++
            enabled = imageMode == RdpImageMode.PREVIEW
            return peer
        }
    }

    private fun image() = ClipboardImage(2u,1u,byteArrayOf(0,0,-1,-1,0,-1,0,-1))

    @Test fun defaultIsOffAndDisablingInputClearsTheChoice() = scenario(false)
    @Test fun separateReviewPreviewsOnlyAndFocusLossEndsTheViewer() = scenario(true)

    @Test fun focusLossDuringImageResponseDropsSubsequentProgressAndPixels() =
        scenario(true,closeWhileReceiving = true)

    private fun scenario(approve: Boolean, closeWhileReceiving: Boolean = false) {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = Peer()
        val ssh = Owner(peer)
        val run = ViewerRun(scope,ssh,3389u) { true }
        val phone = checkNotNull(activity.get().getSystemService(ClipboardManager::class.java))
        phone.setPrimaryClip(ClipData.newPlainText("fixture","unchanged"))
        var open by mutableStateOf(true)
        try {
            val rejected = byteArrayOf(65)
            run.startRdp(ByteArray(32) { 1 },"fixture",rejected,dev.serverlauncher.data.RdpSize.Small,
                false,RdpSecurity.NLA,imageMode = RdpImageMode.PREVIEW)
            assertFalse(run.started)
            assertTrue(rejected.all { it == 0.toByte() })

            activity.get().setContent { LauncherTheme {
                if (open) RdpPanel(run,"fixture@host:22",{}) { open = false }
            } }
            ui.waitForIdle()
            viewerWindowFocus(true)
            fun press(label: String) {
                ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsEnabled().performClick()
                ui.waitForIdle()
            }
            ui.onNode(hasSetTextAction()).performTextReplacement("a1".repeat(32))
            press("I verified this RDP fingerprint")
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            credentials[0].performTextInput("fixture")
            credentials[1].performTextInput("fixture")
            ui.onNodeWithText("Allow remote image preview").assertDoesNotExist()
            press("Allow input")
            press("Allow remote image preview")
            if (!approve) {
                press("Allow input")
                ui.onNodeWithText("Allow remote image preview").assertDoesNotExist()
                press("Allow input")
            }
            press("Connect with input")
            assertEquals(1,ssh.approvals)
            assertEquals(approve,ssh.enabled)
            ui.waitUntil(10_000) { main.idle(); run.frame?.revision == 1 }
            ui.waitForIdle()
            ui.onNodeWithText("Clipboard").assertDoesNotExist()
            if (!approve) {
                ui.onNodeWithText("Remote image").assertDoesNotExist()
                assertEquals(0,peer.requests)
                return
            }
            press("Remote image")
            ui.onNodeWithText("Copy an image on the remote desktop first.",substring = true).assertExists()
            assertEquals(0,peer.requests)
            press("Request image preview")
            assertEquals(1,peer.requests)
            val reporter = checkNotNull(peer.progress)
            val waiting = "Requesting one remote image…"
            val receiving = "Receiving image response: 640 of 1280 bytes"
            ui.onNodeWithText(waiting).assertIsDisplayed()
            ui.runOnIdle {
                reporter.onBytes(0u,1280u)
                reporter.onBytes(1u,0u)
                reporter.onBytes(1280u,1280u)
                reporter.onBytes(1u,4_194_297u)
                reporter.onBytes(1u,UInt.MAX_VALUE)
            }
            ui.onNodeWithText(waiting).assertIsDisplayed()
            ui.runOnIdle {
                reporter.onBytes(384u,1280u)
                reporter.onBytes(640u,1280u)
                reporter.onBytes(639u,1280u) // Regressive; must not displace the accepted sample.
                reporter.onBytes(768u,2048u)
            }
            ui.waitForIdle()
            ui.onNodeWithText(receiving).assertIsDisplayed()
            ui.onNodeWithText(waiting).assertDoesNotExist()
            val received = image()
            if (closeWhileReceiving) {
                viewerWindowFocus(false)
                ui.waitForIdle()
                assertFalse(open)
                assertFalse(peer.connected())
                ui.runOnIdle { reporter.onBytes(1000u,1280u) }
                peer.reply.complete(received)
                ui.waitUntil(10_000) { main.idle(); received.bgra.all { it == 0.toByte() } }
                ui.onNodeWithText("Receiving image response:",substring = true).assertDoesNotExist()
                ui.onNodeWithContentDescription("Private remote image preview").assertDoesNotExist()
                assertEquals(1,peer.requests)
                return
            }
            peer.reply.complete(received)
            ui.waitUntil(10_000) { main.idle(); received.bgra.all { it == 0.toByte() } }
            ui.waitForIdle()
            ui.onNodeWithContentDescription("Private remote image preview").assertExists()
            ui.onNodeWithText("Receiving image response:",substring = true).assertDoesNotExist()
            ui.onNodeWithText("Preparing image preview…").assertDoesNotExist()
            ui.onNodeWithText("Image preview: 2 × 1").assertExists()
            ui.onNodeWithText("Copy to phone").assertDoesNotExist()
            ui.onNodeWithText("Save",substring = true).assertDoesNotExist()
            assertEquals("unchanged",phone.primaryClip?.getItemAt(0)?.text)
            assertTrue(received.bgra.all { it == 0.toByte() })
            viewerWindowFocus(false)
            ui.waitForIdle()
            assertFalse(open)
            assertFalse(peer.connected())
            ui.onNodeWithContentDescription("Private remote image preview").assertDoesNotExist()
        } finally {
            run.close()
            peer.reply.complete(null)
            scope.cancel()
            activity.pause().stop().destroy()
        }
    }

    @Test fun expiresErasesOwnedImageAndRejectsStaleOrMalformedReplies() {
        for (step in 0..3) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val peer = Peer()
            var owner = true
            val preview = ViewerImagePreview(scope,peer,worker = Dispatchers.Unconfined) { owner }
            try {
                preview.request()
                assertEquals(0,peer.requests)
                preview.openReview()
                repeat(2) { preview.request() }
                assertEquals(1,peer.requests)
                if (step == 1) owner = false
                if (step == 2) preview.close()
                val image = if (step == 3) ClipboardImage(0u,1u,byteArrayOf(1,2,3,4)) else image()
                peer.reply.complete(image)
                main.idle()
                assertTrue(image.bgra.all { it == 0.toByte() })
                if (step == 0) {
                    val bitmap = checkNotNull(preview.bitmap)
                    assertEquals(Color.RED,bitmap.getPixel(0,0))
                    assertEquals(Color.GREEN,bitmap.getPixel(1,0))
                    main.idleFor(31,TimeUnit.SECONDS)
                    assertEquals(Color.BLACK,bitmap.getPixel(0,0))
                }
                assertNull(preview.bitmap)
            } finally { preview.close(); scope.cancel() }
        }
    }

    @Test fun aNewRequestedResponseNeverAdoptsAnOldOrDisownedProgressCallback() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = Peer()
        var owns = true
        val preview = ViewerImagePreview(scope,peer,worker = Dispatchers.Unconfined) { owns }
        try {
            preview.openReview()
            preview.request()
            val first = checkNotNull(peer.progress)
            first.onBytes(100u,1000u)
            main.idle()
            assertEquals(ImageResponseBytes(100,1000),preview.progress)
            peer.reply.complete(null)
            main.idle()
            assertNull(preview.progress)
            assertEquals(R.string.rdp_image_empty,preview.message)

            peer.reply = CompletableDeferred()
            preview.openReview()
            preview.request()
            val second = checkNotNull(peer.progress)
            assertNotSame(first,second)
            first.onBytes(999u,1000u)
            second.onBytes(200u,4_194_296u)
            main.idle()
            assertEquals(ImageResponseBytes(200,4_194_296),preview.progress)
            owns = false
            second.onBytes(300u,4_194_296u)
            main.idle()
            assertNull(preview.progress)
            owns = true
            second.onBytes(400u,4_194_296u)
            main.idle()
            assertNull(preview.progress)
            assertEquals(2,peer.requests)
        } finally {
            preview.close()
            peer.reply.complete(null)
            scope.cancel()
        }
    }

    @Test fun cancelAfterWorkerCompletesBeforeMainAdoptsErasesTheUnpublishedBitmap() {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val release = CountDownLatch(1)
        val created = AtomicReference<Bitmap?>()
        val thread = Thread.currentThread()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = Peer()
        val preview = ViewerImagePreview(scope,peer,
            worker = dispatcher,
            render = { data, check ->
                assertNotSame(thread,Thread.currentThread())
                previewBitmap(data,check).also { created.set(it) }
            },
        ) { true }
        try {
            // Hold the worker while the foreground request and native reply are processed.
            executor.execute { release.await() }
            preview.openReview()
            preview.request()
            checkNotNull(peer.progress).onBytes(40u,80u)
            main.idle()
            assertEquals(ImageResponseBytes(40,80),preview.progress)
            val image = image()
            peer.reply.complete(image)
            main.idle() // Worker has been dispatched, but cannot run yet.
            assertTrue(preview.busy)
            assertNull(preview.progress)
            assertEquals(R.string.rdp_image_preparing,preview.message)
            assertNull(created.get())
            release.countDown()
            // A FIFO barrier proves this worker has finished and has posted its
            // result to the paused main queue, which we still have not drained.
            executor.submit(Runnable {}).get(5,TimeUnit.SECONDS)
            val unpublished = checkNotNull(created.get())
            assertEquals(Color.RED,unpublished.getPixel(0,0))
            assertNull(preview.bitmap)
            preview.close()
            main.idle()
            assertNull(preview.bitmap)
            assertFalse(preview.busy)
            assertEquals(Color.BLACK,unpublished.getPixel(0,0))
            assertTrue(image.bgra.all { it == 0.toByte() })
        } finally {
            release.countDown()
            preview.close()
            scope.cancel()
            dispatcher.close()
        }
    }
}
