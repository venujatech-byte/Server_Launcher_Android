package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.File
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** The real post-vault Console tab and review, backed by an inert delayed native handle. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class PostVaultConsoleLiveRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun stdoutAndStderrArriveBeforeTheExactFinalResult() = checkLive(End.Finished)
    @Test fun losingTheActualWindowRetiresLiveAndLateOutputWithoutReopening() = checkLive(End.FocusLost)
    @Test fun actualPauseRetiresNativeFollowBeforeComposeCanDispose() = checkLive(End.Paused)

    private enum class End { Finished, FocusLost, Paused }

    private fun checkLive(end: End) {
        val libraryOverride = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for Shell activity metadata",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(libraryOverride)
        System.setProperty(libraryOverride,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val config = HostConfig("console-live","Fixture host","command.invalid",22u,"tester","",
            true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val initial = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val peer = ConsoleLiveFixturePeer()
        var route: Connection? = null
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun focus(value: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
            settle()
        }
        fun action(res: Int) = ui.onNode(hasText(activity.getString(res)) and hasClickAction())
        fun awaitText(text: String, substring: Boolean = false) =
            ui.waitUntil(5_000) { ui.onNodeWithText(text,substring).isDisplayed() }

        try {
            activity.setContent { Shell(emptyList(),linked = false,initial = initial,preferences = preferences,
                observeConnection = { route = it }) }
            settle()
            focus(true)
            ui.runOnIdle {
                val owner = checkNotNull(route)
                auth.launch {
                    owner.load(unlocked = true) { reviewed, expectedPin ->
                        assertEquals(config,reviewed)
                        assertEquals(pin,expectedPin)
                        peer
                    }
                }
            }
            ui.waitUntil(5_000) { route?.session === peer }
            val tab = activity.resources.getStringArray(R.array.nav)[2]
            ui.onNode(hasText(tab) and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
                .assertIsDisplayed().performClick()
            settle()
            ui.onNode(hasContentDescription(activity.getString(R.string.command)) and hasSetTextAction())
                .performScrollTo().performTextInput("echo synthetic")
            action(R.string.review_command).assertIsEnabled().performClick()
            awaitText("reviewed live fixture")
            assertEquals(1,peer.prepares.get())
            assertEquals(0,peer.starts.get())
            assertEquals(0,peer.reads.get())
            action(R.string.once).assertIsEnabled().performClick()
            ui.waitUntil(5_000) { peer.starts.get() == 1 }
            awaitText("Command output")
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            ui.onNodeWithText("This reviewed command has no interactive input.").assertIsDisplayed()
            ui.onNodeWithText("reviewed live fixture").assertDoesNotExist()

            peer.snapshot = ConsoleCommandProgress(1uL,"first stream line","",false)
            awaitText("first stream line")
            ui.onNodeWithText("Errors").assertIsDisplayed().performClick()
            awaitText("No standard error yet")
            ui.onNodeWithText("first stream line").assertDoesNotExist()
            peer.snapshot = ConsoleCommandProgress(2uL,"first stream line\nlater standard output","actual standard error",false)
            awaitText("actual standard error")
            ui.onNodeWithText("later standard output",substring = true).assertDoesNotExist()
            ui.onNodeWithText("Output").assertIsDisplayed().performClick()
            awaitText("later standard output",substring = true)
            ui.onNodeWithText("actual standard error").assertDoesNotExist()
            ui.onNodeWithText("All").assertIsDisplayed().performClick()
            awaitText("actual standard error")
            assertEquals("Switching displayed streams never runs again",1,peer.starts.get())
            ui.onAllNodesWithText("first stream line",substring = true).assertCountEquals(1)
            ui.onNodeWithText("Exit code 7").assertDoesNotExist()
            assertFalse(peer.reply.isCompleted)

            if (end != End.Finished) {
                if (end == End.FocusLost) focus(false)
                else {
                    ui.runOnIdle {
                        controller.pause()
                        assertEquals(Lifecycle.State.STARTED,activity.lifecycle.currentState)
                        // No composition clock or result acknowledgement can retire this inside the pause.
                        assertFalse(peer.reply.isCompleted)
                        assertEquals(1,peer.retired.get())
                    }
                    settle()
                }
                ui.waitUntil(5_000) { peer.retired.get() == 1 }
                ui.onNodeWithText("actual standard error").assertDoesNotExist()
                peer.snapshot = ConsoleCommandProgress(3uL,"stale output","",false)
            }
            peer.reply.complete(TaskResult("confirmed final stdout","confirmed final stderr",7u,false))
            if (end != End.Finished) {
                if (end == End.Paused) controller.resume().visible()
                focus(true)
                ui.waitUntil(5_000) { action(R.string.review_command).isDisplayed() }
                ui.onNodeWithText("Command output").assertDoesNotExist()
                ui.onNodeWithText("stale output").assertDoesNotExist()
                ui.onNodeWithText("confirmed final stdout").assertDoesNotExist()
            } else {
                awaitText("Exit code 7")
                awaitText("confirmed final stdout")
                awaitText("confirmed final stderr")
            }
            assertEquals(1,peer.starts.get())
            assertEquals(1,peer.prepares.get())
            assertEquals(1,peer.retired.get())
        } finally {
            peer.reply.complete(TaskResult("","",0u,false))
            auth.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(libraryOverride,it) } ?: System.clearProperty(libraryOverride)
            }
        }
    }
}

private class ConsoleLiveFixturePeer : Session(NoHandle) {
    val prepares = AtomicInteger()
    val starts = AtomicInteger()
    val reads = AtomicInteger()
    val retired = AtomicInteger()
    val reply = CompletableDeferred<TaskResult>()
    @Volatile var snapshot: ConsoleCommandProgress? = null
    override fun connected() = !uniffiIsDestroyed
    override fun retire() = Unit
    override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
    override suspend fun openTerminal(): SshTerminal = error("The reviewed command must not open an interactive shell")
    override fun prepareConsoleCommand(interpreter: ConsoleInterpreter, source: String, directory: String):
        PreparedConsoleCommand {
        assertEquals(ConsoleInterpreter.SHELL,interpreter)
        assertEquals("echo synthetic",source)
        assertEquals("",directory)
        prepares.incrementAndGet()
        return object : PreparedConsoleCommand(NoHandle) {
            override fun preview() = "reviewed live fixture"
            override fun progress(afterRevision: ULong): ConsoleCommandProgress? {
                reads.incrementAndGet()
                return snapshot?.takeIf { retired.get() == 0 && it.revision > afterRevision }
            }
            override suspend fun runOnce(): TaskResult {
                starts.incrementAndGet()
                return withContext(NonCancellable) { reply.await() }
            }
            override fun retire() {
                retired.incrementAndGet()
            }
        }
    }
}
