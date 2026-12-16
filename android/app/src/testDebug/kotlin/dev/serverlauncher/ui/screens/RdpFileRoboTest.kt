package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.*
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.activity.compose.*
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.RdpDocument
import dev.serverlauncher.data.readRdpDocument
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class RdpFileRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val uri = Uri.parse("content://picked.test/document/not-exported.txt")

    class Provider : ContentProvider() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var opens = 0
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
            error("No name or size query")
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?) = error("No insert")
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = error("No update")
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = error("No delete")
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "r")
            opens++
            if (uri.lastPathSegment == "slow") {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            val (source, sink) = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(sink).use { it.write(byteArrayOf(3, 2, 1)) }
            return source
        }
    }

    private fun provider(app: Context): Provider {
        val provider = Robolectric.setupContentProvider(Provider::class.java, "picked.test")
        shadowOf(app.packageManager).apply {
            addOrUpdateProvider(ProviderInfo().apply {
                packageName = app.packageName
                name = Provider::class.java.name
                authority = "picked.test"
                exported = true
            })
            addIntentFilterForProvider(ComponentName(app, Provider::class.java),
                IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        }
        return provider
    }

    @Test fun rejectMultipleTreesAndNonContentResults() {
        fun pick(value: Intent) = PickRdpFile.parseResult(Activity.RESULT_OK, value)
        assertNull(pick(Intent().setData(Uri.parse("file:///test"))))
        assertNull(pick(Intent().setData(Uri.parse("content://picked.test/tree/id"))))
        assertNull(pick(Intent().setData(uri).apply { clipData = ClipData.newRawUri("extra", uri) }))
        assertNull(PickRdpFile.parseResult(Activity.RESULT_CANCELED, Intent().setData(uri)))
        assertEquals(uri, pick(Intent().setData(uri)))
    }

    @Test fun blockedProviderCannotHoldTheUiOrQueueFurtherReads() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val source = provider(app)
        val task = async(start = CoroutineStart.UNDISPATCHED) {
            app.readRdpDocument(Uri.parse("content://picked.test/document/slow"), Any())
        }
        try {
            assertTrue(source.entered.await(3, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertNull(app.readRdpDocument(uri, Any()))
            assertEquals(1, source.opens)
        } finally { source.release.countDown() }
    }

    @Test fun pickerWaitsForVerifiedOwnerAndDoesNotSendBeforeTheSeparateReview() = pick(false)
    @Test fun appLockDiscardsASelectionEvenAfterReconnectingToTheSameHost() = pick(true)

    private fun pick(locked: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val host = owner.get()
        val source = provider(host)
        val settings = host.getSharedPreferences("rdp-picker", 0)
        settings.edit().putBoolean("protection", locked).commit()
        val config = HostConfig("lab", "Lab", "host.test", 22u, "operator", "", true, false, 30u, true)
        val remote = Remote(config.address, 22, "demo", "", "", "", true, "", "SHA256:" + "A".repeat(43))
        val link = Connection(Host(config.id, config.name, "", "", true, remote, config, Identity(null, null, true)))
        val attach = Connection::class.java.getDeclaredMethod("setSession", Session::class.java).apply { isAccessible = true }
        fun session() = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() {}
        }
        attach.invoke(link, session())
        val actions = Actions(go = {}, back = {}, panel = {}, review = {}, workspace = "lab", save = {}, delete = {},
            unlock = {}, trust = { _, _, _ -> }, preview = false, identity = {}, connection = link,
            covered = false, recent = emptyList(), record = {}, integration = null, servers = emptyList(),
            saveServer = { _, _, _ -> }, openServer = {}, preferences = LauncherPreferences(settings),
            lock = {}, canRestore = false, restored = {})
        var code = 0
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                                         options: ActivityOptionsCompat?) {
                val intent = contract.createIntent(host, input)
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                assertFalse(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, true))
                code = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        var staged: RdpDocument? = null
        var review by mutableStateOf(false)
        val presented = Any()
        var received: ByteArray? = null
        var sends = 0
        try {
            host.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    LauncherTheme { Column {
                        val file = RdpFilePicker(actions)?.document
                        SideEffect { staged = file }
                        if (review && file != null) RdpFileReview(file, checkNotNull(link.session), presented,
                            "operator@host.test:22", "demo", ByteArray(32) { 1 }, RdpSecurity.NLA,
                            { true }, { review = false }) {
                            sends++
                            received = file.take(link.session, SystemClock.elapsedRealtime())
                        }
                    } }
                }
            }
            val warning = ui.onNodeWithText("your selection is discarded", substring = true)
            if (locked) warning.assertIsDisplayed() else warning.assertDoesNotExist()
            ui.onNodeWithText("Choose one read-only file", substring = true).performClick()
            ui.waitForIdle()
            assertNotEquals(0, code)
            ui.runOnIdle { link.close() }
            owner.pause().stop()
            val delivered = registry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
            if (!locked) assertTrue(delivered)
            owner.restart().start().resume()
            ui.waitForIdle()
            assertEquals(0, source.opens)
            ui.runOnIdle { attach.invoke(link, session()) }
            if (locked) {
                ui.onNodeWithText("Choose one read-only file", substring = true).assertIsDisplayed()
                ui.onNodeWithText("Remove Shared.bin", substring = true).assertDoesNotExist()
                assertNull(staged)
                assertEquals(0, source.opens)
                assertEquals(0, sends)
                return
            }
            ui.waitUntil(8_000) { staged != null || ui.onAllNodesWithText("Remove selection").fetchSemanticsNodes().isNotEmpty() }
            assertNotNull("A readable file should be staged (opens=${source.opens})", staged)
            assertEquals(1, source.opens)
            assertNull(received)
            ui.runOnIdle { review = true }
            ui.onNodeWithText("Shared.bin · 3 bytes · read-only").assertExists()
            ui.onNodeWithText("before desktop login", substring = true).assertExists()
            ui.onNodeWithText("operator@host.test:22", substring = true).assertExists()
            ui.onNodeWithText("not-exported.txt", substring = true).assertDoesNotExist()
            val approve = ui.onNodeWithText("Share and connect").fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action!!
            ui.runOnIdle { approve(); approve() }
            assertArrayEquals(byteArrayOf(3, 2, 1), received)
            assertEquals(1, sends)
            assertEquals(1, source.opens)
        } finally {
            received?.fill(0)
            owner.pause().stop().destroy()
            link.close()
        }
    }

    @Test fun pinChangeAfterReviewCannotReleaseTheDocument() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val session = Any()
        val pin = ByteArray(32) { 1 }
        val file = RdpDocument(session, SystemClock.elapsedRealtime())
        file.read(byteArrayOf(7).inputStream())
        var denied = false
        try {
            owner.get().setContent {
                LauncherTheme { Column {
                    RdpFileReview(file, session, remember { Any() }, "operator@host.test:22", "demo", pin,
                        RdpSecurity.XRDP_TLS, { true }, { denied = true }) { error("Unauthorized send") }
                } }
            }
            val approve = ui.onNodeWithText("Share and connect").fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action!!
            ui.runOnIdle { pin[0] = 5; approve() }
            assertTrue(denied)
            assertNull(file.take(session, SystemClock.elapsedRealtime()))
        } finally { owner.pause().stop().destroy() }
    }
}
