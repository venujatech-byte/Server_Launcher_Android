package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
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

/** Synthetic UniFFI handles only; no SSH server, documents, or Android credentials. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
@OptIn(ExperimentalTestApi::class)
class SshTerminalRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var ticket = 0L

    @Before fun openFixtureLease() {
        val vault = VaultLease.owners
        ticket = vault.claim(vault.state.value).also { check(it != 0L) }
    }

    @After fun closeFixtureLease() {
        VaultLease.owners.beginClose(ticket)
        VaultLease.owners.closed(ticket)
    }

    private class Peer : SshTerminal(NoHandle) {
        val reply = Channel<String>(32)
        val keys = mutableListOf<TerminalKey>()
        val chords = mutableListOf<Triple<UByte,Boolean,Boolean>>()
        val sentOrder = mutableListOf<String>()
        var holdWrite: CompletableDeferred<Unit>? = null
        var sent: String? = null
        var bytes: ByteArray? = null
        var retired = 0
        override suspend fun nextDisplay(): uniffi.server_launcher_core.TerminalDisplay? =
            reply.receiveCatching().getOrNull()?.let { uniffi.server_launcher_core.TerminalDisplay(it,emptyList()) }
        override suspend fun press(key: TerminalKey) { keys += key; sentOrder += key.name }
        override suspend fun pressModifiedLetter(letter: UByte, ctrl: Boolean, alt: Boolean) {
            chords += Triple(letter,ctrl,alt)
        }
        override suspend fun sendText(text: ByteArray) {
            sent = text.decodeToString()
            sentOrder += "text:" + sent
            bytes = text
            holdWrite?.await()
        }
        override fun disconnect() { retired++ }
    }

    private class Owner(val terminal: Peer = Peer()) : Session(NoHandle) {
        var opens = 0
        var live = true
        var created: suspend () -> SshTerminal = { terminal }
        override fun connected() = live
        override fun retire() { live = false }
        override suspend fun summary() = Summary("Test",0uL,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }
        override suspend fun openTerminal(): SshTerminal { opens++; return created() }
    }

    private fun action(text: String) = ui.onNode(hasText(text) and hasClickAction())

    private fun focus(value: Boolean) = ui.runOnIdle {
        val root = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
    }

    @Test fun consoleRequiresFocusedReviewAndForwardsDirectImeAndManualKeys() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val peer = Owner()
        val config = HostConfig("terminal-fixture","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val remote = Remote(config.address,22,config.user,"","–","–",true,"",pin)
        val route = Connection(Host(config.id,config.name,"","",false,remote,config))
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = route,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        try {
            runBlocking { route.load(refresh = true) { _, _ -> peer } }
            controller.get().setContent { LauncherTheme { Console(a,config.name) } }
            ui.waitForIdle()
            assertEquals(0,peer.opens)
            action("Interactive SSH terminal").assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertEquals(0,peer.opens)
            ui.onNodeWithText(pin.chunked(26).joinToString("\n")).assertIsDisplayed()
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
            focus(true)
            ui.onNodeWithTag("ssh-terminal-output").assertDoesNotExist()
            assertNull(window.decorView.terminalInput())
            action("Open terminal").assertIsEnabled().performClick()
            ui.waitForIdle()
            assertEquals(1,peer.opens)
            val enter = ui.onNodeWithContentDescription("Enter")
            enter.assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertEquals("Manual Enter works before opening a keyboard editor",listOf("ENTER"),peer.terminal.sentOrder)
            assertTrue(peer.terminal.reply.trySend("fixture prompt\n").isSuccess)
            ui.waitUntil(5_000) { ui.onAllNodesWithText("fixture prompt").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Tap to type").assertDoesNotExist()
            ui.onNodeWithTag("ssh-terminal-output").assertHasClickAction().performTouchInput { click(center) }
            ui.waitForIdle()
            lateinit var ime: InputConnection
            ui.runOnIdle {
                assertSame("Tapping output focuses the hardware and IME endpoint",window.editor(),window.currentFocus)
                checkNotNull(controller.get().getSystemService(ClipboardManager::class.java))
                    .setPrimaryClip(ClipData.newPlainText("Fixture","Not typed"))
                val editor = window.editor()
                ime = editor.ime(request = false)
                val now = SystemClock.uptimeMillis()
                val blocked = listOf(
                    KeyEvent.KEYCODE_V to KeyEvent.META_CTRL_LEFT_ON,
                    KeyEvent.KEYCODE_V to KeyEvent.META_CTRL_RIGHT_ON,
                    KeyEvent.KEYCODE_V to KeyEvent.META_META_LEFT_ON,
                    KeyEvent.KEYCODE_V to KeyEvent.META_META_RIGHT_ON,
                    KeyEvent.KEYCODE_INSERT to KeyEvent.META_SHIFT_LEFT_ON,
                    KeyEvent.KEYCODE_INSERT to KeyEvent.META_SHIFT_RIGHT_ON,
                    KeyEvent.KEYCODE_PASTE to 0,
                    KeyEvent.KEYCODE_C to (KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_ALT_RIGHT_ON),
                    KeyEvent.KEYCODE_C to (KeyEvent.META_CTRL_RIGHT_ON or KeyEvent.META_META_LEFT_ON),
                )
                for ((key,meta) in blocked) for (press in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                    val event = KeyEvent(now,now,press,key,0,meta)
                    val action = if (press == KeyEvent.ACTION_DOWN) "DOWN" else "UP"
                    val label = "${KeyEvent.keyCodeToString(key)} meta=0x${meta.toString(16)} $action"
                    assertTrue("Hardware: $label",editor.dispatchKeyEvent(event))
                    assertTrue("IME-forwarded: $label",ime.sendKeyEvent(event))
                }
                assertFalse(ime.performContextMenuAction(android.R.id.paste))
                assertFalse(ime.commitText("Do not type\n",1))
                assertTrue(ime.setComposingText("initial",1))
                assertNull(peer.terminal.sent)
                assertTrue(ime.commitText("print status λ",1))
                assertTrue(ime.performEditorAction(EditorInfo.IME_ACTION_DONE))
                for (action in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                    assertTrue(editor.dispatchKeyEvent(KeyEvent(now,now,action,KeyEvent.KEYCODE_ESCAPE,0)))
                    assertTrue(editor.dispatchKeyEvent(KeyEvent(now,now,action,KeyEvent.KEYCODE_C,0,KeyEvent.META_CTRL_RIGHT_ON)))
                }
            }
            ui.waitForIdle()
            assertEquals("print status λ",peer.terminal.sent)
            assertTrue(checkNotNull(peer.terminal.bytes).all { it == 0.toByte() })
            val expected = mutableListOf("ENTER","text:print status λ","ENTER","ESCAPE","INTERRUPT")
            assertEquals(expected,peer.terminal.sentOrder)
            // First mimic echo-off: input reaches the peer, but no local draft or text is drawn.
            ui.onNodeWithText("initial",substring = true).assertDoesNotExist()
            ui.onNodeWithText("print status λ",substring = true).assertDoesNotExist()
            assertTrue(peer.terminal.reply.trySend("print status λ\n").isSuccess)
            ui.waitUntil(5_000) { ui.onAllNodesWithText("print status λ").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("print status λ").assertIsDisplayed()

            ui.runOnIdle {
                assertTrue(ime.commitText("show ",1))
                assertTrue(ime.setComposingText("status λ",1))
                assertFalse(ime.commitText("\n",1))
            }
            expected += "text:show "
            ui.waitForIdle()
            assertEquals("Plain newline text cannot submit or discard the pending word",expected,peer.terminal.sentOrder)
            enter.assertIsDisplayed().performClick()
            ui.waitForIdle()
            expected += listOf("text:status λ","ENTER")
            assertEquals("Accessory Enter flushes this editor before submitting",expected,peer.terminal.sentOrder)
            ui.runOnIdle { assertTrue(ime.finishComposingText()) }
            ui.waitForIdle()
            assertEquals("Composition completion after Enter cannot repeat text or Enter",expected,peer.terminal.sentOrder)

            ui.runOnIdle {
                assertFalse(ime.commitText("blocked\ninput",1))
                assertFalse(ime.performEditorAction(EditorInfo.IME_ACTION_DONE))
                val editor = window.editor()
                val now = SystemClock.uptimeMillis()
                for (press in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                    assertTrue(editor.dispatchKeyEvent(KeyEvent(now,now,press,KeyEvent.KEYCODE_ESCAPE,0)))
                    assertTrue(editor.dispatchKeyEvent(KeyEvent(now,now,press,KeyEvent.KEYCODE_C,0,KeyEvent.META_CTRL_LEFT_ON)))
                }
            }
            expected += listOf("ESCAPE","INTERRUPT")
            enter.performClick()
            ui.waitForIdle()
            ui.onNodeWithText("Enter was not sent. Re-enter any unfinished text first.").assertIsDisplayed()
            assertEquals("Escape and interrupt cannot authorize an unfinished line",expected,peer.terminal.sentOrder)

            ui.runOnIdle {
                assertTrue(ime.setComposingText("interrupted draft",1))
                ime.closeConnection()
                assertFalse(ime.performEditorAction(EditorInfo.IME_ACTION_DONE))
            }
            enter.performClick()
            ui.waitForIdle()
            assertEquals("An old input connection cannot submit through the toolbar",expected,peer.terminal.sentOrder)
            action("Tab").assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Up arrow").assertIsDisplayed().performClick()
            action("Home").assertIsDisplayed().performClick()
            action("End").performScrollTo().assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Page Up").performScrollTo().assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Page Down").assertIsDisplayed().performClick()
            action("/").performScrollTo().assertIsDisplayed().performClick()
            action("-").assertIsDisplayed().performClick()
            val accessoryInput = listOf("TAB","UP","HOME","END","PAGE_UP","PAGE_DOWN","text:/","text:-")
            ui.waitForIdle()
            assertEquals(expected + accessoryInput,peer.terminal.sentOrder)
            assertTrue(peer.terminal.reply.trySend("previous line\nsample ").isSuccess)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText("sample ").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(peer.terminal.reply.trySend("output").isSuccess)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText("sample output").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("previous line").assertIsDisplayed()
            ui.onNodeWithText("output").assertDoesNotExist()
            ui.onNodeWithText("sample ").assertDoesNotExist()
            assertEquals(1,peer.opens)
            focus(false)
            ui.waitForIdle()
            assertEquals(1,peer.terminal.retired)
            assertTrue(peer.terminal.uniffiIsDestroyed)
            ui.runOnIdle {
                assertFalse(ime.commitText("Retired input",1))
                assertFalse(ime.performEditorAction(EditorInfo.IME_ACTION_NONE))
            }
            assertEquals(expected + accessoryInput,peer.terminal.sentOrder)
            ui.onNodeWithText("sample output").assertDoesNotExist()
            assertEquals(1,peer.opens)
        } finally {
            route.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun terminalModifiersRequireAnExplicitLetterAndNeverConvertImeTextOrRepeat() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val owner = Owner()
        val config = HostConfig("terminal-chords","Fixture","chord.test.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val remote = Remote(config.address,22,config.user,"","–","–",true,"",pin)
        val route = Connection(Host(config.id,config.name,"","",false,remote,config))
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = route,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        try {
            runBlocking { route.load(refresh = true) { _,_ -> owner } }
            controller.get().setContent { LauncherTheme { Console(a,config.name) } }
            ui.waitForIdle()
            action("Interactive SSH terminal").assertIsDisplayed().performClick()
            ui.waitForIdle()
            focus(true)
            action("Open terminal").assertIsEnabled().performClick()
            ui.waitForIdle()
            val ctrl = action("Ctrl")
            val alt = action("Alt")
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            val editor = window.editor()
            lateinit var ime: InputConnection
            ui.runOnIdle { ime = editor.ime() }
            ctrl.assertIsNotSelected().performClick()
            ui.waitForIdle()
            alt.assertIsNotSelected().performClick()
            ui.waitForIdle()
            assertTrue(owner.terminal.chords.isEmpty())
            val label = controller.get().getString(R.string.terminal_modified_letter,"A")
            ui.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
            ui.waitForIdle()
            val bothA = Triple('a'.code.toUByte(),true,true)
            assertEquals(listOf(bothA),owner.terminal.chords)
            ctrl.assertIsNotSelected()
            alt.assertIsNotSelected()
            ui.onNodeWithContentDescription(label).assertDoesNotExist()

            ui.runOnIdle {
                assertTrue(ime.setComposingText("uncommitted fixture",1))
            }
            ctrl.performClick()
            ui.waitForIdle()
            ctrl.assertIsNotSelected()
            ui.runOnIdle { assertTrue(ime.commitText("ordinary fixture",1)) }
            ui.waitForIdle()
            ctrl.performClick()
            ui.waitForIdle()
            ctrl.assertIsSelected()
            ui.runOnIdle { assertTrue(ime.commitText("c",1)) }
            ui.waitForIdle()
            ctrl.assertIsNotSelected()
            assertEquals("c",owner.terminal.sent)
            assertEquals(listOf(bothA),owner.terminal.chords)

            fun physical(action: Int,repeat: Int = 0): KeyEvent {
                val time = SystemClock.uptimeMillis()
                return KeyEvent(time,time,action,KeyEvent.KEYCODE_B,repeat,0,0,0,0,InputDevice.SOURCE_KEYBOARD)
            }
            alt.performClick()
            ui.waitForIdle()
            ui.runOnIdle {
                val down = physical(KeyEvent.ACTION_DOWN)
                assertEquals('b'.code,down.getUnicodeChar(0))
                assertTrue(editor.dispatchKeyEvent(down))
                assertTrue(editor.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN,repeat = 1)))
                assertTrue(editor.dispatchKeyEvent(physical(KeyEvent.ACTION_UP)))
            }
            ui.waitForIdle()
            assertEquals(listOf(bothA,Triple('b'.code.toUByte(),false,true)),owner.terminal.chords)
            assertEquals("c",owner.terminal.sent)
            alt.assertIsNotSelected()

            fun hardware(key: Int,meta: Int, action: Int, repeat: Int = 0): KeyEvent {
                val time = SystemClock.uptimeMillis()
                return KeyEvent(time,time,action,key,repeat,meta,0,0,0,InputDevice.SOURCE_KEYBOARD)
            }
            val ctrlA = Triple('a'.code.toUByte(),true,false)
            val leftAltB = Triple('b'.code.toUByte(),false,true)
            ui.runOnIdle {
                fun press(key: Int,meta: Int) {
                    assertTrue(editor.dispatchKeyEvent(hardware(key,meta,KeyEvent.ACTION_DOWN)))
                    assertTrue(editor.dispatchKeyEvent(hardware(key,meta,KeyEvent.ACTION_DOWN,repeat = 1)))
                    assertTrue(editor.dispatchKeyEvent(hardware(key,meta,KeyEvent.ACTION_UP)))
                }
                press(KeyEvent.KEYCODE_A,KeyEvent.META_CTRL_LEFT_ON)
                press(KeyEvent.KEYCODE_B,KeyEvent.META_ALT_LEFT_ON)
                press(KeyEvent.KEYCODE_V,KeyEvent.META_CTRL_RIGHT_ON)
                assertTrue(ime.setComposingText("still editing",1))
                press(KeyEvent.KEYCODE_E,KeyEvent.META_CTRL_LEFT_ON)
                assertTrue(ime.sendKeyEvent(hardware(KeyEvent.KEYCODE_A,KeyEvent.META_CTRL_LEFT_ON,KeyEvent.ACTION_DOWN)))
            }
            ui.waitForIdle()
            ui.onNodeWithText("Shortcut not sent. Finish or correct the keyboard entry, then try again.").assertIsDisplayed()
            assertEquals(listOf(bothA,Triple('b'.code.toUByte(),false,true),ctrlA,leftAltB),owner.terminal.chords)
            ui.runOnIdle { assertTrue(ime.commitText("editor recovered",1)) }
            ui.waitForIdle()
            ui.onNodeWithText("Shortcut not sent. Finish or correct the keyboard entry, then try again.").assertDoesNotExist()
            ctrl.performClick()
            ui.waitForIdle()
            focus(false)
            ui.waitForIdle()
            assertEquals(1,owner.terminal.retired)
            ui.runOnIdle { assertFalse(ime.commitText("late fixture",1)) }
            assertEquals(4,owner.terminal.chords.size)
        } finally {
            route.close()
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(fontScale = 1.5f)
    fun shellConsoleClearsOnlyTheVisibleTailAndKeepsTheUncommittedInputAndStream() {
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        org.junit.Assume.assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(key)
        System.setProperty(key,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val config = HostConfig("terminal-clear","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(config.id to pin))
        val transport = Owner()
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var route: Connection? = null
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        val clearLabel = activity.getString(R.string.terminal_clear_output)
        val clear = ui.onNodeWithContentDescription(clearLabel)
        try {
            activity.enableEdgeToEdge()
            val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
            activity.setContent { Shell(emptyList(),linked = false,initial = workspaces,
                preferences = preferences,observeConnection = { route = it }) }
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            ui.runOnIdle {
                val owner = checkNotNull(route)
                auth.launch {
                    owner.load(unlocked = true) { reviewed, fingerprint ->
                        assertEquals(config,reviewed)
                        assertEquals(pin,fingerprint)
                        transport
                    }
                }
            }
            ui.waitUntil(5_000) { route?.session === transport }
            val consoleTab = activity.resources.getStringArray(R.array.nav)[2]
            ui.onNode(hasText(consoleTab) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assertIsDisplayed().performClick()
            settle()
            action("Interactive SSH terminal").assertIsDisplayed().performClick()
            settle()
            assertEquals(0,transport.opens)
            clear.assertDoesNotExist()
            focus(true)
            action("Open terminal").assertIsEnabled().performClick()
            ui.waitForIdle()
            clear.assertIsNotEnabled()
            lateinit var ime: InputConnection
            ui.runOnIdle {
                ime = checkNotNull(ShadowDialog.getLatestDialog()?.window).editor().ime()
                assertTrue(ime.setComposingText("unsent composition",1))
            }
            assertTrue(transport.terminal.reply.trySend("old output").isSuccess)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText("old output").fetchSemanticsNodes().isNotEmpty()
            }
            clear.assertIsDisplayed().assertIsEnabled().performClick()
            ui.onNodeWithText("old output").assertDoesNotExist()
            clear.assertIsNotEnabled()
            assertEquals(1,transport.opens)
            assertEquals(0,transport.terminal.retired)
            assertNull(transport.terminal.sent)
            assertTrue(transport.terminal.keys.isEmpty())
            ui.runOnIdle { assertTrue(ime.finishComposingText()) }
            ui.waitForIdle()
            assertEquals("unsent composition",transport.terminal.sent)
            assertSame(transport,route?.session)
            val latest = action(activity.getString(R.string.terminal_latest))
            val output = ui.onNodeWithTag("ssh-terminal-output")
            repeat(12) { line -> assertTrue(transport.terminal.reply.trySend("scrollback $line\n").isSuccess) }
            ui.waitUntil(5_000) { ui.onNodeWithText("scrollback 11").isDisplayed() }
            latest.assertDoesNotExist()
            output.performScrollToNode(hasText("scrollback 2"))
            ui.onNodeWithText("scrollback 2").assertIsDisplayed()
            latest.assertIsDisplayed().assertIsEnabled()
            val writes = transport.terminal.sentOrder.toList()
            assertTrue(transport.terminal.reply.trySend("subsequent output").isSuccess)
            ui.waitForIdle()
            ui.onNodeWithText("scrollback 2").assertIsDisplayed()
            assertFalse(ui.onNodeWithText("subsequent output").isDisplayed())
            latest.performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText("subsequent output").isDisplayed() }
            latest.assertDoesNotExist()
            assertEquals(writes,transport.terminal.sentOrder)
            clear.assertIsEnabled()
            focus(false)
            ui.waitForIdle()
            clear.assertDoesNotExist()
            ui.onNodeWithText("subsequent output").assertDoesNotExist()
            assertEquals(1,transport.terminal.retired)
            assertEquals(1,transport.opens)
            assertSame(transport,route?.session)
        } finally {
            auth.cancel()
            try { controller.pause().stop().destroy() }
            finally { previous?.let { System.setProperty(key,it) } ?: System.clearProperty(key) }
        }
    }

    @Test fun boundedTailAndPendingWriteAreRetiredWithoutASecondOpen() = runBlocking {
        val owner = Owner()
        var allowed = false
        val run = SshTerminalRun(this,owner) { allowed }
        try {
            run.open()
            assertEquals(TerminalPhase.Review,run.phase)
            assertEquals(0,owner.opens)
            allowed = true
            run.open()
            run.open()
            await { run.phase == TerminalPhase.Open }
            assertEquals(1,owner.opens)
            repeat(22) { owner.terminal.reply.send("line $it") }
            await { run.output.lastOrNull()?.index == 21L }
            assertEquals((7L..21L).toList(),run.output.map { it.index })
            assertFalse(run.text("too\nlong"))
            assertFalse(run.text("λ".repeat(513)))
            owner.terminal.holdWrite = CompletableDeferred()
            assertTrue(run.text(" note "))
            await { owner.terminal.bytes != null }
            assertTrue(run.key(TerminalKey.ENTER))
            allowed = false
            run.clearOutput()
            assertEquals((7L..21L).toList(),run.output.map { it.index })
            run.retire()
            await { checkNotNull(owner.terminal.bytes).all { it == 0.toByte() } }
            assertTrue(run.output.isEmpty())
            assertTrue(owner.terminal.keys.isEmpty())
            assertEquals(1,owner.terminal.retired)
            assertEquals(TerminalPhase.Retired,run.phase)
            assertFalse(run.text("late input"))
            run.open()
            assertEquals(1,owner.opens)
        } finally { run.retire(); owner.close() }
    }

    @Test fun overflowClosesTheCurrentShellWithoutDroppingEarlierTextThenSubmitting() = runBlocking {
        val owner = Owner()
        val run = SshTerminalRun(this,owner) { true }
        try {
            run.open()
            await { run.phase == TerminalPhase.Open }
            owner.terminal.holdWrite = CompletableDeferred()
            assertTrue(run.text("first"))
            await { owner.terminal.bytes != null }
            repeat(64) { assertTrue(run.key(TerminalKey.LEFT)) }
            assertFalse(run.key(TerminalKey.ENTER))
            assertEquals(TerminalPhase.Ended,run.phase)
            assertEquals(R.string.terminal_input_overflow,run.notice)
            await { requireNotNull(owner.terminal.bytes).all { it == 0.toByte() } }
            assertEquals(listOf("text:first"),owner.terminal.sentOrder)
            assertFalse(run.text("late input"))
            assertEquals(1,owner.terminal.retired)
        } finally { run.retire(); owner.close() }
    }

    @Test fun losingOwnerWhileOpeningClosesTheLateNativeHandle() = runBlocking {
        val owner = Owner()
        var pending: Continuation<SshTerminal>? = null
        owner.created = { suspendCoroutine { pending = it } }
        val run = SshTerminalRun(this,owner) { true }
        try {
            run.open()
            await { pending != null }
            assertEquals(TerminalPhase.Opening,run.phase)
            run.retire()
            val late = checkNotNull(pending)
            pending = null
            late.resume(owner.terminal)
            await { owner.terminal.uniffiIsDestroyed }
            assertEquals(1,owner.terminal.retired)
            assertEquals(TerminalPhase.Retired,run.phase)
            assertTrue(run.output.isEmpty())
        } finally {
            run.retire()
            pending?.resume(owner.terminal)
            owner.close()
        }
    }

    @Test fun eofKeepsOnlyTheVisibleTailAndCannotSendAgain() = runBlocking {
        val owner = Owner()
        val run = SshTerminalRun(this,owner) { true }
        try {
            run.open()
            await { run.phase == TerminalPhase.Open }
            owner.terminal.reply.send("done")
            owner.terminal.reply.close()
            await { run.phase == TerminalPhase.Ended }
            assertEquals(R.string.terminal_ended,run.notice)
            assertEquals(listOf("done"),run.output.map { it.text })
            run.clearOutput()
            assertTrue(run.output.isEmpty())
            assertEquals(R.string.terminal_ended,run.notice)
            assertFalse(run.key(TerminalKey.ENTER))
            assertEquals(1,owner.terminal.retired)
        } finally { run.retire(); owner.close() }
        assertTrue(run.output.isEmpty())
    }

    private fun Window.editor() = checkNotNull(decorView.terminalInput())

    private fun View.terminalInput(): TerminalKeyboard? {
        if (this is TerminalKeyboard) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).terminalInput()?.let { return it }
        return null
    }

    private fun TerminalKeyboard.ime(request: Boolean = true): InputConnection {
        if (request) assertTrue(requestFocus()) else assertTrue(hasFocus())
        val info = EditorInfo()
        val result = checkNotNull(onCreateInputConnection(info))
        assertEquals(EditorInfo.IME_ACTION_DONE,info.imeOptions and EditorInfo.IME_MASK_ACTION)
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
        assertEquals("",result.getTextBeforeCursor(64,0))
        return result
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(1)
    }
}
