package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.RdpSize
import dev.serverlauncher.data.RdpOutgoingImage
import dev.serverlauncher.data.groupedFingerprint
import dev.serverlauncher.ui.theme.LauncherTheme
import java.time.Duration
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

/** Actual secure Compose viewer, synthetic normalized pixels and fake pinned RDP transport. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
class RdpImageOfferRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : DesktopViewer(NoHandle) {
        private var first = true
        var alive = true
        var ready = true
        var outOfMemory = false
        var offers = 0
        var imageResponseBytes: UInt? = null
        var bytes: ByteArray? = null
        val response = CompletableDeferred<Boolean>()
        override fun width(): UShort = 8u
        override fun height(): UShort = 8u
        override fun connected() = alive
        override fun disconnect() { alive = false }
        override fun imageOfferAvailable() = alive && ready
        override fun clipboardImageResponseWrittenBytes() = imageResponseBytes
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
        override suspend fun offerClipboardImage(width: UShort, height: UShort, bgra: ByteArray): Boolean {
            check(width == 2.toUShort() && height == 1.toUShort())
            check(bgra.contentEquals(byteArrayOf(0,0,-1,-1,-1,-1,-1,-1)))
            offers++
            bytes = bgra
            if (outOfMemory) throw OutOfMemoryError("Synthetic UniFFI allocation failure")
            return withContext(NonCancellable) { response.await() }
        }
    }

    private class Owner(val peer: Peer, val plan: RdpOfferPlan) : Session(NoHandle) {
        var connections = 0
        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean,
            audio: Boolean, sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(plan.matches(3389u,user,expectedSha256))
            check(!interactive && security == RdpSecurity.NLA && imageMode == RdpImageMode.OFFER)
            check(!clipboard && !audio && sharedFile == null)
            connections++
            return peer
        }
    }

    private enum class Exit { Acknowledge, NoNamedAccount, FocusLostBeforeTap, FocusLostWhileOffering, AllocationFailure }

    @Test fun viewOnlyOfferNeedsASeparateTapAndAcknowledgesFormatNotPaste() = scenario(Exit.Acknowledge)
    @Test fun missingExactDesktopIdentityDiscardsTheImageWithoutOffering() = scenario(Exit.NoNamedAccount)
    @Test fun focusLossClearsThePreviewWithoutOffering() = scenario(Exit.FocusLostBeforeTap)
    @Test fun focusLossWipesPackedPixelsAndIgnoresLateAcknowledgement() = scenario(Exit.FocusLostWhileOffering)

    @Test fun allocationFailureConsumesTheOfferAndWipesPackedPixels() = scenario(Exit.AllocationFailure)

    private fun scenario(exit: Exit) {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val pin = ByteArray(32) { 0x53 }
        val plan = RdpOfferPlan("host.invalid", 3389u, "MACHINE\\tester", groupedFingerprint(pin))
        val peer = Peer().apply { outOfMemory = exit == Exit.AllocationFailure }
        val ssh = Owner(peer, plan)
        val preview = Bitmap.createBitmap(2,1,Bitmap.Config.ARGB_8888).apply {
            setPixel(0,0,Color.RED)
            setPixel(1,0,Color.WHITE)
            setHasAlpha(false)
        }
        val decoded = RdpOutgoingImage(preview)
        val selected = RdpOfferSelection(ssh,decoded,plan)
        val run = ViewerRun(scope,ssh,3389u,selectedImage = selected) { true }
        val sshPin = "SHA256:" + "R".repeat(43)
        var open by mutableStateOf(true)
        fun press(label: String, scroll: Boolean = false) {
            val button = ui.onNode(hasText(label) and hasClickAction())
            if (scroll) button.performScrollTo()
            button.assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitForIdle()
        }
        fun await(condition: () -> Boolean) = ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

        try {
            assertEquals(Color.RED, preview.getPixel(0,0))
            assertEquals(Color.WHITE, preview.getPixel(1,0))
            for ((account, certificate, security) in listOf(
                Triple("MACHINE\\different", pin, RdpSecurity.NLA),
                Triple(plan.user, ByteArray(32) { 0x42 }, RdpSecurity.NLA),
                Triple(plan.user, pin, RdpSecurity.XRDP_TLS),
            )) {
                val password = byteArrayOf(65)
                run.startRdp(certificate,account,password,RdpSize.Small,false,security,imageMode = RdpImageMode.OFFER)
                assertFalse(run.started)
                assertArrayEquals(byteArrayOf(0),password)
            }
            controller.get().setContent { LauncherTheme {
                if (open) RdpPanel(run,"ssh-user@host.invalid:22",{},sshPin) { open = false }
            } }
            ui.waitForIdle()
            viewerWindowFocus(true)
            ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))[0].performTextInput("fixture")
            press("Connect view only", scroll = true)
            assertEquals(1,ssh.connections)
            await { run.frame?.revision == 1 }
            ui.waitForIdle()
            assertEquals(0,peer.offers)
            ui.onNodeWithText("Clipboard").assertDoesNotExist()
            ui.onNodeWithText("Remote image").assertDoesNotExist()
            ui.onNodeWithText("Offer image once").assertDoesNotExist()
            peer.ready = exit != Exit.NoNamedAccount
            press("Review selected phone image")
            if (exit == Exit.NoNamedAccount) {
                ui.onNodeWithText("Viewing still works.", substring = true).assertExists()
                ui.onNodeWithText("Offer image once").assertDoesNotExist()
                assertNull(decoded.preview)
                assertEquals(Color.BLACK,preview.getPixel(0,0))
                assertEquals(0,peer.offers)
                assertTrue(peer.connected())
                return
            }
            ui.onNodeWithContentDescription("Selected phone image, with transparency on white").assertExists()
            ui.onNodeWithText(plan.user, substring = true).assertExists()
            ui.onNodeWithText(plan.certificate, substring = true).assertExists()
            ui.onNodeWithText(sshPin, substring = true).assertExists()
            assertEquals(0,peer.offers)
            if (exit == Exit.FocusLostBeforeTap) {
                viewerWindowFocus(false)
                ui.waitForIdle()
                assertFalse(open)
                assertNull(decoded.preview)
                assertEquals(0,peer.offers)
                return
            }
            press("Offer image once", scroll = true)
            await { peer.offers == 1 }
            if (exit == Exit.FocusLostWhileOffering) {
                viewerWindowFocus(false)
                ui.waitForIdle()
                assertFalse(open)
                assertTrue(checkNotNull(peer.bytes).all { it == 0.toByte() })
                peer.response.complete(true)
                ui.onNodeWithText("The server accepted the image format.", substring = true).assertDoesNotExist()
            } else if (exit == Exit.AllocationFailure) {
                await { checkNotNull(peer.bytes).all { it == 0.toByte() } }
                ui.onNodeWithText("The image offer could not be confirmed. No retry was sent.").assertExists()
                ui.onNodeWithText("Review selected phone image").assertDoesNotExist()
            } else {
                peer.response.complete(true)
                await { checkNotNull(peer.bytes).all { it == 0.toByte() } }
                ui.onNodeWithText("The server accepted the image format. Paste was not confirmed.").assertExists()
                ui.onNodeWithText("image bytes written",substring = true).assertDoesNotExist()
                ui.runOnIdle { peer.imageResponseBytes = 48u }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(251))
                ui.onNodeWithText("48 image bytes written",substring = true).assertExists()
                ui.onNodeWithText("Paste not confirmed.",substring = true).assertExists()
                ui.onNodeWithText("Review selected phone image").assertDoesNotExist()
                viewerWindowFocus(false)
                ui.onNodeWithText("48 image bytes written",substring = true).assertDoesNotExist()
            }
            assertEquals(1,peer.offers)
            assertNull(decoded.preview)
        } finally {
            run.close()
            peer.response.complete(false)
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test fun pickerIsLocalSinglePngOnlyAndRejectsMultiAndTreeResults() {
        val request = PickRdpOfferPng.createIntent(RuntimeEnvironment.getApplication(), Unit)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
        assertEquals("image/png", request.type)
        assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false))
        assertFalse(request.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,true))
        assertEquals(0, request.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val document = Uri.parse("content://fixture.documents/document/one")
        assertEquals(document, PickRdpOfferPng.parseResult(Activity.RESULT_OK, Intent().setData(document)))
        assertNull(PickRdpOfferPng.parseResult(Activity.RESULT_CANCELED, Intent().setData(document)))
        assertNull(PickRdpOfferPng.parseResult(Activity.RESULT_OK,
            Intent().setData(Uri.parse("content://fixture.documents/tree/root"))))
        assertNull(PickRdpOfferPng.parseResult(Activity.RESULT_OK, Intent().setData(document).apply {
            clipData = ClipData.newRawUri("fixture",document)
        }))
    }
}
