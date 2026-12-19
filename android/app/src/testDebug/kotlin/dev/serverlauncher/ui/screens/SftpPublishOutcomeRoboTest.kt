package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import java.util.Collections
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SftpPublishOutcomeRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun lostFinalAckIsUnconfirmedWhileTheExactSessionStaysConnected() = upload(End.LostAck)
    @Test fun definiteFinalRejectionIsNotReportedAsUnconfirmed() = upload(End.Rejected)
    @Test fun stoppingBeforePublishRemainsCancelledAndUsesExistingCleanup() = upload(End.BeforePublish)
    @Test fun stoppingWhileAwaitingFinalAckIsUnconfirmedAndDoesNotCleanUp() = upload(End.AfterPublish)

    @Test fun confirmedSecondItemIsNotRelabeledWhenOwnerLeavesBeforeResultDisplay() = upload(End.ConfirmedThenLeft)

    @Test fun rejectedScopedStartNeverFallsBackToTheLegacyUpload() = upload(End.StartRejected)

    private enum class End { LostAck, Rejected, BeforePublish, AfterPublish, ConfirmedThenLeft, StartRejected }

    private open class Peer : Session(NoHandle) {
        private var retired = false
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary() = Summary("Linux",null,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }
        override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/srv/demo",emptyList(),false)
    }

    private fun upload(end: End) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Host fixture library required for real Shell entry",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val authority = "sftp-publish-outcome.fixture"
        Robolectric.setupContentProvider(SftpFolderHistoryRoboTest.TransferDocuments::class.java,authority)
        val cfg = HostConfig("sftp-publish-fixture","SFTP fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(cfg),active = cfg.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(cfg.id to pin))
        var connection: Connection? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        val waiting = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val firstWrite = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val opened = Collections.synchronizedList(mutableListOf<String>())
        val attempted = Collections.synchronizedList(mutableListOf<String>())
        val aborted = Collections.synchronizedList(mutableListOf<String>())
        val revoked = Collections.synchronizedList(mutableListOf<String>())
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
        val peer = object : Peer() {
            override suspend fun beginRemoteUpload(folder: String, name: String, size: ULong?): RemoteTransfer =
                error("a known-size upload must never start or fall back to the legacy path")

            override fun prepareScopedUpload(folder: String, name: String, size: ULong): ScopedRemoteUpload {
                assertEquals("/srv/demo",folder)
                assertEquals(1uL,size)
                return object : ScopedRemoteUpload(NoHandle) {
                    override suspend fun start() {
                        opened += name
                        if (name == "second.txt" && end == End.StartRejected) {
                            waiting.complete(Unit)
                            reply.await()
                            throw RemoteFileException.Exists()
                        }
                    }

                    override fun revoke() { revoked += name }

                    override suspend fun discard() { aborted += name }

                    override suspend fun writeBlock(bytes: ByteArray) {
                        assertArrayEquals(byteArrayOf(42),bytes)
                        if (name == "first.txt" && end == End.BeforePublish) {
                            firstWrite.complete(Unit)
                            releaseFirst.await()
                        }
                        if (name == "second.txt" && end == End.BeforePublish) {
                            waiting.complete(Unit)
                            awaitCancellation()
                        }
                    }

                    override suspend fun publish() {
                        attempted += name
                        if (name != "second.txt") return
                        waiting.complete(Unit)
                        when (end) {
                            End.LostAck -> { reply.await(); throw RemoteFileException.TimedOut() }
                            End.Rejected -> { reply.await(); throw RemoteFileException.Exists() }
                            End.AfterPublish -> awaitCancellation()
                            End.ConfirmedThenLeft -> {
                                reply.await()
                                withContext(Dispatchers.Main.immediate) { checkNotNull(connection).close() }
                            }
                            End.BeforePublish, End.StartRejected -> error("Publish before the write finished")
                        }
                    }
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
        fun label(id: Int) = activity.getString(id)
        fun action(id: Int) = ui.onNode(hasText(label(id)) and hasClickAction())
        fun sees(id: Int) = ui.onAllNodesWithText(label(id)).fetchSemanticsNodes().isNotEmpty()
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
            signIn(Peer())
            action(R.string.files).performScrollTo().performClick()
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            ui.runOnIdle { Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true) }
            settle()
            click(action(R.string.file_browse))
            click(ui.onNode(hasContentDescription(label(R.string.file_upload)) and hasClickAction()))
            val docs = listOf("first.txt","second.txt","third.txt")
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
            ui.waitUntil(7_000) { sees(R.string.file_review_upload) }
            assertTrue(opened.isEmpty())
            viewerWindowFocus(true)
            settle()
            click(ui.onNode(hasText(label(R.string.file_upload)) and hasClickAction() and hasAnyAncestor(isDialog())))
            val list = ui.onNode(hasScrollToIndexAction())
            fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                val node = ui.onNode(matcher)
                if (!node.isDisplayed()) list.performScrollToNode(matcher)
                return node.assertIsDisplayed()
            }
            val cancelTransfer = hasText(label(R.string.file_transfer_cancel)) and hasClickAction()
            val firstCancel = if (end == End.BeforePublish) {
                ui.waitUntil(7_000) { firstWrite.isCompleted }
                val queuedClick = checkNotNull(reveal(cancelTransfer).fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                releaseFirst.complete(Unit)
                queuedClick
            } else null
            ui.waitUntil(7_000) { waiting.isCompleted }
            settle()
            if (firstCancel != null) {
                ui.runOnIdle { firstCancel() }
                settle()
                list.performScrollToIndex(0)
                ui.onNodeWithText(docs[1]).assertIsDisplayed()
                assertTrue(sees(R.string.file_transfer_active))
                assertTrue(aborted.isEmpty())
            }
            fun retained(name: String, status: Int) {
                reveal(hasText(label(status)))
                ui.onNodeWithText(name).assertIsDisplayed()
            }
            retained(docs[0],R.string.file_finished)
            reveal(hasText(activity.getString(R.string.file_waiting,1)))
            assertEquals(docs.take(2),opened.toList())
            // Start from the active card, not the lazy item's current history/queue offset.
            list.performScrollToIndex(0)
            if (end == End.BeforePublish || end == End.AfterPublish) {
                click(reveal(cancelTransfer))
            } else reply.complete(Unit)
            val outcome = when (end) {
                End.LostAck, End.AfterPublish -> R.string.file_unconfirmed
                End.Rejected, End.StartRejected -> R.string.file_failed
                End.BeforePublish -> R.string.file_cancelled
                End.ConfirmedThenLeft -> R.string.file_finished
            }
            // Wait for the active card to retire, then explicitly reveal each history row.
            ui.waitUntil(7_000) { !sees(R.string.file_transfer_active) && sees(R.string.file_history) }
            settle()
            if (end == End.ConfirmedThenLeft) {
                assertNull(connection?.session)
                assertFalse(peer.connected())
            } else {
                assertSame(peer,connection?.session)
                assertTrue(peer.connected())
            }
            list.performScrollToIndex(0)
            if (end == End.ConfirmedThenLeft) reveal(hasText(docs[1]))
            else retained(docs[1],outcome)
            val warning = hasText(label(R.string.file_unconfirmed_help))
            if (end == End.LostAck || end == End.AfterPublish) reveal(warning)
            else ui.onNode(warning).assertDoesNotExist()
            retained(docs[2],R.string.file_skipped)
            if (end == End.ConfirmedThenLeft) {
                reveal(hasText(docs[0]))
                ui.onAllNodesWithText(label(R.string.file_finished)).assertCountEquals(2)
            } else {
                retained(docs[0],R.string.file_finished)
                ui.onAllNodesWithText(label(R.string.file_finished)).assertCountEquals(1)
            }
            assertEquals(docs.take(2),opened.toList())
            assertEquals(docs.take(if (end == End.BeforePublish || end == End.StartRejected) 1 else 2),attempted.toList())
            assertEquals(if (end == End.BeforePublish) listOf("second.txt") else emptyList<String>(),aborted.toList())
            assertEquals(docs.take(2),revoked.toList())
        } finally {
            releaseFirst.complete(Unit)
            reply.complete(Unit)
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }
}
