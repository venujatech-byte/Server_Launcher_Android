package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Identity

/** Production picker contract + real Compose state restoration, synthetic document metadata only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class FilePickerUiRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    class Docs : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                if (uri.lastPathSegment == "png") addRow(arrayOf<Any>("review.png",0L))
                else addRow(arrayOf<Any>("example.txt", 24L))
            }
        override fun getType(uri: Uri) = if (uri.lastPathSegment == "png") "image/png" else "text/plain"
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected update")
    }

    @Test fun pickerResultWaitsForAppLockAndFreshReview() = pickerReturn(vaultPassword = false)
    @Test fun pickerResultWaitsForVaultUnlockAndFreshReview() = pickerReturn(vaultPassword = true)
    @Test fun twoDocumentEnrollmentRequiresASeparateConfirmation() = pickerReturn(true,IdentityFile.EncryptedKey)
    @Test fun aChangedAccountCannotAcceptTheLockedPickerResult() = pickerReturn(true,IdentityFile.EncryptedKey,changed = true)
    @Test @Config(fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun passwordImportCanScrollToTheAccountAndWarning() = pickerReturn(true,IdentityFile.Password)
    @Test fun passwordChooserReportsAWithdrawnLauncher() =
        pickerReturn(false,IdentityFile.Password,launchError = IllegalStateException())
    @Test fun passwordChooserReportsAnAndroidRefusal() =
        pickerReturn(false,IdentityFile.Password,launchError = SecurityException())
    @Test fun aPngSetupOnlyReturnsAnEmptyFileAfterUnlock() = pickerReturn(true,png = true)
    @Test fun aChangedHostRejectsPngSetup() = pickerReturn(false,png = true,changed = true)

    private fun pickerReturn(
        vaultPassword: Boolean, enroll: IdentityFile? = null, changed: Boolean = false, png: Boolean = false,
        launchError: RuntimeException? = null,
    ) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val host = owner.get()
        val prefs = host.getSharedPreferences("picker",0)
        prefs.edit().putBoolean("protection",!vaultPassword).commit()
        Robolectric.setupContentProvider(Docs::class.java,"selected.test")
        if (png) shadowOf(host.packageManager).apply {
            addOrUpdateProvider(ProviderInfo().apply {
                packageName = host.packageName
                name = Docs::class.java.name
                authority = "selected.test"
                exported = true
            })
            addIntentFilterForProvider(ComponentName(host,Docs::class.java),
                IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        }
        var setup: FramePicker? = null
        var code = 0
        var launches = 0
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>, input: I,
                                        options: ActivityOptionsCompat?) {
                val intent = contract.createIntent(host,input)
                if (png) {
                    check(intent.action == Intent.ACTION_CREATE_DOCUMENT && intent.type == "image/png")
                    check(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                    check(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false))
                    check(intent.getStringExtra(Intent.EXTRA_TITLE) == "remote-frame.png")
                } else {
                    check(intent.action == Intent.ACTION_OPEN_DOCUMENT)
                    if (enroll == IdentityFile.Password) check(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                }
                code = requestCode
                launches++
                if (launchError != null) throw launchError
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        var unlocked by mutableStateOf(true)
        var pick: (() -> Unit)? = null
        var screen: FileWorkspace? = null
        var confirmations = 0
        try {
            host.setContent {
                val holder = rememberSaveableStateHolder()
                if (unlocked) holder.SaveableStateProvider("workspace") {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                        val a = remember {
                            val address = when {
                                enroll == IdentityFile.Password -> List(4) { "a".repeat(60) }.joinToString(".") + ".invalid"
                                changed && launches > 0 -> "changed.test"
                                else -> "demo.test"
                            }
                            val cfg = HostConfig("id","Demo",address,22u,"demo","",true,false,30u,enroll != IdentityFile.EncryptedKey)
                            val pin = if (enroll == IdentityFile.EncryptedKey) "" else "SHA256:" + "A".repeat(43)
                            val remote = Remote(cfg.address,22,"demo","","","",true,"",pin)
                            val connection = Connection(Host("id","Demo","","",false,remote,cfg,Identity(null,null,enroll == null)))
                            Actions(go = {},back = {},panel = {},review = {},workspace = "id",save = {},delete = {},
                                unlock = { error("unexpected unlock") },trust = { _,_,_ -> },preview = false,
                                identity = { confirmations++ }, // Never execute an import or read the descriptor.
                                connection = connection,covered = false,recent = emptyList(),record = {},integration = null,
                                servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
                                preferences = LauncherPreferences(prefs).also { it.vaultPassword = vaultPassword },
                                lock = {},canRestore = false,restored = {})
                        }
                        val scope = rememberCoroutineScope()
                        val state = remember { FileWorkspace(a,scope,host.contentResolver) }
                        if (png) {
                            val ready = checkNotNull(rememberFramePicker(a))
                            SideEffect { pick = ready.choose; screen = state; setup = ready }
                        } else if (enroll == IdentityFile.Password) {
                            General(a,a.connection?.host,startSsh = true)
                            SideEffect { screen = state }
                        } else if (enroll != null) {
                            val launch = rememberIdentityPicker(a,a.connection?.host)
                            SideEffect { pick = { launch(enroll) }; screen = state }
                        } else {
                            val launch = rememberFilePicker(a,state)
                            SideEffect { pick = { launch(FileChoice.Upload("/srv/demo")) }; screen = state }
                        }
                        DisposableEffect(Unit) { onDispose { state.dispose(); screen = null; pick = null } }
                    }
                }
            }
            ui.waitForIdle()
            if (enroll == IdentityFile.Password) {
                val label = host.getString(R.string.import_password)
                val row = ui.onNode(hasClickAction() and hasText(label))
                if (!row.isDisplayed()) row.performScrollTo()
                row.assertIsDisplayed().performClick()
                ui.onNode(hasClickAction() and hasText(label) and hasAnyAncestor(isDialog())).performClick()
            } else ui.runOnIdle { checkNotNull(pick)() }
            ui.waitForIdle()
            assertEquals(1,launches)
            if (launchError != null) {
                val message = if (launchError is SecurityException) R.string.identity_picker_denied
                    else R.string.identity_picker_unavailable
                val failure = ui.onNodeWithText(host.getString(message))
                if (!failure.isDisplayed()) failure.performScrollTo()
                failure.assertIsDisplayed()
                ui.onNodeWithText("Import",useUnmergedTree = true).assertDoesNotExist()
                assertEquals(0,confirmations)
                assertEquals(1,launches)
                return
            }
            ui.runOnIdle { unlocked = false }
            ui.waitForIdle()
            assertNull(screen)
            owner.pause().stop()
            val id = if (png) "png" else "1"
            val picked = Intent().setData(Uri.parse("content://selected.test/document/$id"))
            assertTrue(registry.dispatchResult(code,Activity.RESULT_OK,picked))
            assertNull(screen)
            owner.restart().start().resume()
            ui.runOnIdle { unlocked = true }
            ui.waitForIdle()
            assertNotNull(screen)
            if (png) {
                ui.waitUntil(10_000) { (setup?.error ?: 0) != 0 || setup?.document != null }
                val returned = checkNotNull(setup)
                if (changed) {
                    assertNotEquals(0,returned.error)
                    assertNull(returned.take())
                } else {
                    assertEquals(0,returned.error)
                    assertEquals("review.png",returned.take()?.displayName)
                    assertNull(returned.take())
                }
                assertEquals(1,launches)
                return
            }
            if (enroll == IdentityFile.Password) {
                val body = ui.onNodeWithText(".invalid:22 · demo", substring = true, useUnmergedTree = true)
                body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 2000f) }
                ui.waitForIdle()
                val scroll = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                assertTrue(scroll.maxValue() > 0f)
                assertEquals(scroll.maxValue(), scroll.value(), 1f)
                ui.onNodeWithText("Import").assertIsDisplayed()
                ui.onNodeWithText("Cancel").performClick()
                ui.waitForIdle()
                assertEquals(0,confirmations)
                return
            }
            if (enroll != null) {
                assertEquals(0,confirmations)
                if (changed) {
                    ui.onNodeWithText("The account or document selection changed",substring = true).assertIsDisplayed()
                    ui.onNodeWithText("Open").assertDoesNotExist()
                    return
                }
                ui.onNodeWithText("demo.test:22 · demo",substring = true).assertIsDisplayed()
                ui.onNode(hasText("Open") and hasClickAction()).performClick()
                ui.waitForIdle()
                assertEquals(2,launches)
                val second = Intent().setData(Uri.parse("content://selected.test/document/2"))
                assertTrue(registry.dispatchResult(code,Activity.RESULT_OK,second))
                ui.waitForIdle()
                assertEquals(0,confirmations)
                ui.onNodeWithText("demo.test:22 · demo",substring = true).assertIsDisplayed()
                ui.onNode(hasText("Import") and hasClickAction()).performClick()
                ui.waitForIdle()
                assertEquals(1,confirmations)
                ui.onNodeWithText("Import").assertDoesNotExist()
                return
            }
            ui.waitUntil(10_000) { screen?.uploadReview != null || (screen?.error ?: 0) != 0 }
            val restored = checkNotNull(screen)
            assertEquals(0,restored.error)
            assertEquals("example.txt",restored.uploadReview?.request?.single()?.name)
            assertEquals("/srv/demo",restored.uploadReview?.request?.single()?.folder)
            assertTrue(restored.history.isEmpty() && restored.transfer == null)
            assertEquals(1,launches)
        } finally {
            owner.pause().stop().destroy()
        }
    }
}
