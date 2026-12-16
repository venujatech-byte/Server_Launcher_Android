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
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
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

    @Test fun pickerReturnsOnceAfterUnlockAndRejectsStaleCallbacksAcrossRotation() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val launches = mutableListOf<Pair<Int, String?>>()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                input: I, options: ActivityOptionsCompat?) {
                launches += requestCode to contract.createIntent(owner.get(), input).action
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        var unlocked by mutableStateOf(true)
        var canRestore = true
        var busy = false
        var select: ((Boolean) -> Unit)? = null
        val received = mutableListOf<Pair<Uri, Boolean>>()
        val sample = Uri.parse("content://fixture.invalid/one")
        fun mount() = owner.get().setContent {
            val state = rememberSaveableStateHolder()
            if (unlocked) state.SaveableStateProvider("workspace") {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    val (_, pick) = rememberBackupPicker(
                        allowed = { save -> !busy && (save || canRestore) },
                        failed = { fail("unexpected picker failure") }
                    ) { uri, save ->
                        received += uri to save
                    }
                    DisposableEffect(pick) { select = pick; onDispose { select = null } }
                }
            }
        }
        try {
            mount()
            ui.runOnIdle { checkNotNull(select)(true) }
            ui.waitForIdle()
            val initial = launches.single()
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, initial.second)
            ui.runOnIdle { unlocked = false }
            ui.waitForIdle()
            assertNull(select)
            owner.pause().stop()
            assertTrue(registry.dispatchResult(initial.first, Activity.RESULT_OK, Intent().setData(sample)))
            assertTrue(received.isEmpty())
            owner.restart().start().resume().visible()
            ui.runOnIdle { unlocked = true }
            ui.waitForIdle()
            assertEquals(listOf(sample to true), received)
            ui.runOnIdle { checkNotNull(select)(true) }
            ui.waitForIdle()
            assertEquals(2, launches.size)
            val second = launches.last().first
            assertNotEquals(initial.first, second)
            owner.recreate()
            mount()
            ui.waitForIdle()
            assertEquals(2, launches.size)
            ui.runOnIdle {
                registry.dispatchResult(initial.first, Activity.RESULT_OK, Intent().setData(sample))
                registry.dispatchResult(second, Activity.RESULT_CANCELED, null)
            }
            ui.waitForIdle()
            assertEquals(listOf(sample to true), received)
            ui.runOnIdle { checkNotNull(select)(false) }
            ui.waitForIdle()
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, launches.last().second)
            ui.runOnIdle { assertTrue(registry.dispatchResult(launches.last().first, Activity.RESULT_OK,
                Intent().setData(sample))) }
            ui.waitForIdle()
            val accepted = listOf(sample to true, sample to false)
            assertEquals(accepted, received)
            // A return cannot reopen a now-blocked restore or replace a running operation.
            for (save in listOf(false, true)) {
                ui.runOnIdle { checkNotNull(select)(save) }
                ui.waitForIdle()
                ui.runOnIdle {
                    canRestore = false
                    busy = save
                    assertTrue(registry.dispatchResult(launches.last().first, Activity.RESULT_OK,
                        Intent().setData(sample)))
                }
                ui.waitForIdle()
                assertEquals(accepted, received)
            }
        } finally {
            owner.pause().stop().destroy()
        }
    }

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
            var launches = 0
            var deferred: (() -> Unit)? = null
            val gate = DeviceAccess(Challenge { 0L }) { prompts++; deferred = it }
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                        input: I, options: ActivityOptionsCompat?) {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, contract.createIntent(host, input).action)
                        launches++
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
            val disclosure = host.getString(R.string.archive_scope_hint)
            assertTrue(disclosure.contains("Navigation shortcuts") && disclosure.contains("not included"))
            assertFalse(disclosure.contains("projects, shortcuts"))
            ui.onNodeWithText(disclosure).assertExists()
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
            // The real unopened core rejects this export. A retry must go through CreateDocument.
            fields[0].performTextInput("temporary phrase")
            fields[1].performTextInput("temporary phrase")
            ui.onNode(hasText("Export & verify") and hasClickAction()).performClick()
            assertEquals(2, prompts)
            val old = checkNotNull(deferred)
            ui.runOnIdle { old() }
            val error = host.getString(R.string.archive_export_failed)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Android document selected").assertDoesNotExist()
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            assertEquals(1, launches)
            ui.onNode(hasText("Create backup") and hasClickAction()).performClick()
            ui.waitForIdle()
            assertEquals(2, launches)
            ui.runOnIdle { old() }
            ui.onNodeWithText("Android document selected").assertExists()
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(2)[0].assertTextEquals("")
            ui.onNode(isToggleable()).assertIsOff()
        } finally {
            owner.pause().stop().destroy()
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }
}
