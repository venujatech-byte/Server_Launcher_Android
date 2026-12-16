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
