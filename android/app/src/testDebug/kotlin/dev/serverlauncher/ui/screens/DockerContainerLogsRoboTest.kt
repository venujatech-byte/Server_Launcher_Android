package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerContainerLogsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Engine : Session(NoHandle) {
        val id = "ab".repeat(32)
        val warning = List(28) { index ->
            val time = "2026-12-17T11:10:" + index.toString().padStart(2,'0') + ".012345678Z"
            PanelRow("stderr-$index","warning $index " + "fixture detail ".repeat(8),time,"","stderr")
        }
        var logReads = 0
        var nextLogs: CompletableDeferred<List<PanelRow>>? = null
        var currentLogs = listOf(PanelRow("stdout","excluded fixture stdout","time 0","","stdout")) + warning
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Test",0uL,null,null,1uL)
        override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = when (panel) {
            RemotePanel.ENGINE -> emptyList()
            RemotePanel.CONTAINERS -> listOf(PanelRow(id,"Fixture container","","","running"))
            RemotePanel.CONTAINER_DETAIL -> emptyList<PanelRow>().also { assertEquals(id,target) }
            RemotePanel.CONTAINER_LOGS -> {
                assertEquals(id,target)
                logReads++
                nextLogs?.await() ?: currentLogs
            }
            else -> error("Unexpected Docker panel")
        }
    }

    class LogDestination : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?) = null
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "wt")
            return ParcelFileDescriptor.open(file(requireNotNull(context)),
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("Unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Unexpected update")

        companion object { fun file(context: Context) = File(context.cacheDir,"container-log-fixture.txt") }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi",fontScale = 1.5f)
    fun scrollingExpandedLogsKeepsControlsAndSavesOnlyTheDisplayedStream() = exercise(wide = false)

    @Test
    @Config(qualifiers = "en-rUS-w800dp-h640dp-land-mdpi")
    fun wideCollapsedLogCentersTheTimeAndMessageButExpansionRestoresTheFullRow() = exercise(wide = true)

    @Test
    @Config(qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
    fun followsLatestMatchingRowAndUpwardBrowsingHoldsSnapshotUntilResumed() = exercise(wide = false,follow = true)

    private fun exercise(wide: Boolean, follow: Boolean = false) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val engine = Engine()
        val config = HostConfig("container-log-fixture","Docker fixture","host.test.invalid",22u,"demo","",true,false,30u,true)
        val info = Remote(config.address,22,config.user,"","","",true,"","SHA256:" + "A".repeat(43))
        val connection = Connection(Host(config.id,config.name,"","",false,info,config))
        val actions = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = connection,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        val authority = "docker-logs.fixture"
        Robolectric.setupContentProvider(LogDestination::class.java,authority)
        val destination = LogDestination.file(activity)
        assertFalse(destination.exists())
        var code: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                                        input: I, options: ActivityOptionsCompat?) {
                check(code == null)
                val intent = contract.createIntent(activity,input)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT,intent.action)
                assertEquals("text/plain",intent.type)
                assertEquals("container-log.txt",intent.getStringExtra(Intent.EXTRA_TITLE))
                code = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val vault = VaultLease.owners
        val vaultTicket = if (follow) vault.claim(vault.state.value).also { check(it != 0L) } else 0L
        val list = ui.onNode(hasScrollToIndexAction())
        fun press(text: String) {
            list.performScrollToNode(hasText(text))
            ui.onNode(hasText(text) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun s(id: Int) = activity.getString(id)
        try {
            runBlocking { connection.load(refresh = true) { _,_ -> engine } }
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    LauncherTheme { Docker(actions,config.name) }
                }
            }
            ui.waitForIdle()
            press(s(R.string.engine_containers))
            press("Fixture container")
            press(s(R.string.engine_container_logs))
            ui.waitUntil(5_000) { engine.logReads == 1 }
            val save = ui.onNode(hasText(s(R.string.engine_log_export)) and hasClickAction())
            val refresh = ui.onNode(hasText(s(R.string.engine_log_auto_refresh)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Switch))
            ui.onNode(hasText(s(R.string.engine_stderr)) and hasClickAction()).performClick()
            ui.waitForIdle()
            if (follow) {
                val delayed = CompletableDeferred<List<PanelRow>>()
                val lastMatch = PanelRow("later-warning","later warning matching fixture","time 1","","stderr")
                val nonmatch = PanelRow("later-output","later excluded stdout fixture","time 2","","stdout")
                ui.runOnIdle { engine.nextLogs = delayed }
                try {
                    refresh.performClick().assertIsOn()
                    ui.waitUntil(5_000) { engine.logReads == 2 }
                    ui.onNodeWithText(engine.warning.last().title).assertIsDisplayed()
                    list.performTouchInput { swipeDown() }
                    refresh.assertIsOff()
                    ui.onNodeWithText(s(R.string.engine_log_follow_paused)).assertIsDisplayed()
                    ui.runOnIdle {
                        engine.currentLogs = engine.currentLogs + lastMatch + nonmatch
                        engine.nextLogs = null
                        delayed.complete(engine.currentLogs)
                    }
                    ui.waitForIdle()
                    list.performScrollToNode(hasText(engine.warning.last().title))
                    ui.onNodeWithText(engine.warning.last().title).assertIsDisplayed()
                    ui.onNodeWithText(lastMatch.title).assertDoesNotExist()

                    val clipboard = activity.getSystemService(ClipboardManager::class.java)
                    fun focusPage() {
                        ui.runOnIdle {
                            val root = checkNotNull(activity.window.decorView.parent)
                            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                        }
                        ui.waitForIdle()
                    }
                    val copy = ui.onNode(hasText(s(R.string.engine_log_copy_shown)) and hasClickAction())
                    focusPage()
                    clipboard.clearPrimaryClip()
                    copy.assertIsEnabled().performClick()
                    assertFalse(clipboard.hasPrimaryClip())
                    ui.onNodeWithText(s(R.string.engine_log_confirm_shown)).assertIsDisplayed()
                    viewerWindowFocus(true)
                    ui.onNode(hasText(s(R.string.engine_copy)) and hasClickAction()).assertIsEnabled().performClick()
                    ui.waitForIdle()
                    val retained = checkNotNull(clipboard.primaryClip)
                    assertEquals(engine.warning.joinToString("\n") { "${it.subtitle} [${it.state}] ${it.title}" },
                        retained.getItemAt(0).text.toString())
                    assertTrue(retained.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
                    assertEquals(2,engine.logReads)

                    focusPage()
                    refresh.performClick().assertIsOn()
                    ui.waitUntil(5_000) { engine.logReads >= 3 }
                    ui.waitUntil(5_000) { ui.onNodeWithText(lastMatch.title).isDisplayed() }
                    ui.onNodeWithText(nonmatch.title).assertDoesNotExist()
                    assertNull(code)
                    return
                } finally { delayed.complete(emptyList()) }
            }
            val row = engine.warning[20]
            list.performScrollToNode(hasText(row.title))
            val time = ui.onNodeWithText(row.subtitle,useUnmergedTree = true)
            val message = ui.onNodeWithText(row.title,useUnmergedTree = true)
            val timeBox = time.getUnclippedBoundsInRoot()
            val messageBox = message.getUnclippedBoundsInRoot()
            if (wide) {
                assertTrue(abs((timeBox.top.value + timeBox.bottom.value) -
                    (messageBox.top.value + messageBox.bottom.value)) <= 2f)
                assertTrue(timeBox.right < messageBox.left)
            } else assertTrue(timeBox.bottom < messageBox.top)
            press(row.title)
            ui.onNode(hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                s(R.string.engine_hide))).assertIsDisplayed()
            assertTrue(time.getUnclippedBoundsInRoot().bottom < message.getUnclippedBoundsInRoot().top)
            if (wide) {
                assertNull(code)
                assertEquals(1,engine.logReads)
                return
            }
            list.performScrollToNode(hasText(engine.warning.last().title))
            save.assertIsDisplayed().assertIsEnabled()
            refresh.assertIsDisplayed().assertIsOff()
            assertNull(code)
            assertFalse(destination.exists())
            assertEquals(1,engine.logReads)
            save.performClick()
            ui.waitForIdle()
            val result = Intent().setData(Uri.parse("content://$authority/document/output"))
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            ui.runOnIdle { assertTrue(registry.dispatchResult(checkNotNull(code),Activity.RESULT_OK,result)) }
            val expected = engine.warning.joinToString("\n") { "${it.subtitle} [${it.state}] ${it.title}" }
            ui.waitUntil(7_000) { destination.length() == expected.encodeToByteArray().size.toLong() }
            assertEquals(expected,destination.readText())
            assertEquals(1,engine.logReads)
        } finally {
            owner.pause().stop().destroy()
            connection.close()
            if (vault.beginClose(vaultTicket)) vault.closed(vaultTicket)
        }
    }
}
