package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.HostConfig

/** The actual Devices and Files destinations, with a local fake provider and no opened Android viewer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PhoneFileEntryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    class TreeProvider : ContentProvider() {
        @Volatile var denyListing = false
        @Volatile var nestedFolders = false
        @Volatile var reportType: () -> String? = { "text/plain" }
        val queries = AtomicInteger()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
            val root = DocumentsContract.buildChildDocumentsUriUsingTree(tree,"owned")
            val child = DocumentsContract.buildChildDocumentsUriUsingTree(tree,childId)
            val deep = DocumentsContract.buildChildDocumentsUriUsingTree(tree,deepId)
            assertTrue(uri == root || nestedFolders && (uri == child || uri == deep))
            queries.incrementAndGet()
            if (denyListing) throw SecurityException("fixture-only-folder-provider-details")
            return MatrixCursor(arrayOf(
                Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
                Document.COLUMN_FLAGS,Document.COLUMN_SIZE,
            )).apply {
                when (uri) {
                    root -> {
                        addRow(arrayOf<Any>("file","notes.txt","text/plain",0,24L))
                        if (nestedFolders) addRow(arrayOf(childId,"Provider child folder",Document.MIME_TYPE_DIR,0,null))
                    }
                    child -> addRow(arrayOf(deepId,"Provider grandchild",Document.MIME_TYPE_DIR,0,null))
                    deep -> addRow(arrayOf<Any>("only-deep","grandchild-note.txt","text/plain",0,17L))
                }
            }
        }
        override fun getType(uri: Uri): String? {
            assertEquals(document,uri)
            return reportType()
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected update")
    }

    @Test fun realFolderEntryOpensAnExplicitLocalReviewEvenWithASelectedRemoteWorkspace() = entry()
    @Test fun revokedGrantAndMissingViewerHaveVisibleLocalFailures() = entry(failViewer = true)
    @Test fun refusedFolderShowsHowToReselectAndDoesNotRetryOnResume() = entry(denyFolder = true)
    @Test fun selectedFileShowsGrantLossDuringTypeLookupWithoutOpeningAViewer() = entry(checkType = true)
    @Test fun headerAndSystemBackUseOnlyTheCurrentPhoneTreesRecordedParents() = entry(backNavigation = true)

    @Test fun chooserRefusesUnknownMimeDirectoriesPackagesAndNonContent() {
        assertNull(phoneDocumentChooser(document,null))
        assertNull(phoneDocumentChooser(document,"*/*"))
        assertNull(phoneDocumentChooser(document,"application/octet-stream"))
        assertNull(phoneDocumentChooser(document,Document.MIME_TYPE_DIR))
        assertNull(phoneDocumentChooser(document,"application/vnd.android.package-archive"))
        assertNull(phoneDocumentChooser(Uri.parse("file:///private/test"),"text/plain"))
    }

    private fun action(text: String) = ui.onNode(hasText(text) and hasClickAction())

    private fun waitForOpen() = ui.waitUntil(10_000) {
        ui.onAllNodes(hasText("Choose an app") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun focusDialog() = ui.runOnIdle {
        val root = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
    }

    private fun entry(
        failViewer: Boolean = false, denyFolder: Boolean = false, checkType: Boolean = false,
        backNavigation: Boolean = false,
    ) {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val provider = Robolectric.setupContentProvider(TreeProvider::class.java,authority)
        provider.denyListing = denyFolder
        provider.nestedFolders = backNavigation
        var page by mutableStateOf(Page.Devices)
        val readsAllowed = AtomicBoolean(true)
        var noViewer = false
        val opened = mutableListOf<Intent>()
        val context = object : ContextWrapper(activity) {
            override fun checkUriPermission(uri: Uri?, pid: Int, uid: Int, modeFlags: Int): Int {
                assertEquals(document,uri)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,modeFlags)
                return if (readsAllowed.get()) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            }

            override fun startActivity(intent: Intent) {
                if (noViewer) throw ActivityNotFoundException()
                opened += intent
            }
        }
        var code = 0
        var launches = 0
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>, input: I,
                options: ActivityOptionsCompat?) {
                assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE,contract.createIntent(activity,input).action)
                launches++
                code = requestCode
            }
        }
        val registryOwner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val cfg = HostConfig("demo","Demo","demo.test",22u,"demo","",false,false,30u,false)
        val remote = Host(cfg.id,cfg.name,"","",false,config = cfg)
        val connection = Connection(remote)
        val a = Actions(go = { page = it },back = { if (backNavigation) page = Page.Devices },
            panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = connection,covered = false,recent = emptyList(),record = {},integration = null,
            servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        try {
            activity.setContent { LauncherTheme {
                CompositionLocalProvider(LocalContext provides context,LocalActivityResultRegistryOwner provides registryOwner) {
                    Destination(Route(page,Page.More),a,remote,false,1,null)
                }
            } }
            action("Files").performClick()
            action("Browse a folder").performScrollTo().performClick()
            ui.waitForIdle()
            assertEquals(Page.PhoneFiles,page)
            fun chooseFolder(expectedLaunches: Int) {
                action("Choose folder").assertIsDisplayed().performClick()
                ui.waitForIdle()
                assertEquals(expectedLaunches,launches)
                ui.runOnIdle {
                    assertTrue(registry.dispatchResult(code,Activity.RESULT_OK,Intent().setData(tree)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)))
                }
            }
            chooseFolder(1)
            val denial = "Android didn’t grant access to this folder. Choose the folder again."
            if (denyFolder) {
                ui.waitUntil(10_000) { ui.onAllNodesWithText(denial).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(denial).assertIsDisplayed()
                ui.onNodeWithText("fixture-only-folder-provider-details",substring = true).assertDoesNotExist()
                ui.onNodeWithText("notes.txt").assertDoesNotExist()
                assertEquals(1,provider.queries.get())
                ui.runOnIdle {
                    provider.denyListing = false
                    controller.pause().stop().restart().start().resume().visible()
                }
                ui.onNodeWithText(denial).assertIsDisplayed()
                ui.onNodeWithText("notes.txt").assertDoesNotExist()
                assertEquals(1,launches)
                assertEquals(1,provider.queries.get())
                chooseFolder(2)
            }
            ui.waitUntil(10_000) { ui.onAllNodesWithText("notes.txt").fetchSemanticsNodes().isNotEmpty() }
            if (denyFolder) {
                ui.onNodeWithText(denial).assertDoesNotExist()
                assertEquals(2,provider.queries.get())
                assertTrue(opened.isEmpty())
                return
            }

            if (backNavigation) {
                fun focusActivity() = ui.runOnIdle {
                    val root = checkNotNull(activity.window.decorView.parent)
                    Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                }
                fun waitForFile(text: String) {
                    ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                }
                fun systemBack() {
                    ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
                    ui.waitForIdle()
                }
                val topBack = ui.onNode(hasContentDescription(activity.getString(R.string.back)) and hasClickAction())
                focusActivity()
                action("notes.txt").performClick()
                waitForOpen()
                focusDialog()
                @Suppress("DEPRECATION")
                fun backFromDialog() = ui.runOnIdle { checkNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
                backFromDialog()
                ui.onNodeWithText("Open this phone file?").assertDoesNotExist()
                focusActivity()
                action("Provider child folder").assertIsDisplayed().performClick()
                waitForFile("Provider grandchild")
                action("Provider grandchild").performClick()
                waitForFile("grandchild-note.txt")
                systemBack()
                waitForFile("Provider grandchild")
                ui.onNodeWithText("grandchild-note.txt").assertDoesNotExist()

                action("Choose folder").performClick()
                ui.waitForIdle()
                assertEquals(2,launches)
                ui.runOnIdle { assertTrue(registry.dispatchResult(code,Activity.RESULT_CANCELED,null)) }
                waitForFile("Provider grandchild")
                focusActivity()
                val oldHeader = topBack.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                val oldUp = action(activity.getString(R.string.file_up)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                topBack.performClick()
                waitForFile("notes.txt")
                action("Close folder").performClick()
                chooseFolder(3)
                waitForFile("notes.txt")
                action("Provider child folder").performClick()
                waitForFile("Provider grandchild")
                ui.runOnIdle { oldHeader(); oldUp() }
                action("Provider grandchild").assertIsDisplayed()
                topBack.performClick()
                waitForFile("notes.txt")
                topBack.performClick()
                ui.waitForIdle()
                assertEquals(Page.Devices,page)
                assertTrue(opened.isEmpty())
                return
            }

            if (checkType) {
                val opaque = "fixture-only-file-provider-details"
                fun inspect(message: String, type: () -> String?) {
                    val attempts = AtomicInteger()
                    ui.runOnIdle {
                        readsAllowed.set(true)
                        provider.reportType = { attempts.incrementAndGet(); type() }
                    }
                    action("notes.txt").performClick()
                    ui.waitUntil(10_000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(message).assertIsDisplayed()
                    ui.onNodeWithText(opaque,substring = true).assertDoesNotExist()
                    ui.onNodeWithText("Choose an app").assertIsNotEnabled()
                    action("Cancel").performClick()
                    ui.onNodeWithText("Open this phone file?").assertDoesNotExist()
                    assertEquals(1,attempts.get())
                    assertEquals(1,launches)
                    assertTrue(opened.isEmpty())
                }
                val lost = "Android no longer grants access to this file. Choose the folder again."
                inspect(lost) { readsAllowed.set(false); throw SecurityException(opaque) }
                inspect(lost) { readsAllowed.set(false); null }
                val unknown = "No supported file type was reported for this item."
                inspect(unknown) { null }
                inspect(unknown) { error(opaque) }
                return
            }

            action("notes.txt").performClick()
            ui.onNodeWithText("Open this phone file?").assertIsDisplayed()
            action("Review SFTP upload").assertDoesNotExist()
            assertTrue(opened.isEmpty())
            action("Cancel").performClick()
            ui.onNodeWithText("Open this phone file?").assertDoesNotExist()
            assertTrue(opened.isEmpty())
            action("notes.txt").performClick()
            waitForOpen()
            focusDialog()
            if (failViewer) {
                ui.runOnIdle { readsAllowed.set(false) }
                action("Choose an app").performClick()
                ui.onNodeWithText("Android no longer grants access",substring = true).assertIsDisplayed()
                assertTrue(opened.isEmpty())
                action("Cancel").performClick()
                ui.runOnIdle { readsAllowed.set(true); noViewer = true }
                action("notes.txt").performClick()
                waitForOpen()
                focusDialog()
                action("Choose an app").performClick()
                ui.onNodeWithText("Android could not open a viewer for this file.").assertIsDisplayed()
                assertTrue(opened.isEmpty())
            } else {
                action("Choose an app").performClick()
                ui.waitForIdle()
                val outer = opened.single()
                assertEquals(Intent.ACTION_CHOOSER,outer.action)
                @Suppress("DEPRECATION")
                val view = outer.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
                assertEquals(Intent.ACTION_VIEW,view.action)
                assertEquals(document,view.data)
                assertEquals("text/plain",view.type)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,view.flags)
                assertEquals(1,outer.clipData?.itemCount)
                assertEquals(document,outer.clipData?.getItemAt(0)?.uri)
                ui.onNodeWithText("notes.txt").assertIsDisplayed()
            }

            // The generic Files entry is still the remote view for this workspace.
            ui.runOnIdle { page = Page.Files }
            ui.onNodeWithText("Verify host").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private companion object {
        const val authority = "phone-files.test"
        const val childId = "provider:table/subtree"
        const val deepId = "virtual:an/unrelated/opaque/identifier"
        val tree: Uri = DocumentsContract.buildTreeDocumentUri(authority,"owned")
        val document: Uri = DocumentsContract.buildDocumentUriUsingTree(tree,"file")
    }
}
