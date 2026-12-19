package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.FILE_BLOCK_SIZE
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SftpFolderHistoryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun onlySuccessfulCanonicalVisitsAdvanceAndKeepTheStartingFolder() {
        val history = SftpFolderHistory()
        repeat(20) { index ->
            val shown = if (index == 0) null else "/item-" + (index - 1)
            val visit = history.browse("/requested-$index",shown)!!
            assertEquals(SftpFolderHistory.Result.Listed,visit.finish("/item-$index"))
        }
        var shown = "/item-19"
        val back = history.step(shown,false)!!
        assertEquals("/item-18",back.path)
        assertEquals(SftpFolderHistory.Result.Changed,back.finish("/relocated"))
        assertEquals(back.path,history.step(shown,false)?.path)
        assertFalse(history.hasStep(shown,true))
        repeat(15) {
            val visit = history.step(shown,false)!!
            shown = visit.path
            assertEquals(SftpFolderHistory.Result.Listed,visit.finish(shown))
        }
        assertEquals("/item-0",shown)
        assertFalse(history.hasStep(shown,false))
        assertEquals("/item-5",history.step(shown,true)?.path)
        assertTrue(history.hasStep(shown,true))
        val refresh = history.browse(shown,shown)!!
        assertEquals(SftpFolderHistory.Result.Listed,refresh.finish(shown))
        assertTrue(history.hasStep(shown,true))
        val forward = history.step(shown,true)!!
        val branch = history.browse("/branch",shown)!!
        assertEquals(SftpFolderHistory.Result.Listed,branch.finish("/branch"))
        assertEquals(SftpFolderHistory.Result.Stale,forward.finish(forward.path))
        assertFalse(history.hasStep("/branch",true))
    }

    @Test fun clearingOrRetiringDisqualifiesAnAlreadyStartedVisit() {
        val history = SftpFolderHistory()
        val first = history.browse("",null)!!
        history.clear()
        assertFalse(first.current())
        assertEquals(SftpFolderHistory.Result.Stale,first.finish("/home/demo"))
        history.browse("",null)!!.finish("/home/demo")
        val second = history.browse("/home/demo/elsewhere","/home/demo")!!
        history.retire()
        history.clear() // The departed pane must not become eligible again.
        assertNull(history.browse("",null))
        assertEquals(SftpFolderHistory.Result.Stale,second.finish("/home/demo/elsewhere"))
    }

    private open class HostPeer : Session(NoHandle) {
        var retired = false
        val requests = mutableListOf<String>()
        var missing = false
        var relocated = false
        var slow: CompletableDeferred<Unit>? = null
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary() = Summary("Linux",null,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }

        override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
            requests += path
            return when (path) {
                "" -> listing("/srv/demo","inside",EntryKind.DIRECTORY)
                "/srv/demo/inside" -> RemoteDirectory(path,listOf(
                    RemoteEntry("inside-" + requests.count { it == path },EntryKind.FILE,12uL,null,null,null,null),
                    RemoteEntry("tiny.txt",EntryKind.FILE,1uL,null,null,null,null),
                    RemoteEntry(".tiny-hidden",EntryKind.FILE,1uL,null,null,null,null),
                ),false)
                "/srv/demo" -> {
                    val held = slow
                    if (held != null) {
                        withContext(NonCancellable) { held.await() }
                        listing(path,"stale result")
                    } else {
                        if (missing) throw RemoteFileException.Missing()
                        if (relocated) listing("/srv/elsewhere","unreviewed listing")
                        else RemoteDirectory(path,listOf(RemoteEntry("fresh home",EntryKind.FILE,null,null,null,null,null),
                            RemoteEntry("inside",EntryKind.DIRECTORY,null,null,null,null,null)),false)
                    }
                }
                else -> error("Unexpected listing: $path")
            }
        }

        private fun listing(path: String, name: String, kind: EntryKind = EntryKind.FILE) =
            RemoteDirectory(path,listOf(RemoteEntry(name,kind,null,null,null,null,null)),false)
    }

    @Test fun postVaultFilesReloadPriorFoldersAndDiscardLateFocusAndOwnerResults() {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for the Shell activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val cfg = HostConfig("sftp-fixture","SFTP test host","host.test.invalid",22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(cfg),active = cfg.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(cfg.id to pin))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val peer = HostPeer()
        val replacement = HostPeer()
        val pending = CompletableDeferred<Unit>()
        val focusPending = CompletableDeferred<Unit>()
        var connection: Connection? = null
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun action(text: String) = ui.onNode(hasText(text) and hasClickAction())
        fun edge(id: Int) = ui.onNode(hasContentDescription(activity.getString(id)) and hasClickAction())
        fun click(node: SemanticsNodeInteraction) { node.assertIsEnabled().performClick(); settle() }
        fun systemBack() {
            ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            settle()
        }
        fun windowFocus(value: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
            settle()
            assertEquals(value,activity.window.decorView.hasWindowFocus())
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
        }
        fun signIn(session: HostPeer) {
            ui.runOnIdle {
                val route = checkNotNull(connection)
                scope.launch {
                    route.load(unlocked = true) { reviewed,fingerprint ->
                        assertEquals(cfg,reviewed)
                        assertEquals(pin,fingerprint)
                        session
                    }
                }
            }
            ui.waitUntil(5_000) { connection?.session === session }
            settle()
        }

        try {
            activity.enableEdgeToEdge()
            val preferences = LauncherPreferences(null)
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                    observeConnection = { connection = it })
            }
            settle()
            ui.onNode(hasText(cfg.name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            signIn(peer)
            action(activity.getString(R.string.files)).performScrollTo().performClick()
            settle()
            windowFocus(true)
            click(action(activity.getString(R.string.file_browse)))
            val back = edge(R.string.file_previous_folder)
            val forward = edge(R.string.file_next_folder)
            val headerBack = edge(R.string.back)
            back.assertIsNotEnabled()
            val done = action(activity.getString(R.string.explorer_done))
            fun hold(name: String) {
                action(name).assertIsDisplayed().performTouchInput { longClick() }
                settle()
                action(name).assertIsSelected()
                done.assertIsDisplayed()
                ui.onAllNodes(isDialog()).assertCountEquals(0)
            }
            fun selectedCount(number: Int) = ui.onNodeWithText(activity.getString(R.string.explorer_selected_count,number))
            hold("inside")
            selectedCount(1).assertIsDisplayed()
            edge(R.string.explorer_copy).assertIsNotEnabled()
            click(headerBack)
            done.assertDoesNotExist()
            action("inside").assertIsDisplayed()
            assertEquals(listOf(""),peer.requests)
            hold("inside")
            windowFocus(false)
            windowFocus(true)
            done.assertDoesNotExist()
            selectedCount(1).assertDoesNotExist()
            click(action("inside"))
            hold("inside-1")
            click(action("tiny.txt"))
            action("inside-1").assertIsSelected()
            action("tiny.txt").assertIsSelected()
            selectedCount(2).assertIsDisplayed()
            edge(R.string.explorer_copy).assertIsNotEnabled()
            edge(R.string.explorer_cut).assertIsNotEnabled()
            edge(R.string.explorer_rename).assertIsNotEnabled()

            click(edge(R.string.explorer_grid))
            action("inside-1").assertIsSelected()
            action("tiny.txt").assertIsSelected()
            click(action("tiny.txt"))
            action("tiny.txt").assertIsNotSelected()
            action("inside-1").assertIsSelected()
            selectedCount(1).assertIsDisplayed()
            edge(R.string.explorer_copy).assertIsEnabled()
            val select = action(activity.getString(R.string.explorer_select))
            val selectShown = action(activity.getString(R.string.explorer_select_shown))
            val previousSelectShown = requireNotNull(selectShown.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            click(selectShown)
            selectedCount(2).assertIsDisplayed()
            selectShown.assertIsNotEnabled()
            action("tiny.txt").assertIsSelected()
            ui.onNodeWithText(".tiny-hidden").assertDoesNotExist()
            edge(R.string.explorer_copy).assertIsNotEnabled()
            edge(R.string.explorer_cut).assertIsNotEnabled()
            edge(R.string.explorer_rename).assertIsNotEnabled()
            ui.onAllNodes(isDialog()).assertCountEquals(0)
            systemBack()
            done.assertDoesNotExist()
            selectShown.assertDoesNotExist()
            selectedCount(2).assertDoesNotExist()
            edge(R.string.explorer_paste).assertIsNotEnabled()

            click(select)
            ui.runOnIdle { previousSelectShown() }
            settle()
            selectedCount(0).assertIsDisplayed()
            click(done)

            val search = ui.onNode(hasSetTextAction())
            search.performTextReplacement("tiny")
            settle()
            click(select)
            click(selectShown)
            action("tiny.txt").assertIsSelected()
            selectedCount(1).assertIsDisplayed()
            ui.onNodeWithText("inside-1").assertDoesNotExist()
            ui.onNodeWithText(".tiny-hidden").assertDoesNotExist()
            click(edge(R.string.explorer_list))
            action("tiny.txt").assertIsSelected()
            search.performTextClearance()
            settle()
            done.assertDoesNotExist()
            action("inside-1").assertIsDisplayed()
            assertEquals(listOf("","/srv/demo/inside"),peer.requests)
            forward.assertIsNotEnabled()

            fun sortLabel(label: Int, ascending: Boolean) =
                action(activity.getString(if (ascending) R.string.explorer_ascending else R.string.explorer_descending,
                    activity.getString(label)))
            fun top(name: String) = ui.onNodeWithText(name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            assertTrue(top("inside-1") < top("tiny.txt"))
            click(sortLabel(R.string.explorer_by_name,true))
            ui.onAllNodes(isPopup()).assertCountEquals(0)
            assertTrue(activity.window.decorView.hasWindowFocus())
            click(action(activity.getString(R.string.explorer_by_size)))
            assertTrue(top("tiny.txt") < top("inside-1"))
            click(sortLabel(R.string.explorer_by_size,true))
            click(edge(R.string.explorer_sort_descending))
            sortLabel(R.string.explorer_by_size,false).assertIsDisplayed()
            assertTrue(top("inside-1") < top("tiny.txt"))
            click(sortLabel(R.string.explorer_by_size,false))
            edge(R.string.explorer_close_sort).assertIsDisplayed()
            click(headerBack)
            sortLabel(R.string.explorer_by_size,false).assertIsDisplayed()
            edge(R.string.explorer_close_sort).assertDoesNotExist()
            back.assertIsEnabled()
            forward.assertIsNotEnabled()
            assertEquals(listOf("","/srv/demo/inside"),peer.requests)

            ui.runOnIdle { peer.missing = true }
            click(back)
            ui.onNodeWithText(activity.getString(R.string.file_missing)).assertIsDisplayed()
            ui.onNodeWithText("inside-1").assertIsDisplayed()
            forward.assertIsNotEnabled()

            ui.runOnIdle { peer.missing = false; peer.relocated = true }
            click(back)
            ui.onNodeWithText(activity.getString(R.string.file_changed)).assertIsDisplayed()
            ui.onNodeWithText("unreviewed listing").assertDoesNotExist()
            forward.assertIsNotEnabled()

            ui.runOnIdle { peer.relocated = false }
            systemBack()
            ui.onNodeWithText("fresh home").assertIsDisplayed()
            click(forward)
            ui.onNodeWithText("inside-2").assertIsDisplayed()
            assertEquals(listOf("","/srv/demo/inside","/srv/demo","/srv/demo","/srv/demo","/srv/demo/inside"),peer.requests)

            val beforeLoss = back.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            ui.runOnIdle { peer.slow = focusPending }
            systemBack()
            systemBack()
            assertEquals(7,peer.requests.size)
            windowFocus(false)
            windowFocus(true)
            ui.runOnIdle { peer.slow = null; focusPending.complete(Unit) }
            settle()
            ui.onNodeWithText("stale result").assertDoesNotExist()
            ui.onNodeWithText("inside-2").assertIsDisplayed()
            back.assertIsNotEnabled()
            forward.assertIsNotEnabled()
            // Even an already captured activation cannot recover a removed location.
            ui.runOnIdle { beforeLoss() }
            assertEquals(7,peer.requests.size)
            // Only new deliberate visits reconstruct a trail.
            click(ui.onNode((hasText(activity.getString(R.string.file_up)) or
                hasContentDescription(activity.getString(R.string.file_up))) and hasClickAction()))
            click(action("inside"))
            ui.runOnIdle { peer.slow = pending }
            click(back)
            ui.runOnIdle {
                assertEquals(10,peer.requests.size)
                checkNotNull(connection).close()
            }
            settle()
            signIn(replacement)
            ui.runOnIdle { pending.complete(Unit) }
            settle()
            ui.onNodeWithText("stale result").assertDoesNotExist()
            back.assertDoesNotExist()
            forward.assertDoesNotExist()
            ui.onNodeWithText("inside-2").assertDoesNotExist()
            assertTrue(replacement.requests.isEmpty())
            click(action(activity.getString(R.string.file_browse)))
            click(action("inside"))
            click(headerBack)
            ui.onNodeWithText("fresh home").assertIsDisplayed()
            back.assertIsNotEnabled()
            click(headerBack)
            ui.onNode(hasText(cfg.name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            assertEquals(listOf("","/srv/demo/inside","/srv/demo"),replacement.requests)
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            focusPending.complete(Unit)
            pending.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    @Test fun postVaultCutRequiresReviewAndPreviewDoesNotSurviveAFocusOrOwnerChange() {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val config = HostConfig("sftp-clip-fixture","SFTP test host","host.test.invalid",22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val original = RemoteEntry("draft.txt",EntryKind.FILE,12uL,1u,384u,1000u,1000u)
        var current = original
        val moves = mutableListOf<String>()
        val reads = mutableListOf<Session>()
        var held: CompletableDeferred<String>? = null
        val lateFocus = CompletableDeferred<String>()
        val lateOwner = CompletableDeferred<String>()
        fun previewPeer() = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
                check(path.isEmpty() || path == "/srv/demo")
                return RemoteDirectory("/srv/demo",listOf(current),false)
            }
            override suspend fun previewRemoteText(folder: String, entry: RemoteEntry): String {
                assertEquals("/srv/demo",folder)
                assertEquals(current,entry)
                reads += this
                return held?.let { withContext(NonCancellable) { it.await() } } ?: "fresh reviewed preview"
            }

            override suspend fun moveRemoteFile(folder: String, entry: RemoteEntry, destination: String, name: String) {
                assertEquals(original,entry)
                assertEquals("/srv/demo",folder)
                assertEquals("/srv/demo",destination)
                moves += name
                current = entry.copy(name = name)
            }
        }
        val peer = previewPeer()
        val replacement = previewPeer()
        var connection: Connection? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun action(text: String) = ui.onNode(hasText(text) and hasClickAction())
        fun click(node: SemanticsNodeInteraction) { node.assertIsEnabled().performClick(); settle() }
        fun focus(root: Any, focused: Boolean) {
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused) }
            settle()
        }
        fun details(name: String) {
            click(ui.onNode(hasContentDescription(activity.getString(R.string.explorer_entry_details,name)) and hasClickAction()))
            focus(checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent),true)
        }
        fun readCurrent() {
            details(current.name)
            click(ui.onNode(hasText(activity.getString(R.string.file_preview)) and hasClickAction() and hasAnyAncestor(isDialog())))
        }
        fun connect(owner: Session) {
            ui.runOnIdle {
                scope.launch {
                    checkNotNull(connection).load(unlocked = true) { host,pinned ->
                        assertEquals(config,host)
                        assertEquals(pin,pinned)
                        owner
                    }
                }
            }
            ui.waitUntil(5_000) { connection?.session === owner }
            settle()
        }
        try {
            assertNotEquals(0L,ticket)
            activity.enableEdgeToEdge()
            val preferences = LauncherPreferences(null)
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                    observeConnection = { connection = it })
            }
            settle()
            connect(peer)
            action(activity.getString(R.string.files)).performScrollTo().performClick()
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            focus(root,true)
            click(action(activity.getString(R.string.file_browse)))
            details("draft.txt")
            click(ui.onNode(hasText(activity.getString(R.string.explorer_cut)) and hasClickAction() and hasAnyAncestor(isDialog())))
            focus(root,true)
            ui.runOnIdle { assertTrue(moves.isEmpty()) }
            val paste = ui.onNode(hasContentDescription(activity.getString(R.string.explorer_paste)) and hasClickAction())
            val confirm = ui.onNode(hasText(activity.getString(R.string.file_confirm)) and hasClickAction() and hasAnyAncestor(isDialog()))
            val back = ui.onNode(hasText(activity.getString(R.string.back)) and hasClickAction() and hasAnyAncestor(isDialog()))
            fun beginPaste(name: String): Any {
                click(paste)
                val dialogRoot = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
                focus(dialogRoot,true)
                confirm.assertIsNotEnabled()
                ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                settle()
                confirm.assertIsEnabled()
                ui.runOnIdle { assertTrue(moves.isEmpty()) }
                return dialogRoot
            }
            beginPaste("canceled.txt")
            val canceledConfirm = confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            val canceledBack = back.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            click(back)
            focus(root,true)
            ui.runOnIdle {
                canceledConfirm()
                assertTrue(moves.isEmpty())
            }
            confirm.assertDoesNotExist()
            paste.assertIsEnabled()

            val blurredRoot = beginPaste("blurred.txt")
            ui.runOnIdle {
                canceledBack()
                canceledConfirm()
                assertTrue(moves.isEmpty())
            }
            confirm.assertIsEnabled()
            val blurredConfirm = confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            focus(blurredRoot,false)
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
            focus(root,true)
            ui.runOnIdle {
                blurredConfirm()
                assertTrue(moves.isEmpty())
            }
            confirm.assertDoesNotExist()
            paste.assertIsEnabled()

            beginPaste("moved.txt")
            click(confirm)
            ui.runOnIdle { assertEquals(listOf("moved.txt"),moves) }
            ui.onNodeWithText("moved.txt").assertIsDisplayed()
            paste.assertIsNotEnabled()
            focus(root,true)

            ui.runOnIdle { held = lateFocus }
            readCurrent()
            ui.waitUntil(5_000) { reads.size == 1 }
            ui.onNode(hasText(activity.getString(R.string.file_busy)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            focus(checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent),false)
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
            focus(root,true)
            ui.runOnIdle { held = null; lateFocus.complete("discarded after focus loss") }
            settle()
            ui.onNodeWithText("discarded after focus loss").assertDoesNotExist()
            assertEquals(listOf(peer),reads)

            ui.runOnIdle { held = lateOwner }
            readCurrent()
            ui.waitUntil(5_000) { reads.size == 2 }
            ui.runOnIdle { checkNotNull(connection).close() }
            settle()
            connect(replacement)
            focus(root,true)
            ui.runOnIdle { held = null; lateOwner.complete("discarded after session replacement") }
            settle()
            ui.onNodeWithText("discarded after session replacement").assertDoesNotExist()
            assertEquals(listOf(peer,peer),reads)

            click(ui.onNode(hasContentDescription(activity.getString(R.string.refresh)) and hasClickAction()))
            readCurrent()
            ui.onNodeWithText("fresh reviewed preview").assertIsDisplayed()
            assertEquals(listOf(peer,peer,replacement),reads)
            click(ui.onNode(hasText(activity.getString(R.string.back)) and hasClickAction() and hasAnyAncestor(isDialog())))
            ui.onNodeWithText("fresh reviewed preview").assertDoesNotExist()
            ui.onNodeWithText(activity.getString(R.string.file_info)).assertIsDisplayed()
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            lateFocus.complete("")
            lateOwner.complete("")
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    @Test fun acknowledgedRenameCannotPublishAnOldSessionsRefreshNoticeOnItsReplacement() =
        renameOutcome(replace = true)

    @Test fun acknowledgedRenameStillReportsSavedWhenItsOwnRefreshFails() =
        renameOutcome(replace = false)

    @Test fun timedOutRenameRequiresAnExplicitInspectionInsteadOfReportingFailureOrSuccess() =
        renameOutcome(replace = false,opaque = RemoteFileException.TimedOut())

    @Test fun unacknowledgedRenameCannotShowTheWarningInItsReplacementSession() =
        renameOutcome(replace = true,opaque = RemoteFileException.Unavailable())

    private fun renameOutcome(replace: Boolean, opaque: RemoteFileException? = null) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val config = HostConfig("rename-owner","SFTP rename fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val original = RemoteEntry("notes.txt",EntryKind.FILE,1uL,1u,384u,1000u,1000u)
        val requests = mutableListOf<Pair<Session,String>>()
        val listings = AtomicInteger()
        val refreshing = CompletableDeferred<Unit>()
        val mutationStarted = CompletableDeferred<Unit>()
        val releaseRemote = CompletableDeferred<Unit>()
        val peer = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
                listings.incrementAndGet()
                if (path == "/srv/demo") {
                    refreshing.complete(Unit)
                    releaseRemote.await()
                    throw RemoteFileException.Unavailable()
                }
                assertEquals("",path)
                val entry = if (requests.isEmpty()) original else original.copy(name = "renamed.txt")
                return RemoteDirectory("/srv/demo",listOf(entry),false)
            }

            override suspend fun moveRemoteFile(folder: String, entry: RemoteEntry, destination: String, name: String) {
                assertEquals("/srv/demo",folder)
                assertEquals("/srv/demo",destination)
                assertEquals(original,entry)
                requests += this to name
                if (opaque != null) {
                    mutationStarted.complete(Unit)
                    releaseRemote.await()
                    throw opaque
                }
            }
        }
        val replacement = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
                listings.incrementAndGet()
                assertEquals(if (opaque == null) "" else "/srv/demo",path)
                return RemoteDirectory("/srv/demo",listOf(original.copy(name = "replacement listing.txt")),false)
            }

            override suspend fun moveRemoteFile(folder: String, entry: RemoteEntry, destination: String, name: String) {
                fail("The replaced owner must not replay Rename")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        var connection: Connection? = null
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun focus(root: Any) {
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true) }
            settle()
        }
        fun focusDialog() = focus(checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent))
        fun action(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun dialogAction(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction() and hasAnyAncestor(isDialog()))
        fun click(node: SemanticsNodeInteraction) { node.assertIsDisplayed().assertIsEnabled().performClick(); settle() }
        fun signIn(owner: Session) {
            ui.runOnIdle {
                scope.launch {
                    checkNotNull(connection).load(unlocked = true) { host,pinned ->
                        assertEquals(config,host); assertEquals(pin,pinned); owner
                    }
                }
            }
            ui.waitUntil(5_000) { connection?.session === owner }
            settle()
        }
        try {
            assertNotEquals(0L,ticket)
            activity.enableEdgeToEdge()
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = LauncherPreferences(null),
                    observeConnection = { connection = it })
            }
            settle()
            signIn(peer)
            val sameConnection = connection
            click(action(R.string.files).performScrollTo())
            val root = checkNotNull(activity.window.decorView.parent)
            focus(root)
            click(action(R.string.file_browse))
            val details = activity.getString(R.string.explorer_entry_details,original.name)
            ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(details).fetchSemanticsNodes().isNotEmpty() }
            click(ui.onNode(hasContentDescription(details) and hasClickAction()))
            focusDialog()
            click(dialogAction(R.string.explorer_rename).performScrollTo())
            focusDialog()
            ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("renamed.txt")
            settle()
            assertTrue(requests.isEmpty())
            click(dialogAction(R.string.file_confirm))
            if (opaque != null) {
                ui.waitUntil(5_000) { mutationStarted.isCompleted }
                if (replace) {
                    ui.runOnIdle { checkNotNull(connection).close() }
                    signIn(replacement)
                    assertSame(sameConnection,connection)
                }
                releaseRemote.complete(Unit)
                focus(root)
                val uncertain = activity.getString(R.string.file_change_unconfirmed)
                if (replace) {
                    ui.waitUntil(5_000) {
                        ui.onAllNodesWithText(activity.getString(R.string.file_busy)).fetchSemanticsNodes().isEmpty()
                    }
                    ui.onNodeWithText(uncertain).assertDoesNotExist()
                } else {
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(uncertain).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(uncertain).assertIsDisplayed()
                    ui.onNodeWithText(original.name).assertDoesNotExist()
                }
                ui.onNodeWithText(activity.getString(R.string.file_applied)).assertDoesNotExist()
                ui.onNodeWithText(activity.getString(R.string.file_refresh_failed)).assertDoesNotExist()
                assertEquals(1,listings.get())
                assertEquals(listOf(peer to "renamed.txt"),requests)
                val inspect = if (replace)
                    ui.onNode(hasContentDescription(activity.getString(R.string.refresh)) and hasClickAction())
                    else action(R.string.file_browse)
                click(inspect)
                val actual = if (replace) "replacement listing.txt" else "renamed.txt"
                ui.waitUntil(5_000) { ui.onAllNodesWithText(actual).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(actual).assertIsDisplayed()
                assertEquals(2,listings.get())
                assertEquals(listOf(peer to "renamed.txt"),requests)
                return
            }
            ui.waitUntil(5_000) { refreshing.isCompleted }
            val applied = activity.getString(R.string.file_applied)
            val needsRefresh = activity.getString(R.string.file_refresh_failed)
            ui.onNodeWithText(applied).assertIsDisplayed()
            if (replace) {
                ui.runOnIdle { checkNotNull(connection).close() }
                settle()
                ui.onNodeWithText(applied).assertDoesNotExist()
                signIn(replacement)
                assertSame(sameConnection,connection)
                ui.onNodeWithText(applied).assertDoesNotExist()
            }
            releaseRemote.complete(Unit)
            focus(root)
            if (replace) {
                ui.waitUntil(5_000) {
                    ui.onAllNodes(hasText(activity.getString(R.string.file_browse)) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithText(applied).assertDoesNotExist()
                ui.onNodeWithText(needsRefresh).assertDoesNotExist()
            } else {
                ui.waitUntil(5_000) { ui.onAllNodesWithText(needsRefresh).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(needsRefresh).assertIsDisplayed()
            }
            val expectedListing = if (replace) "replacement listing.txt" else "renamed.txt"
            ui.onNodeWithText(expectedListing).assertDoesNotExist()
            click(action(R.string.file_browse))
            ui.waitUntil(5_000) { ui.onAllNodesWithText(expectedListing).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(expectedListing).assertIsDisplayed()
            assertEquals(listOf(peer to "renamed.txt"),requests)
        } finally {
            releaseRemote.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    @Test fun compressionUsesSourceProgressUntilTheArchiveIsAcknowledged() = compressAndWaitForAck(1uL)
    @Test fun completedEmptySourceArchiveStillLabelsTheSourceByteCount() = compressAndWaitForAck(0uL)

    private fun compressAndWaitForAck(bytes: ULong) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val config = HostConfig("zip-fixture","SFTP ZIP fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val entry = RemoteEntry("notes.txt",EntryKind.FILE,bytes,1u,384u,1000u,1000u)
        val reads = AtomicInteger()
        val archiveBytes = AtomicInteger()
        val publishing = CompletableDeferred<Unit>()
        val ack = CompletableDeferred<Unit>()
        val peer = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
                check(path.isEmpty() || path == "/srv/demo")
                return RemoteDirectory("/srv/demo",listOf(entry),false)
            }
            override suspend fun beginRemoteDownload(folder: String, entry: RemoteEntry): RemoteTransfer {
                assertEquals("/srv/demo",folder)
                assertEquals("notes.txt",entry.name)
                assertEquals(bytes,entry.size)
                assertEquals(1,reads.incrementAndGet())
                return object : RemoteTransfer(NoHandle) {
                    private var sent = false
                    override suspend fun readBlock(): ByteArray {
                        if (sent || bytes == 0uL) return byteArrayOf()
                        sent = true
                        return byteArrayOf(42)
                    }
                }
            }
            override suspend fun beginRemoteUpload(folder: String, name: String, size: ULong?): RemoteTransfer {
                assertEquals("/srv/demo",folder)
                assertEquals("notes.txt.zip",name)
                checkNotNull(size)
                assertTrue(size > bytes)
                return object : RemoteTransfer(NoHandle) {
                    override suspend fun writeBlock(bytes: ByteArray) { archiveBytes.addAndGet(bytes.size) }
                    override suspend fun endUpload(publish: Boolean) {
                        if (!publish) return
                        assertEquals(size,archiveBytes.get().toULong())
                        assertTrue(publishing.complete(Unit))
                        ack.await()
                    }
                }
            }
        }
        var connection: Connection? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun focus(viewRoot: Any) {
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(true) }
            settle()
        }
        fun click(node: SemanticsNodeInteraction) { node.assertIsDisplayed().assertIsEnabled().performClick(); settle() }
        fun action(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun reviewAction(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction() and hasAnyAncestor(isDialog()))
        fun focusDialog() = focus(checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent))
        try {
            assertNotEquals(0L,ticket)
            activity.enableEdgeToEdge()
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = LauncherPreferences(null),
                    observeConnection = { connection = it })
            }
            settle()
            ui.runOnIdle {
                scope.launch {
                    checkNotNull(connection).load(unlocked = true) { reviewed,fingerprint ->
                        assertEquals(config,reviewed); assertEquals(pin,fingerprint); peer
                    }
                }
            }
            ui.waitUntil(5_000) { connection?.session === peer }
            click(action(R.string.files).performScrollTo())
            focus(checkNotNull(activity.window.decorView.parent))
            click(action(R.string.file_browse))
            val details = activity.getString(R.string.explorer_entry_details,entry.name)
            ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(details).fetchSemanticsNodes().isNotEmpty() }
            click(ui.onNode(hasContentDescription(details) and hasClickAction()))
            focusDialog()
            click(reviewAction(R.string.explorer_compress).performScrollTo())
            focusDialog()
            assertEquals(0,reads.get())
            click(reviewAction(R.string.file_confirm))
            ui.waitUntil(7_000) { publishing.isCompleted }
            settle()
            val size = Formatter.formatShortFileSize(activity,bytes.toLong())
            val completed = activity.getString(R.string.file_finished)
            ui.onNodeWithText(completed).assertDoesNotExist()
            ui.onNodeWithText(activity.getString(R.string.file_compress_source_progress,size,size)).assertIsDisplayed()
            if (bytes != 0uL) {
                val finalizing = activity.getString(R.string.file_compress_finalizing)
                ui.onNodeWithText(finalizing).assertIsDisplayed()
                click(action(R.string.file_remote))
                val ribbon = activity.getString(R.string.explorer_transfer_title,finalizing,"notes.txt.zip")
                ui.onNodeWithText(activity.getString(R.string.explorer_percent,100)).assertDoesNotExist()
                click(ui.onNode(hasText(ribbon) and hasClickAction()))
            }
            ack.complete(Unit)
            ui.waitUntil(7_000) { ui.onAllNodesWithText(completed).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(completed).assertIsDisplayed()
            val source = activity.getString(R.string.file_compress_source_read,size)
            ui.onNodeWithText(source,substring = true).assertIsDisplayed()
            assertEquals(1,reads.get())
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            ack.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    class DownloadDestination : ContentProvider() {
        val writes = AtomicInteger()
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)).apply {
                assertEquals(document,uri)
                addRow(arrayOf<Any>(name,file(requireNotNull(context).cacheDir).length()))
            }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            assertEquals(document,uri)
            assertEquals("wt",mode)
            assertEquals(1,writes.incrementAndGet())
            return ParcelFileDescriptor.open(file(requireNotNull(context).cacheDir),
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected update")

        companion object {
            const val authority = "sftp-download.fixture"
            const val name = "android-copy.txt"
            val document: Uri = Uri.parse("content://$authority/document/inert-id")
            fun file(cache: File) = File(cache,"verified-download-fixture.txt")
        }
    }

    @Test fun remoteDownloadShowsTheActualAndroidDestinationNameBeforeAndAfterWriting() = downloadReview()
    @Test fun replacedSessionCannotAdoptShownDownloadReview() = downloadReview(ReviewLoss.Session)
    @Test fun blurredDownloadDialogCannotStartAQueuedWriteEvenAfterRefocus() = downloadReview(ReviewLoss.Window)

    private enum class ReviewLoss { Session, Window }

    private fun downloadReview(lost: ReviewLoss? = null) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val provider = Robolectric.setupContentProvider(DownloadDestination::class.java,DownloadDestination.authority)
        val local = DownloadDestination.file(activity.cacheDir)
        val bytes = byteArrayOf(7,42,11)
        val entry = RemoteEntry("remote.txt",EntryKind.FILE,bytes.size.toULong(),1u,384u,1000u,1000u)
        val config = HostConfig("sftp-download","Download fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val reader = CompletableDeferred<Unit>()
        val eof = CompletableDeferred<Unit>()
        val starts = AtomicInteger()
        val source = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/srv/demo",listOf(entry),false)
        }
        val peer = object : HostPeer() {
            override suspend fun beginRemoteDownload(folder: String, entry: RemoteEntry): RemoteTransfer {
                assertEquals("/srv/demo",folder)
                assertEquals("remote.txt",entry.name)
                assertEquals(bytes.size.toULong(),entry.size)
                assertEquals(1,starts.incrementAndGet())
                return object : RemoteTransfer(NoHandle) {
                    private var sent = false
                    override suspend fun readBlock(): ByteArray {
                        if (!sent) { sent = true; return bytes.copyOf() }
                        reader.complete(Unit)
                        eof.await()
                        return byteArrayOf()
                    }
                }
            }
        }
        var request: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                                        input: I, options: ActivityOptionsCompat?) {
                check(request == null)
                val intent = contract.createIntent(activity,input)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT,intent.action)
                assertEquals("application/octet-stream",intent.type)
                assertEquals(entry.name,intent.getStringExtra(Intent.EXTRA_TITLE))
                request = requestCode
            }
        }
        val picker = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        var connection: Connection? = null
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun focus(root: Any) {
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true) }
            settle()
        }
        fun focusDialog() = focus(checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent))
        fun action(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun download() = ui.onNode(hasText(activity.getString(R.string.file_download)) and hasClickAction() and hasAnyAncestor(isDialog()))
        fun tap(node: SemanticsNodeInteraction) { node.assertIsDisplayed().assertIsEnabled().performClick(); settle() }
        fun signIn(owner: Session) {
            ui.runOnIdle {
                scope.launch {
                    checkNotNull(connection).load(unlocked = true) { host,fingerprint ->
                        assertEquals(config,host); assertEquals(pin,fingerprint); owner
                    }
                }
            }
            ui.waitUntil(5_000) { connection?.session === owner }
            settle()
        }
        try {
            assertNotEquals(0L,ticket)
            activity.enableEdgeToEdge()
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    Shell(emptyList(),linked = false,initial = workspaces,preferences = LauncherPreferences(null),
                        observeConnection = { connection = it })
                }
            }
            settle()
            signIn(source)
            tap(action(R.string.files).performScrollTo())
            focus(checkNotNull(activity.window.decorView.parent))
            tap(action(R.string.file_browse))
            val details = activity.getString(R.string.explorer_entry_details,entry.name)
            ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(details).fetchSemanticsNodes().isNotEmpty() }
            tap(ui.onNode(hasContentDescription(details) and hasClickAction()))
            focusDialog()
            tap(download())
            ui.waitUntil(5_000) { request != null }
            ui.runOnIdle {
                assertTrue(local.createNewFile())
                val picked = Intent().setData(DownloadDestination.document).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                assertTrue(registry.dispatchResult(checkNotNull(request),Activity.RESULT_OK,picked))
            }
            ui.waitUntil(5_000) { connection?.session == null }
            signIn(peer)
            val title = activity.getString(R.string.file_review_download)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("/srv/demo/remote.txt").assertIsDisplayed()
            ui.onNodeWithText(DownloadDestination.name).assertIsDisplayed()
            assertEquals(0,starts.get())
            assertEquals(0,provider.writes.get())
            focusDialog()
            if (lost != null) {
                val stale = checkNotNull(download().assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                val dialog = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
                ui.runOnIdle {
                    if (lost == ReviewLoss.Window) {
                        Shadow.extract<ShadowViewRootImpl>(dialog).callWindowFocusChanged(false)
                    } else {
                        val current = checkNotNull(connection)
                        val replacement = object : HostPeer() {
                            override suspend fun beginRemoteDownload(folder: String, entry: RemoteEntry): RemoteTransfer {
                                starts.incrementAndGet()
                                error("a stale review reached the replacement session")
                            }
                        }
                        current.close()
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            current.load(unlocked = true) { host,fingerprint ->
                                assertEquals(config,host); assertEquals(pin,fingerprint); replacement
                            }
                        }
                        assertSame(replacement,current.session)
                    }
                    assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
                    stale()
                }
                settle()
                ui.onNodeWithText(title).assertDoesNotExist()
                focus(checkNotNull(activity.window.decorView.parent))
                ui.runOnIdle { stale() }
                settle()
                assertEquals(0,starts.get())
                assertEquals(0,provider.writes.get())
                return
            }
            tap(download())
            ui.waitUntil(5_000) { reader.isCompleted }
            val finished = activity.getString(R.string.file_finished)
            ui.onNodeWithText(DownloadDestination.name).assertIsDisplayed()
            ui.onNodeWithText(finished).assertDoesNotExist()
            eof.complete(Unit)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(finished).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(DownloadDestination.name).assertIsDisplayed()
            ui.onNodeWithText(entry.name).assertDoesNotExist()
            ui.onNodeWithText(DownloadDestination.authority,substring = true).assertDoesNotExist()
            assertArrayEquals(bytes,local.readBytes())
            assertEquals(1,starts.get())
            assertEquals(1,provider.writes.get())
        } finally {
            eof.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    class TransferDocuments : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)).apply {
                val name = requireNotNull(uri.lastPathSegment)
                val size = when (name) {
                    "unknown.txt" -> null
                    "progress.txt" -> 2L * FILE_BLOCK_SIZE
                    else -> 1L
                }
                addRow(arrayOf<Any?>(name,size))
            }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "r")
            val file = File(requireNotNull(context).cacheDir,"sftp-progress-fixture.txt")
            val bytes = if (uri.lastPathSegment == "progress.txt") ByteArray(2 * FILE_BLOCK_SIZE) { 42 }
                else byteArrayOf(42)
            file.writeBytes(bytes)
            return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected update")
    }

    @Test fun lateFinalizationOnAReplacedConnectionIsUnconfirmedAndLeavesPriorCompletedItems() =
        interruptedUpload(finalizing = true)

    @Test fun lateUploadProgressOnAReplacedConnectionCannotAddAcknowledgedBytesOrPublish() =
        interruptedUpload(finalizing = false)

    @Test fun unknownUploadTotalIsIndeterminateAndInterruptionStaysUnconfirmed() =
        interruptedUpload(finalizing = false, unknown = true)

    @Test fun acknowledgedBytesShowActualUploadPercentageBeforeInterruption() =
        interruptedUpload(finalizing = false, partial = true)

    private fun interruptedUpload(finalizing: Boolean, unknown: Boolean = false, partial: Boolean = false) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val authority = "sftp-transfer.fixture"
        Robolectric.setupContentProvider(TransferDocuments::class.java,authority)
        val cfg = HostConfig("sftp-transfer-fixture","SFTP fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(cfg),active = cfg.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(cfg.id to pin))
        var connection: Connection? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        val waiting = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val opened = Collections.synchronizedList(mutableListOf<String>())
        val published = Collections.synchronizedList(mutableListOf<String>())
        val second = when {
            unknown -> "unknown.txt"
            partial -> "progress.txt"
            else -> "second.txt"
        }
        var code: Int? = null
        val picker = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                                        input: I, options: ActivityOptionsCompat?) {
                check(code == null)
                assertEquals(Intent.ACTION_OPEN_DOCUMENT,contract.createIntent(activity,input).action)
                code = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = picker }
        class Attempt(private val name: String) {
            private var blocks = 0

            private suspend fun hold() {
                waiting.complete(Unit)
                withContext(NonCancellable) { returned.await() }
            }

            suspend fun write(bytes: ByteArray) {
                blocks++
                if (name == "progress.txt") assertEquals(FILE_BLOCK_SIZE,bytes.size)
                else assertArrayEquals(byteArrayOf(42),bytes)
                if (name == second && !finalizing && (!partial || blocks == 2)) hold()
            }

            suspend fun publish() {
                published += name
                if (name == second && finalizing) hold()
            }
        }
        val peer = object : HostPeer() {
            override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/srv/demo",emptyList(),false)

            override suspend fun beginRemoteUpload(folder: String, name: String, size: ULong?): RemoteTransfer {
                assertEquals("/srv/demo",folder)
                assertEquals("unknown.txt",name)
                assertNull(size)
                val attempt = Attempt(name)
                opened += name
                return object : RemoteTransfer(NoHandle) {
                    override suspend fun writeBlock(bytes: ByteArray) = attempt.write(bytes)
                    override suspend fun endUpload(publish: Boolean) { if (publish) attempt.publish() }
                }
            }

            override fun prepareScopedUpload(folder: String, name: String, size: ULong): ScopedRemoteUpload {
                assertEquals("/srv/demo",folder)
                assertNotEquals("unknown.txt",name)
                assertEquals(if (name == "progress.txt") (2 * FILE_BLOCK_SIZE).toULong() else 1uL,size)
                val attempt = Attempt(name)
                return object : ScopedRemoteUpload(NoHandle) {
                    override suspend fun start() { opened += name }
                    override suspend fun writeBlock(bytes: ByteArray) = attempt.write(bytes)
                    override suspend fun publish() = attempt.publish()
                    override suspend fun discard() = Unit
                    override fun revoke() = Unit
                }
            }
        }
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun click(node: SemanticsNodeInteraction) { node.assertIsEnabled().performClick(); settle() }
        fun signIn(owner: Session) {
            ui.runOnIdle {
                scope.launch {
                    checkNotNull(connection).load(unlocked = true) { reviewed,fingerprint ->
                        assertEquals(cfg,reviewed)
                        assertEquals(pin,fingerprint)
                        owner
                    }
                }
            }
            ui.waitUntil(7_000) { connection?.session === owner }
            settle()
        }
        fun label(id: Int) = ui.onNodeWithText(activity.getString(id))
        try {
            assertNotEquals(0L,ticket)
            activity.enableEdgeToEdge()
            val preferences = LauncherPreferences(null)
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                        observeConnection = { connection = it })
                }
            }
            settle()
            val original = object : HostPeer() {
                override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/srv/demo",emptyList(),false)
            }
            signIn(original)
            ui.onNode(hasText(activity.getString(R.string.files)) and hasClickAction()).performScrollTo().performClick()
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true) }
            settle()
            click(ui.onNode(hasText(activity.getString(R.string.file_browse)) and hasClickAction()))
            click(ui.onNode(hasContentDescription(activity.getString(R.string.file_upload)) and hasClickAction()))
            val docs = listOf("first.txt",second,"third.txt")
            fun picked(name: String) = ClipData.Item(Uri.parse("content://$authority/document/$name"))
            val result = Intent().apply {
                clipData = ClipData("files",arrayOf("text/plain"),picked(docs[0])).apply {
                    docs.drop(1).forEach { addItem(picked(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ui.runOnIdle { assertTrue(picker.dispatchResult(checkNotNull(code),Activity.RESULT_OK,result)) }
            ui.waitUntil(7_000) { connection?.session == null }
            signIn(peer)
            val review = activity.getString(R.string.file_review_upload)
            ui.waitUntil(7_000) { ui.onAllNodesWithText(review).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(opened.isEmpty())
            viewerWindowFocus(true)
            settle()
            click(ui.onNode(hasText(activity.getString(R.string.file_upload)) and hasClickAction() and hasAnyAncestor(isDialog())))
            ui.waitUntil(7_000) { waiting.isCompleted }
            settle()
            ui.onNode(hasText(activity.getString(R.string.file_transfers)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab)).assertIsSelected()
            label(R.string.file_transfer_active).assertIsDisplayed()
            label(R.string.file_transfer_cancel).assertIsDisplayed().assertIsEnabled()
            ui.onNodeWithText(activity.getString(R.string.file_transfer_direction,
                activity.getString(R.string.phone),activity.getString(R.string.file_remote))).assertIsDisplayed()
            val indeterminate = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo.Indeterminate)
            when {
                unknown -> {
                    label(R.string.file_unknown).assertIsDisplayed()
                    ui.onNode(indeterminate).assertIsDisplayed()
                    ui.onNodeWithText(activity.getString(R.string.explorer_percent,0)).assertDoesNotExist()
                }
                finalizing -> {
                    label(R.string.file_transfer_confirming).assertIsDisplayed()
                    ui.onNode(indeterminate).assertIsDisplayed()
                    ui.onNodeWithText(activity.getString(R.string.explorer_percent,100)).assertDoesNotExist()
                }
                else -> ui.onNodeWithText(activity.getString(R.string.explorer_percent,if (partial) 50 else 0))
                    .assertIsDisplayed()
            }
            val list = ui.onNode(hasScrollToIndexAction())
            val finished = hasText(activity.getString(R.string.file_finished))
            if (!label(R.string.file_finished).isDisplayed()) list.performScrollToNode(finished)
            label(R.string.file_finished).assertIsDisplayed()
            val queued = activity.getString(R.string.file_waiting,1)
            if (!ui.onNodeWithText(queued).isDisplayed()) list.performScrollToNode(hasText(queued))
            ui.onNodeWithText(queued).assertIsDisplayed()
            assertEquals(docs.take(2),opened.toList())
            ui.runOnIdle { checkNotNull(connection).close() }
            signIn(HostPeer())
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
            returned.complete(Unit)
            val unconfirmed = activity.getString(R.string.file_unconfirmed)
            ui.waitUntil(7_000) { ui.onAllNodesWithText(unconfirmed).fetchSemanticsNodes().isNotEmpty() }
            settle()
            ui.onAllNodesWithText(activity.getString(R.string.file_finished)).assertCountEquals(1)
            label(R.string.file_unconfirmed).assertIsDisplayed()
            label(R.string.file_skipped).assertIsDisplayed()
            label(R.string.file_unconfirmed_help).assertIsDisplayed()
            val noBytes = activity.getString(R.string.file_upload) + " · " + Formatter.formatShortFileSize(activity,0)
            ui.onAllNodesWithText(noBytes).assertCountEquals(if (finalizing || partial) 1 else 2)
            assertEquals(docs.take(2),opened.toList())
            assertEquals(docs.take(if (finalizing) 2 else 1),published.toList())
        } finally {
            returned.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }
}
