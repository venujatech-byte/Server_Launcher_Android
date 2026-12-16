package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

// A decorView dispatch alone skips Android's ViewTreeObserver listener.
internal fun viewerWindowFocus(focused: Boolean) {
    val root = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
    Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
    shadowOf(Looper.getMainLooper()).idle()
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class ViewerFocusRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun focusLossBeforeLoginRejectsQueuedTap() = checkFocus(false)
    @Test fun focusLossWhileOpeningRevokesBeforeRecomposition() = checkFocus(true)


    @Test fun focusLossClosesBlankViewerAfterTransportOpened() = afterHandshake(visible = false)
    @Test fun focusLossKeepsAlreadyVisibleOrdinaryViewer() = afterHandshake(visible = true)

    private fun afterHandshake(visible: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = object : DesktopViewer(NoHandle) {
            var live = true
            override fun width(): UShort = 8u
            override fun height(): UShort = 8u
            override fun connected() = live
            override fun disconnect() { live = false }
            override suspend fun nextFrame(): List<DesktopRect> = awaitCancellation()
        }
        val ssh = object : Session(NoHandle) {
            override suspend fun openVnc(
                port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
            ): DesktopViewer = peer
        }
        val run = ViewerRun(scope,ssh,5901u) { true }
        val secret = byteArrayOf(65,66)
        var open by mutableStateOf(true)
        try {
            owner.get().setContent {
                LauncherTheme { if (open) VncPanel(run,"demo:22","verified",{}) { open = false } }
            }
            ui.waitForIdle()
            viewerWindowFocus(true)
            ui.runOnIdle {
                run.startVnc(secret,control = false)
                val frame = checkNotNull(run.frame)
                assertEquals(0,frame.revision) // Handle was adopted, but no first frame arrived.
                if (visible) frame.paint(listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1))))
            }
            ui.waitForIdle()
            viewerWindowFocus(false)
            ui.runOnIdle {
                assertTrue(secret.all { it == 0.toByte() })
                assertEquals(visible,open)
                assertEquals(visible,peer.live)
                assertEquals(!visible,peer.uniffiIsDestroyed)
                if (visible) assertEquals(1,run.frame?.revision)
                else assertNull(run.frame)
            }
        } finally {
            run.close()
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }

    private fun checkFocus(begin: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        val ssh = object : Session(NoHandle) {
            override suspend fun openVnc(
                port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
            ): DesktopViewer {
                calls++
                withContext(NonCancellable) { finish.await() }
                throw RemoteException.Offline()
            }
        }
        val run = ViewerRun(scope,ssh,5901u) { true }
        val bytes = byteArrayOf(65,66)
        var open by mutableStateOf(true)
        try {
            owner.get().setContent {
                LauncherTheme { if (open) VncPanel(run,"demo:22","verified",{}) { open = false } }
            }
            ui.waitForIdle()
            viewerWindowFocus(true)
            if (begin) run.startVnc(bytes,true,true)
            viewerWindowFocus(false)
            if (!begin) run.startVnc(bytes,true,true)
            assertFalse(open)
            assertTrue(bytes.all { it == 0.toByte() })
            assertFalse(run.clipboardApproved)
            assertEquals(if (begin) 1 else 0,calls)
        } finally {
            run.close()
            finish.complete(Unit)
            scope.cancel()
            owner.pause().stop().destroy()
        }
    }
}
