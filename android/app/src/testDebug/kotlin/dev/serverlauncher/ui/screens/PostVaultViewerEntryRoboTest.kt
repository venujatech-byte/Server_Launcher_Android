package dev.serverlauncher.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.DesktopBook
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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

/** Real post-vault navigation and secure viewer controls, with no network or installed viewer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class PostVaultViewerEntryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private data class Pointer(val x: UShort, val y: UShort, val button: UByte)

    private class Peer(private val interactive: Boolean) : DesktopViewer(NoHandle) {
        var retired = false
        val pointers = mutableListOf<Pointer>()
        var blocked: CompletableDeferred<Unit>? = null
        override fun typingAvailable() = interactive
        override suspend fun click(x: UShort, y: UShort, button: UByte) {
            pointers += Pointer(x,y,button)
            blocked?.await()
        }
        private var first = true
        override fun width(): UShort = 640u
        override fun height(): UShort = 480u
        override fun connected() = !retired
        override fun disconnect() { retired = true }
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
    }

    private class Owner(private val allowInput: Boolean, private val vncPort: Int,
                        private val rdpPixels: Pair<Int,Int>) : Session(NoHandle) {
        val peer = Peer(allowInput)
        var calls = 0
        var rdp = false
        private var retired = false
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary() = Summary("Linux",null,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }

        override suspend fun openVnc(
            port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
        ): DesktopViewer {
            check(port.toInt() == vncPort && interactive == allowInput && !clipboard && password.size == 4)
            calls++
            return peer
        }

        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean, audio: Boolean,
            sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(imageMode == RdpImageMode.OFF)
            check(expectedSha256.contentEquals(ByteArray(32) { 0x12 }) && user == "demo" && password.size == 4)
            check(width.toInt() == rdpPixels.first && height.toInt() == rdpPixels.second && security == RdpSecurity.NLA)
            check(interactive == allowInput && !clipboard && !audio && sharedFile == null)
            rdp = true
            calls++
            return peer
        }
    }

    @Test fun overviewOpensBuiltInRdpWithoutExternalViewer() = exercise(rdp = true)
    @Test fun overviewRdpCustomSizeRequiresValidDimensionsAndExplicitConnect() =
        exercise(rdp = true,customRdp = 1200 to 800)
    @Test fun savedHostCustomRdpSizePrefillsTheReopenedExplicitReview() =
        exercise(rdp = true,savedCustomRdp = 1200 to 800)
    @Test fun overviewOpensBuiltInVncWithoutExternalViewer() = exercise(rdp = false)
    @Test fun overviewVncDisplayChangesTheDraftPortOnlyOnRequest() = exercise(rdp = false, displayNumber = 1)

    @Test fun ordinaryBuiltInRdpScrollIsDeliberateAndBounded() = exercise(rdp = true, input = true)
    @Test fun ordinaryBuiltInVncScrollIsDeliberateAndBounded() = exercise(rdp = false, input = true)

    private fun exercise(rdp: Boolean, input: Boolean = false, displayNumber: Int? = null,
                         customRdp: Pair<Int,Int>? = null, savedCustomRdp: Pair<Int,Int>? = null) {
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(key)
        System.setProperty(key,library.absolutePath)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val cfg = HostConfig("fixture","Saved host fixture","host.test.invalid",22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(cfg),active = cfg.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(cfg.id to pin))
        var route: Connection? = null
        val expectedVncPort = 5900 + (displayNumber ?: 0)
        val transport = Owner(input,expectedVncPort,savedCustomRdp ?: customRdp ?: (1024 to 768))
        val stored = AtomicReference<String?>(null)
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val holdNextRead = AtomicReference<(() -> Unit)?>(null)
        val fixtureBook: (String) -> DesktopBook = { workspace ->
            check(workspace == cfg.id)
            DesktopBook(workspace,{ ws,key ->
                check(ws == workspace && key == "desktop")
                holdNextRead.getAndSet(null)?.invoke()
                stored.get().also { reads.incrementAndGet() }
            },{ ws,key,expected,next ->
                check(ws == workspace && key == "desktop")
                synchronized(stored) {
                    check(stored.get() == expected)
                    stored.set(next)
                    writes.incrementAndGet()
                }
            })
        }
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun action(label: String) = ui.onNode(hasText(label) and hasClickAction())
        fun press(label: String) {
            action(label).performScrollTo().assertIsDisplayed().performClick()
            settle()
        }
        fun press(id: Int) = press(activity.getString(id))
        try {
            activity.enableEdgeToEdge()
            val protocol = if (rdp) "rdp" else "vnc"
            val external = Intent(Intent.ACTION_VIEW,Uri.parse("$protocol://host.test.invalid"))
            assertNull(external.resolveActivity(activity.packageManager))
            val preferences = LauncherPreferences(null)
            activity.setContent {
                if (savedCustomRdp == null)
                    Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                        observeConnection = { route = it })
                else CompositionLocalProvider(LocalHostDesktopBook provides fixtureBook) {
                    Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                        observeConnection = { route = it })
                }
            }
            settle()
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            ui.onNode(hasText(cfg.name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            ui.runOnIdle {
                val current = checkNotNull(route)
                assertNull(current.session)
                auth.launch {
                    current.load(unlocked = true) { reviewed, fingerprint ->
                        assertEquals(cfg,reviewed)
                        assertEquals(pin,fingerprint)
                        transport
                    }
                }
            }
            ui.waitUntil(5_000) { route?.session === transport }
            fun sizeField(id: Int, dialog: Boolean = false): SemanticsNodeInteraction {
                val field = hasContentDescription(activity.getString(id)) and hasSetTextAction()
                return ui.onNode(field and if (dialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()))
            }
            if (savedCustomRdp == null) {
                press(R.string.desktop)
                if (!rdp) press(R.string.vnc)
            } else {
                fun openEditor() {
                    press(R.string.edit_remote)
                    ui.onNode(hasText(activity.getString(R.string.rdp)) and
                        SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
                        .performScrollTo().assertIsDisplayed().performClick()
                    settle()
                }
                fun waitForLoaded() {
                    ui.waitUntil(5_000) {
                        shadowOf(Looper.getMainLooper()).idle()
                        ui.onAllNodesWithText(activity.getString(R.string.host_desktop_save))
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun closeEditor() {
                    ui.onNode(hasContentDescription(activity.getString(R.string.back)) and hasClickAction()).performClick()
                    settle()
                }
                openEditor()
                press(R.string.host_desktop_load)
                waitForLoaded()
                press(R.string.rdp_custom_size)
                val save = action(activity.getString(R.string.host_desktop_save))
                sizeField(R.string.rdp_custom_width).performScrollTo().performTextReplacement("1201")
                settle()
                save.performScrollTo().assertIsNotEnabled()
                assertNull(stored.get())
                sizeField(R.string.rdp_custom_width).performScrollTo().performTextReplacement(savedCustomRdp.first.toString())
                sizeField(R.string.rdp_custom_height).performScrollTo().performTextReplacement(savedCustomRdp.second.toString())
                settle()
                save.performScrollTo().assertIsEnabled().performClick()
                // Wait for the initial read and the save's read-back before holding a new load.
                ui.waitUntil(5_000) {
                    reads.get() == 2 && stored.get()?.contains("\"fixedRdp\"") == true
                }
                settle()
                val saved = stored.get()
                closeEditor()
                openEditor()
                val reading = CountDownLatch(1)
                val finishRead = CountDownLatch(1)
                holdNextRead.set {
                    reading.countDown()
                    check(finishRead.await(15,TimeUnit.SECONDS))
                }
                try {
                    press(R.string.host_desktop_load)
                    ui.waitUntil(5_000) { reading.count == 0L }
                    press(R.string.rdp_custom_size)
                    sizeField(R.string.rdp_custom_width).performScrollTo().performTextReplacement("12")
                    settle()
                    finishRead.countDown()
                    waitForLoaded()
                    sizeField(R.string.rdp_custom_width).performScrollTo().assertTextEquals("12")
                    save.performScrollTo().assertIsNotEnabled()
                    // A matching valid draft recognizes the fetched baseline, without writing it back.
                    sizeField(R.string.rdp_custom_width).performScrollTo()
                        .performTextReplacement(savedCustomRdp.first.toString())
                    sizeField(R.string.rdp_custom_height).performScrollTo()
                        .performTextReplacement(savedCustomRdp.second.toString())
                    settle()
                    save.performScrollTo().assertIsNotEnabled()
                    assertEquals(saved,stored.get())
                    assertEquals(1,writes.get())
                    assertEquals(0,transport.calls)
                } finally { finishRead.countDown() }
                closeEditor()
                openEditor()
                press(R.string.host_desktop_load)
                waitForLoaded()
                ui.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    ui.onAllNodesWithContentDescription(activity.getString(R.string.rdp_custom_width))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                sizeField(R.string.rdp_custom_width).performScrollTo().assertTextEquals(savedCustomRdp.first.toString())
                sizeField(R.string.rdp_custom_height).performScrollTo().assertTextEquals(savedCustomRdp.second.toString())
                assertEquals(0,transport.calls)
            }
            val builtin = activity.getString(R.string.viewer_builtin_open,
                activity.getString(if (rdp) R.string.rdp else R.string.vnc))
            if (displayNumber != null) {
                val port = ui.onNode(hasContentDescription(activity.getString(R.string.port)) and hasSetTextAction())
                val endpoint = ui.onNode(hasContentDescription(activity.getString(R.string.hostname)) and hasSetTextAction())
                fun replace(field: SemanticsNodeInteraction, value: String) {
                    field.performScrollTo().assertIsDisplayed().performTextReplacement(value)
                    settle()
                }
                replace(port,"100")
                ui.onNodeWithText("for VNC display",substring = true).assertDoesNotExist()
                replace(port,displayNumber.toString())
                val usePort = activity.getString(R.string.viewer_use_vnc_display,expectedVncPort,displayNumber.toString())
                replace(endpoint,"other.test.invalid")
                action(usePort).assertDoesNotExist()
                replace(endpoint,cfg.address)
                action(builtin).assertDoesNotExist()
                port.assertTextEquals(displayNumber.toString())

                // External/copy handoff still uses the literal number unless the user taps the draft action.
                press(R.string.viewer_copy)
                ui.onNode(hasText(cfg.address + ":" + displayNumber,substring = true) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                ui.onNode(hasText(activity.getString(R.string.cancel_run)) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().performClick()
                settle()

                press(usePort)
                port.performScrollTo().assertIsDisplayed().assertTextEquals(expectedVncPort.toString())
                action(usePort).assertDoesNotExist()
                assertEquals(0,transport.calls)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
            press(builtin)
            viewerWindowFocus(true)
            if (displayNumber != null) {
                ui.onNode(hasText("127.0.0.1:" + expectedVncPort,substring = true) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                assertEquals(0,transport.calls)
            }
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password) and
                hasAnyAncestor(isDialog()))
            if (rdp) {
                ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("12".repeat(32))
                press(R.string.rdp_confirm_pin)
                credentials[0].performTextInput("demo")
                if (savedCustomRdp != null) {
                    sizeField(R.string.rdp_custom_width,true).performScrollTo().assertTextEquals(savedCustomRdp.first.toString())
                    sizeField(R.string.rdp_custom_height,true).performScrollTo().assertTextEquals(savedCustomRdp.second.toString())
                    assertEquals(0,transport.calls)
                }
            }
            credentials[if (rdp) 1 else 0].performTextInput("test")
            if (input) press(R.string.vnc_control)
            val connect = if (input) R.string.vnc_start_control else R.string.vnc_start_view
            if (customRdp != null) {
                press(R.string.rdp_custom_size)
                fun edit(id: Int, value: Int) {
                    ui.onNode(hasContentDescription(activity.getString(id)) and hasSetTextAction() and hasAnyAncestor(isDialog()))
                        .performScrollTo().assertIsDisplayed().performTextReplacement(value.toString())
                    settle()
                }
                val connectAction = action(activity.getString(connect))
                edit(R.string.rdp_custom_width,1201)
                edit(R.string.rdp_custom_height,customRdp.second)
                connectAction.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                edit(R.string.rdp_custom_width,customRdp.first)
                edit(R.string.rdp_custom_height,1201)
                connectAction.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                edit(R.string.rdp_custom_height,customRdp.second)
                connectAction.performScrollTo().assertIsDisplayed().assertIsEnabled()
                assertEquals(0,transport.calls)
            }
            press(connect)
            val display = activity.getString(if (rdp) R.string.rdp_display else R.string.vnc_display)
            ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(display).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(display).assertIsDisplayed()
            assertEquals(1,transport.calls)
            assertEquals(rdp,transport.rdp)
            assertNull(shadowOf(activity).nextStartedActivity)
            if (input) wheel(display,transport.peer,activity,::settle)
            else {
                for (id in listOf(R.string.viewer_scroll_target,R.string.viewer_scroll_up,R.string.viewer_scroll_down))
                    ui.onNodeWithText(activity.getString(id)).assertDoesNotExist()
                assertTrue(transport.peer.pointers.isEmpty())
            }
            action(activity.getString(R.string.vnc_disconnect)).performClick()
            settle()
            assertTrue(transport.peer.retired)
            assertSame(transport,route?.session)
            if (customRdp != null) {
                press(builtin)
                viewerWindowFocus(true)
                ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("12".repeat(32))
                press(R.string.rdp_confirm_pin)
                ui.onNodeWithText("1024×768").performScrollTo().assertIsDisplayed().assertIsSelected()
                ui.onNodeWithContentDescription(activity.getString(R.string.rdp_custom_width)).assertDoesNotExist()
                assertEquals(1,transport.calls)
            }
        } finally {
            auth.cancel()
            try { owner.pause().stop().destroy() }
            finally { previous?.let { System.setProperty(key,it) } ?: System.clearProperty(key) }
        }
    }

    private fun wheel(display: String, peer: Peer, activity: FragmentActivity, settle: () -> Unit) {
        val canvas = ui.onNodeWithContentDescription(display)
        fun control(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        val up = control(R.string.viewer_scroll_up)
        val down = control(R.string.viewer_scroll_down)
        fun target() {
            control(R.string.viewer_scroll_target).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performClick()
            canvas.performTouchInput { click(center) }
            settle()
        }
        up.assertIsNotEnabled()
        down.assertIsNotEnabled()
        target()
        assertTrue(peer.pointers.isEmpty()) // Choosing a point did not click.

        val latch = CompletableDeferred<Unit>()
        ui.runOnIdle { peer.blocked = latch }
        up.performScrollTo().performClick()
        settle()
        down.assertIsNotEnabled()
        assertEquals(listOf(4),peer.pointers.map { it.button.toInt() })
        ui.runOnIdle { peer.blocked = null; latch.complete(Unit) }
        settle()
        down.performScrollTo().performClick()
        settle()
        assertEquals(listOf(4,5),peer.pointers.map { it.button.toInt() })
        assertTrue(peer.pointers.all { it.x.toInt() in 318..321 && it.y.toInt() in 238..241 })

        // A different pane on the same viewer may not inherit a wheel activation.
        control(R.string.viewer_type).performScrollTo().performClick()
        settle()
        up.assertDoesNotExist()
        control(R.string.viewer_text_cancel).performScrollTo().performClick()
        settle()
        up.assertIsNotEnabled()
        target()

        // Call the real dialog ViewRoot focus change; even a captured pre-loss tap is stale.
        val stale = up.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        viewerWindowFocus(false)
        viewerWindowFocus(true)
        settle()
        ui.runOnIdle { stale() }
        up.assertIsNotEnabled()
        assertEquals(2,peer.pointers.size)

        // Losing focus partway through a target gesture must not turn its up into a click.
        control(R.string.viewer_scroll_target).performScrollTo().performClick()
        canvas.performTouchInput { down(center) }
        viewerWindowFocus(false)
        viewerWindowFocus(true)
        canvas.performTouchInput { up() }
        settle()
        up.assertIsNotEnabled()
        assertEquals(2,peer.pointers.size)

        target()
        ui.onNode(hasText(activity.getString(R.string.vnc_zoom,2)) and hasClickAction()).performClick()
        settle()
        up.assertIsNotEnabled()
        target()
        canvas.performTouchInput { swipe(center,Offset(center.x * 0.4f,center.y),300) }
        settle()
        up.assertIsNotEnabled()
        assertEquals(2,peer.pointers.size)
    }
}
