package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.*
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
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SftpFolderReturnRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun repeatedBackgroundStopsDropListingsButKeepAnExplicitFreshReadOnTheSameRoute() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val cfg = HostConfig("resume-fixture","Remote","host.invalid",22u,"tester","",true,false,30u,false)
        val pin = "SHA256:" + "A".repeat(43)
        val remote = Remote(cfg.address,22,cfg.user,"","","",true,"",pin)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun rows(name: String) = RemoteDirectory("/srv/demo",
            listOf(RemoteEntry(name,EntryKind.FILE,null,null,null,null,null)),false)
        val original = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("First",0uL,null,null,1uL)
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory {
                assertEquals("",path)
                return rows("old entry")
            }
        }
        var reopens = 0
        fun returningPeer() = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Second",0uL,null,null,1uL)
            override suspend fun listRemoteDirectory(path: String): RemoteDirectory = error("unexpected ordinary listing")
            override suspend fun reopenRemoteDirectory(path: String): RemoteDirectory {
                assertEquals("/srv/demo",path)
                reopens++
                return rows("new entry")
            }
        }
        val firstReturn = returningPeer()
        val secondReturn = returningPeer()
        var loginCount = 0
        val connection = Connection(Host(cfg.id,cfg.name,"Linux","",false,remote,cfg),
            openSaved = { host, key ->
                assertEquals(cfg,host); assertEquals(pin,key)
                when (++loginCount) {
                    1 -> original
                    2 -> firstReturn
                    3 -> secondReturn
                    else -> error("Unexpected sign-in")
                }
            })
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) connection.background()
        }
        val actions = Actions(go = {},back = {},panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = connection,covered = false,recent = emptyList(),record = {},integration = null,
            servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        fun action(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun login(peer: Session) {
            ui.runOnIdle { scope.launch { connection.load() } }
            ui.waitUntil(5_000) { connection.session === peer }
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            ui.waitForIdle()
        }
        try {
            activity.lifecycle.addObserver(observer)
            activity.setContent { LauncherTheme { Files(actions,"Fixture",reconnect = {}) } }
            login(original)
            action(R.string.file_browse).performClick()
            ui.onNodeWithText("old entry").assertIsDisplayed()

            controller.pause().stop()
            assertNull(connection.session)
            controller.restart().start().resume().visible()
            login(firstReturn)
            ui.onNodeWithText("old entry").assertDoesNotExist()
            action(R.string.file_return_folder).assertIsDisplayed()
            assertEquals(0,reopens)

            // Leave again without opening a listing. No SFTP read has run on the first return.
            controller.pause().stop()
            assertNull(connection.session)
            controller.restart().start().resume().visible()
            login(secondReturn)
            ui.onNodeWithText("old entry").assertDoesNotExist()
            assertEquals(3,loginCount)
            assertEquals(0,reopens)
            action(R.string.file_return_folder).assertIsDisplayed().performClick()
            ui.onNodeWithText("new entry").assertIsDisplayed()
            assertEquals(1,reopens)
            action(R.string.file_return_folder).assertDoesNotExist()
        } finally {
            scope.cancel()
            activity.lifecycle.removeObserver(observer)
            connection.close()
            try { controller.pause().stop().destroy() }
            finally { if (vault.beginClose(ticket)) vault.closed(ticket) }
        }
    }
}
