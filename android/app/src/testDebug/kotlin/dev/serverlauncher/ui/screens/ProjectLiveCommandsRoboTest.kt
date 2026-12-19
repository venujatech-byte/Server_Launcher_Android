package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.Snippet
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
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

/** The same review/output presenter used by Server Actions, with no live SSH or commands. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class ProjectLiveCommandsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun savedProjectOutputStreamsAndThenShowsTheConfirmedExit() = checkRun(switchProject = false)
    @Test fun switchingProjectsDropsLiveAndLateOutputWithoutRerunning() = checkRun(switchProject = true)

    private fun checkRun(switchProject: Boolean) {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val config = HostConfig("project-command","Fixture","host.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val remote = Remote(config.address,22,config.user,"","","",true,"",pin)
        val route = Connection(Host(config.id,config.name,"Linux","",false,remote,config))
        val project = SavedServer("Project fixture",5173u,"/srv/fixture","npm run dev")
        val next = SavedServer("Other fixture",5174u,"/srv/other","npm run dev")
        val item = Snippet("test","Tests",directory = project.cwd,source = "echo fixture")
        val reply = CompletableDeferred<TaskResult>()
        val terminalResult = TaskResult("confirmed project stdout","confirmed project stderr",7u,false)
        var selected by mutableStateOf(project)
        val prepared = AtomicInteger()
        val started = AtomicInteger()
        val retired = AtomicInteger()
        val snapshots = AtomicReference<ConsoleCommandProgress?>()
        val peer = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
            override suspend fun openTerminal(): SshTerminal = error("No interactive terminal for reviewed actions")
            override fun prepareScriptAt(source: String, directory: String): ReviewedTask? =
                error("Remote project actions must not stay in a one-shot waiting screen")
            override fun prepareConsoleCommand(interpreter: ConsoleInterpreter, source: String, directory: String):
                PreparedConsoleCommand {
                assertEquals(ConsoleInterpreter.SHELL,interpreter)
                assertEquals(item.source,source)
                assertEquals(project.cwd,directory)
                prepared.incrementAndGet()
                return object : PreparedConsoleCommand(NoHandle) {
                    override fun preview() = "Synthetic project command review"
                    override fun progress(afterRevision: ULong) = snapshots.get()?.takeIf { it.revision > afterRevision }
                    override fun retire() { retired.incrementAndGet() }
                    override suspend fun runOnce(): TaskResult {
                        started.incrementAndGet()
                        return withContext(NonCancellable) { reply.await() }
                    }
                }
            }
        }
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = route,covered = false,recent = emptyList(),record = {},
            integration = null,servers = listOf(project,next),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        fun await(label: String) = ui.waitUntil(5_000) { ui.onNodeWithText(label).isDisplayed() }
        try {
            runBlocking { route.load { candidate,expectedPin ->
                assertEquals(config,candidate)
                assertEquals(pin,expectedPin)
                peer
            } }
            activity.setContent { LauncherTheme {
                val pane = projectLiveCommands(a,selected,"Verified SSH") {}
                if (pane?.showing != true) TextButton({ pane?.review?.invoke(item) }) { Text("Review saved action") }
            } }
            ui.waitForIdle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
            ui.onNode(hasText("Review saved action") and hasClickAction()).performClick()
            await("Synthetic project command review")
            assertEquals(1,prepared.get())
            assertEquals(0,started.get())
            val approve = activity.getString(R.string.once)
            ui.onNode(hasText(approve) and hasClickAction()).assertIsEnabled().performClick()
            await(activity.getString(R.string.console_live_title))
            assertEquals(1,started.get())
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            ui.onNodeWithText("Synthetic project command review").assertDoesNotExist()
            assertFalse(reply.isCompleted)

            snapshots.set(ConsoleCommandProgress(1uL,"live project stdout","live project stderr",false))
            await("live project stdout")
            await("live project stderr")
            ui.onNodeWithText("Exit code 7").assertDoesNotExist()

            if (switchProject) {
                ui.runOnIdle { selected = next }
                await("Review saved action")
                ui.waitUntil(5_000) { retired.get() == 1 }
                reply.complete(terminalResult)
                ui.runOnIdle { selected = project }
                await("Review saved action")
                ui.onNodeWithText("live project stdout").assertDoesNotExist()
                ui.onNodeWithText("confirmed project stdout").assertDoesNotExist()
                ui.onNodeWithText("Exit code 7").assertDoesNotExist()
            } else {
                reply.complete(terminalResult)
                await("confirmed project stdout")
                await("confirmed project stderr")
                await("Exit code 7")
            }
            assertEquals(1,prepared.get())
            assertEquals(1,started.get())
            assertEquals(1,retired.get())
        } finally {
            reply.complete(terminalResult)
            route.close()
            try { controller.pause().stop().destroy() }
            finally { if (vault.beginClose(ticket)) vault.closed(ticket) }
        }
    }
}
