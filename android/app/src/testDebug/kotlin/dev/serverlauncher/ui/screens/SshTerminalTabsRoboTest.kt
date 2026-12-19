package dev.serverlauncher.ui.screens

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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

/** Real post-vault Shell → Console → dialog, using three synthetic handles and no SSH server. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36],qualifiers = "en-rUS-w320dp-h480dp-port-mdpi",fontScale = 1.5f)
@OptIn(ExperimentalTestApi::class)
class SshTerminalTabsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : SshTerminal(NoHandle) {
        val output = Channel<String>(8)
        val keys = mutableListOf<TerminalKey>()
        val text = mutableListOf<String>()
        var retired = 0
        override suspend fun nextDisplay(): uniffi.server_launcher_core.TerminalDisplay? =
            output.receiveCatching().getOrNull()?.let { uniffi.server_launcher_core.TerminalDisplay(it,emptyList()) }
        override suspend fun sendText(text: ByteArray) { this.text += text.decodeToString() }
        override suspend fun press(key: TerminalKey) { keys += key }
        override fun disconnect() { retired++; output.close() }
    }

    @Test fun onlyExplicitlyOpenedTabsRunAndOnlySelectedTabAcceptsInput() {
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Use the exact host fixture library",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(key)
        System.setProperty(key,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val config = HostConfig("terminal-tabs","Fixture SSH host","tabs.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val data = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val peers = List(3) { Peer() }
        var opens = 0
        val session = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
            override fun metrics(listener: MetricListener): MetricsStream {
                listener.ended()
                return MetricsStream(NoHandle)
            }
            override suspend fun openTerminal(): SshTerminal = peers[opens++]
        }
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var owner: Connection? = null
        fun text(id: Int) = activity.getString(id)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun press(id: Int) {
            val button = ui.onNode(hasText(text(id)) and hasClickAction())
            if (!button.isDisplayed()) button.performScrollTo()
            button.assertIsDisplayed().assertIsEnabled().performClick()
            settle()
        }
        fun tab(number: Int) = ui.onNode(hasText(activity.getString(R.string.terminal_tab_number,number)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
        fun choose(number: Int) {
            val target = tab(number)
            if (!target.isDisplayed()) target.performScrollTo()
            target.assertIsEnabled().performClick()
            settle()
            tab(number).assertIsSelected()
        }
        fun waitText(value: String) = ui.waitUntil(5_000) {
            ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
            activity.setContent { Shell(emptyList(),linked = false,initial = data,preferences = preferences,
                observeConnection = { owner = it }) }
            settle()
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            ui.runOnIdle { auth.launch { checkNotNull(owner).load(unlocked = true) { _,_ -> session } } }
            ui.waitUntil(5_000) { owner?.session === session }
            ui.onNode(hasText(activity.resources.getStringArray(R.array.nav)[2]) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab)).performClick()
            settle()
            press(R.string.terminal_interactive)
            viewerWindowFocus(true)
            val add = ui.onNodeWithContentDescription(text(R.string.terminal_add_tab))
            val sessions = ui.onNodeWithContentDescription(text(R.string.terminal_sessions))
            sessions.assertIsEnabled().performClick()
            settle()
            ui.onNodeWithText(text(R.string.terminal_sessions_no_active)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(R.string.terminal_sessions_no_finished)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription(text(R.string.terminal_sessions_back)).performClick()
            settle()
            assertEquals(0,opens)
            tab(1).assertIsSelected()
            press(R.string.terminal_open)
            assertEquals(1,opens)
            assertTrue(peers[0].output.trySend("fixture prompt\n").isSuccess)
            waitText("fixture prompt")
            val transcript = ui.onNodeWithTag("ssh-terminal-output")
            val viewport = transcript.getUnclippedBoundsInRoot()
            val prompt = ui.onNodeWithText("fixture prompt").getUnclippedBoundsInRoot()
            assertTrue("A short transcript starts at the top of the output",prompt.top < viewport.top + 28.dp)

            val latest = ui.onNode(hasText(text(R.string.terminal_latest)) and hasClickAction())
            (0..12).chunked(4).forEach { page ->
                page.forEach { assertTrue(peers[0].output.trySend("fixture scrollback $it\n").isSuccess) }
                settle()
            }
            // Establish position zero, then add separately measured packets, including one
            // that evicts the oldest retained packet. The reader never scrolls away.
            transcript.performScrollToIndex(0)
            settle()
            ui.onNodeWithText("fixture scrollback 12").assertIsDisplayed()
            latest.assertDoesNotExist()
            for (line in listOf("first steady tail","second steady tail")) {
                assertTrue(peers[0].output.trySend("$line\n").isSuccess)
                settle()
                ui.onNodeWithText(line).assertIsDisplayed()
                latest.assertDoesNotExist()
            }

            transcript.performTouchInput { swipeDown() }
            settle()
            latest.assertIsDisplayed().performClick()
            settle()
            latest.assertDoesNotExist()
            ui.onNodeWithText("second steady tail").assertIsDisplayed()
            assertTrue("Scrolling and Jump to latest never send input",
                peers[0].keys.isEmpty() && peers[0].text.isEmpty())

            fun literal(value: String) {
                ui.onNode(hasText(value) and hasClickAction()).assertIsDisplayed().assertIsEnabled().performClick()
                settle()
            }
            // The shortcut works without opening a soft keyboard.
            literal("-")
            ui.waitUntil(5_000) { peers[0].text == listOf("-") }
            val blocked = ui.onNodeWithText(text(R.string.terminal_literal_pending))
            var obsolete: InputConnection? = null
            ui.runOnIdle {
                val editor = checkNotNull(checkNotNull(ShadowDialog.getLatestDialog()?.window).decorView.input())
                assertTrue(editor.requestFocus())
                obsolete = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
                assertTrue(checkNotNull(obsolete).setComposingText("x",1))
            }
            literal("/")
            literal("-")
            blocked.assertIsDisplayed()
            assertEquals(listOf("-"),peers[0].text)
            ui.runOnIdle { assertTrue(checkNotNull(obsolete).deleteSurroundingText(1,0)) }
            settle()
            blocked.assertDoesNotExist()
            assertTrue(peers[0].keys.isEmpty())

            ui.runOnIdle {
                assertTrue(checkNotNull(obsolete).setComposingText("interrupted fixture",1))
                checkNotNull(obsolete).closeConnection()
            }
            literal("/")
            blocked.assertIsDisplayed()
            assertEquals(listOf("-"),peers[0].text)
            ui.runOnIdle {
                val editor = checkNotNull(checkNotNull(ShadowDialog.getLatestDialog()?.window).decorView.input())
                obsolete = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
                assertTrue(checkNotNull(obsolete).setComposingText("unfinished fixture",1))
            }
            literal("/")
            blocked.assertIsDisplayed()
            add.assertIsEnabled().performClick()
            settle()
            tab(2).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.terminal_tab_pending)).assertIsDisplayed()
            ui.runOnIdle { assertTrue(checkNotNull(obsolete).commitText("finished fixture",1)) }
            ui.waitUntil(5_000) { peers[0].text == listOf("-","finished fixture") }
            blocked.assertDoesNotExist()
            literal("/")
            literal("-")
            ui.waitUntil(5_000) { peers[0].text == listOf("-","finished fixture","/","-") }
            assertTrue(peers[0].keys.isEmpty() && peers.drop(1).all { it.text.isEmpty() })
            add.performClick()
            settle()
            tab(2).assertIsSelected()
            assertEquals(1,opens)
            press(R.string.terminal_open)
            assertEquals(2,opens)
            assertTrue(peers[1].output.trySend("second tab marker\n").isSuccess)
            waitText("second tab marker")
            assertTrue(peers[0].output.trySend("first while inactive\n").isSuccess)
            ui.onNodeWithText("first while inactive").assertDoesNotExist()
            ui.runOnIdle { assertFalse(checkNotNull(obsolete).commitText("wrong target",1)) }
            ui.onNodeWithContentDescription(text(R.string.terminal_enter)).assertIsDisplayed().performClick()
            ui.waitUntil(5_000) { peers[1].keys == listOf(TerminalKey.ENTER) }
            assertTrue(peers[0].keys.isEmpty())

            choose(1)
            waitText("first while inactive")
            ui.onNodeWithText("first while inactive").assertIsDisplayed()
            latest.assertDoesNotExist()

            val earlier = "fixture scrollback 4"
            val anchor = ui.onNodeWithText(earlier)
            fun offset() = anchor.getUnclippedBoundsInRoot().top.value -
                transcript.getUnclippedBoundsInRoot().top.value
            transcript.performScrollToNode(hasText(earlier))
            settle()
            anchor.assertIsDisplayed()
            latest.assertIsDisplayed()
            val beforeSwitch = offset()
            val beforeText = peers.map { it.text.toList() }
            val beforeKeys = peers.map { it.keys.toList() }
            choose(2)
            ui.onNodeWithText("second tab marker").assertIsDisplayed()
            latest.assertDoesNotExist()
            assertTrue(peers[0].output.trySend("tail after switching tabs\n").isSuccess)
            settle()
            choose(1)
            anchor.assertIsDisplayed()
            assertEquals("A retained earlier row keeps its position across a tab visit",beforeSwitch,offset(),1f)
            assertFalse(ui.onNodeWithText("tail after switching tabs").isDisplayed())
            latest.assertIsDisplayed().assertIsEnabled().performClick()
            settle()
            ui.onNodeWithText("tail after switching tabs").assertIsDisplayed()
            latest.assertDoesNotExist()
            assertEquals(beforeText,peers.map { it.text.toList() })
            assertEquals(beforeKeys,peers.map { it.keys.toList() })
            val ctrl = ui.onNode(hasText(text(R.string.terminal_ctrl)) and hasClickAction())
            ctrl.assertIsNotSelected().performClick()
            settle()
            ctrl.assertIsSelected()
            choose(2)
            ctrl.assertIsNotSelected()
            choose(1)
            ctrl.assertIsNotSelected()
            add.performClick()
            settle()
            tab(3).assertIsSelected()
            add.assertIsNotEnabled()
            assertEquals(2,opens)
            press(R.string.terminal_open)
            assertEquals(3,opens)
            val closeFirst = ui.onNodeWithContentDescription(activity.getString(R.string.terminal_close_tab,1))
            if (!closeFirst.isDisplayed()) closeFirst.performScrollTo()
            closeFirst.assertIsEnabled().performClick()
            settle()
            assertEquals(listOf(1,0,0),peers.map { it.retired })
            tab(1).assertDoesNotExist()
            tab(3).assertIsSelected()

            fun sessionAction(number: Int, id: Int) = ui.onNode(hasText(text(id)) and hasClickAction() and
                hasAnyAncestor(hasTestTag("ssh-session-$number")))
            sessions.performClick()
            settle()
            ui.onNodeWithTag("ssh-session-1").assertDoesNotExist()
            ui.onNodeWithContentDescription(text(R.string.terminal_enter)).assertDoesNotExist()
            sessionAction(2,R.string.terminal_sessions_end).performScrollTo().assertIsEnabled().performClick()
            settle()
            assertEquals(listOf(1,1,0),peers.map { it.retired })
            sessionAction(3,R.string.terminal_sessions_view).performScrollTo().assertIsEnabled().performClick()
            settle()
            tab(3).assertIsSelected()
            assertEquals(3,opens)
            sessions.performClick()
            settle()
            sessionAction(2,R.string.terminal_sessions_output).performScrollTo().assertIsEnabled().performClick()
            settle()
            tab(2).assertIsSelected()
            ui.onNodeWithText("second tab marker").assertIsDisplayed()
            ui.onNodeWithContentDescription(text(R.string.terminal_enter)).assertDoesNotExist()
            transcript.assertHasNoClickAction()
            ui.runOnIdle { assertNull(ShadowDialog.getLatestDialog()?.window?.decorView?.input()) }
            assertEquals(3,opens)

            ui.runOnIdle { assertTrue(vault.beginClose(ticket)) }
            ui.waitUntil(5_000) { peers.all { it.retired == 1 } }
            ui.onNode(isDialog()).assertDoesNotExist()
            assertEquals(3,opens)
        } finally {
            auth.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                vault.beginClose(ticket)
                vault.closed(ticket)
                previous?.let { System.setProperty(key,it) } ?: System.clearProperty(key)
            }
        }
    }

    private fun View.input(): TerminalKeyboard? {
        if (this is TerminalKeyboard) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).input()?.let { return it }
        return null
    }
}
