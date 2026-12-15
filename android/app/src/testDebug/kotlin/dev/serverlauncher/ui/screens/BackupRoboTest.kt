package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real, unopened core refuses access. No device, document or credential is used. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class BackupRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun stoppedPickerFormKeepsOnlySelectionAndRequiresFreshSecrets() {
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host UniFFI test", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val previous = System.setProperty(key, library.absolutePath)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            val host = owner.get()
            var prompts = 0
            var deferred: (() -> Unit)? = null
            val gate = DeviceAccess(Challenge { 0L }) { prompts++; deferred = it }
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, contract.createIntent(host, input).action)
                        val result = Intent().setData(Uri.parse("content://fixture.invalid/copy"))
                        assertTrue(dispatchResult(requestCode, Activity.RESULT_OK, result))
                    }
                }
            }
            host.setContent {
                CompositionLocalProvider(LocalAccess provides gate, LocalActivityResultRegistryOwner provides picker) {
                    LauncherTheme { Backups({}, { fail("unexpected restore") }, canRestore = false) }
                }
            }
            ui.waitUntil(15_000) { ui.onAllNodesWithText("Backup notice").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Close active sessions first").assertExists()
            ui.onAllNodes(hasText("Restore backup") and hasClickAction()).assertCountEquals(0)
            ui.onNode(hasText("Create backup") and hasClickAction()).performClick()
            ui.waitForIdle()
            ui.onNodeWithText("Android document selected").assertExists()
            val fields = ui.onAllNodes(hasSetTextAction()).assertCountEquals(2)
            fields[0].performTextInput("temporary phrase")
            fields[1].performTextInput("temporary phrase")
            ui.onNode(isToggleable()).performClick().assertIsOn()
            ui.onNode(hasText("Export & verify") and hasClickAction()).performClick()
            assertEquals(1, prompts)
            owner.pause().stop()
            owner.restart().start().resume().visible()
            ui.waitForIdle()
            assertTrue(host.window.attributes.flags and FLAG_SECURE != 0)
            ui.onNodeWithText("Android document selected").assertExists()
            fields[0].assertTextEquals("")
            fields[1].assertTextEquals("")
            ui.onNode(isToggleable()).assertIsOff()
            // An old response must not start an export, even for the same URI.
            ui.runOnIdle { checkNotNull(deferred).invoke() }
            ui.onAllNodesWithText("Backup notice").assertCountEquals(0)
            ui.onNode(hasText("Export & verify") and hasClickAction()).performClick()
            assertEquals(1, prompts)
        } finally {
            owner.pause().stop().destroy()
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }
}
