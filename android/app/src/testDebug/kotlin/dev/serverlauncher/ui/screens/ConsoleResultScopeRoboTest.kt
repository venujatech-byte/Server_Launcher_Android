package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import uniffi.server_launcher_core.*

/** Real Console/WorkReview UI with an inert, held native result. No command or host is used. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class ConsoleResultScopeRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private enum class Change { Pause, Late, Peer, Vault }

    @Test fun visibleCommandResultClearsOnPauseWithoutStop() = checkResult(Change.Pause)
    @Test fun resultArrivingAfterPauseAndResumeCannotReopenOutput() = checkResult(Change.Late)
    @Test fun visibleCommandResultCannotFollowAReplacementSshSession() = checkResult(Change.Peer)
    @Test fun visibleCommandResultCannotFollowANewVaultLease() = checkResult(Change.Vault)

    private fun checkResult(change: Change) {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val vault = VaultLease.owners
        var ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val reply = CompletableDeferred<TaskResult>()
        val entered = CompletableDeferred<Unit>()
        val marker = "only this foreground command result"
        val source = "echo fixture"
        val config = HostConfig("console-fixture","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val info = Remote(config.address,22,config.user,"","","",true,"",pin)
        val route = Connection(Host(config.id,config.name,"Linux","",false,info,config))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var starts = 0
        fun peer(initial: Boolean) = object : Session(NoHandle) {
            private var live = true
            override fun connected() = live
            override fun retire() { live = false }
            override suspend fun summary() = Summary("Test",null,null,null,1uL)
            override fun prepareConsoleCommand(interpreter: ConsoleInterpreter, source: String,
                                               directory: String): PreparedConsoleCommand {
                check(initial)
                assertEquals(ConsoleInterpreter.SHELL,interpreter)
                assertEquals("echo fixture",source)
                assertEquals("",directory)
                return object : PreparedConsoleCommand(NoHandle) {
                    override fun preview() = "Synthetic command review"
                    override fun progress(afterRevision: ULong): ConsoleCommandProgress? = null
                    override fun retire() = Unit
                    override suspend fun runOnce(): TaskResult {
                        starts++
                        entered.complete(Unit)
                        return withContext(NonCancellable) { reply.await() }
                    }
                }
            }
        }
        val initial = peer(true)
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = route,covered = false,recent = emptyList(),record = {},
            integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        fun label(res: Int) = activity.getString(res)
        fun action(res: Int) = ui.onNode(hasText(label(res)) and hasClickAction())
        fun waitFor(text: String) =
            ui.waitUntil(5_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        fun briefPause() {
            controller.pause()
            assertEquals(Lifecycle.State.STARTED,activity.lifecycle.currentState)
            ui.waitForIdle()
            ui.onNodeWithText(marker).assertDoesNotExist()
            controller.resume().visible()
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
        }
        val done = TaskResult(marker,"",0u,false)
        try {
            runBlocking { route.load { _,_ -> initial } }
            activity.setContent { LauncherTheme { Console(a,config.name) } }
            ui.waitForIdle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
            ui.onNode(hasContentDescription(label(R.string.command)) and hasSetTextAction())
                .performScrollTo().performTextInput(source)
            action(R.string.review_command).assertIsEnabled().performClick()
            waitFor("Synthetic command review")
            action(R.string.once).assertIsEnabled().performClick()
            ui.waitUntil(5_000) { entered.isCompleted }
            assertEquals(1,starts)
            if (change == Change.Late) briefPause()
            reply.complete(done)
            if (change != Change.Late) {
                waitFor(marker)
                ui.onNodeWithText(marker).assertIsDisplayed()
            }
            when (change) {
                Change.Pause -> briefPause()
                Change.Late -> Unit
                Change.Peer -> ui.runOnIdle {
                    val next = peer(false)
                    route.close()
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        route.load { config,pin ->
                            assertEquals(a.connection?.host?.config,config)
                            assertEquals(info.fingerprint,pin)
                            next
                        }
                    }
                    assertSame(next,route.session)
                }
                Change.Vault -> ui.runOnIdle {
                    assertTrue(vault.beginClose(ticket))
                    assertTrue(vault.closed(ticket))
                    ticket = vault.claim(vault.state.value).also { check(it != 0L) }
                }
            }
            waitFor(label(R.string.console_title))
            assertEquals(1,starts)
            ui.onNodeWithText(marker).assertDoesNotExist()
            ui.onNodeWithText(label(R.string.execution_output)).assertDoesNotExist()
        } finally {
            reply.complete(done)
            scope.cancel()
            route.close()
            try { controller.pause().stop().destroy() }
            finally { if (vault.beginClose(ticket)) vault.closed(ticket) }
        }
    }
}
