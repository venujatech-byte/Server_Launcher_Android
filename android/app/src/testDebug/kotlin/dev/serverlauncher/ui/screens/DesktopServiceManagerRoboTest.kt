package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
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

/** Real Shell entry and return routes; only synthetic, typed status and a fake SSH owner. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class DesktopServiceManagerRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun desktopOpensReadOnlyXrdpManagerAndReturnsToViewerDraft() = exercise(rdp = true)
    @Test fun servicesOpensTigerVncManagerWithClearlySelectedDefault() = exercise(rdp = false)
    @Test fun vncStartRequiresAValidDraftAndOneSeparateReview() = exercise(rdp = false,start = true)

    private fun exercise(rdp: Boolean, start: Boolean = false) {
        val libraryOverride = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(libraryOverride)
        System.setProperty(libraryOverride,library.absolutePath)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val host = HostConfig("manager-fixture","Manager host","manager.test.invalid",
            22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val initial = Workspaces(hosts = listOf(host),active = host.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(host.id to pin))
        val expectedPort: UShort = if (rdp) 3389u else 5901u
        val expectedProtocol = if (rdp) DesktopServiceKind.XRDP else DesktopServiceKind.TIGER_VNC
        var reads = 0
        val preparations = AtomicInteger()
        var starts = 0
        var checks = 0
        val observed = "Owned loopback TigerVNC listener observed. Desktop login was not tested."
        val ssh = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture Linux",65uL,null,null,1uL)
            override suspend fun units(user: Boolean): List<ServiceRow> = emptyList()
            override fun prepareVncStart(display: UByte, width: UShort, height: UShort, depth: UByte): ReviewedTask? {
                check(start && !rdp)
                assertEquals(2,display.toInt())
                assertEquals(1280,width.toInt())
                assertEquals(720,height.toInt())
                assertEquals(24,depth.toInt())
                preparations.incrementAndGet()
                return object : ReviewedTask(NoHandle) {
                    override fun preview() = "TigerVNC start fixture :2 · port 5902"
                    override suspend fun run(): TaskResult {
                        starts++
                        return TaskResult(observed,"",0u,false)
                    }
                }
            }
            override suspend fun testRdpTransport(expectedSha256: ByteArray, security: RdpSecurity) {
                check(rdp)
                assertArrayEquals(ByteArray(32) { 0xA1.toByte() },expectedSha256)
                assertEquals(RdpSecurity.NLA,security)
                checks++
            }
            override suspend fun testVncTransport(port: UShort) {
                check(!rdp)
                assertEquals(expectedPort,port)
                checks++
            }
            override suspend fun desktopServiceStatus(protocol: DesktopServiceKind, port: UShort): DesktopServiceStatus {
                assertEquals(expectedProtocol,protocol)
                assertEquals(expectedPort,port)
                reads++
                return DesktopServiceStatus(port,true,true,
                    if (rdp) DesktopUnitState.FAILED else DesktopUnitState.UNKNOWN,DesktopUnitState.UNKNOWN,
                    XfceSessionVisibility(true,false),DesktopListenerState.LOOPBACK_OBSERVED)
            }
        }
        var route: Connection? = null
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        fun text(id: Int) = activity.getString(id)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        fun press(label: String) {
            val action = ui.onNode(hasText(label) and hasClickAction())
            if (!action.isDisplayed()) action.performScrollTo()
            action.assertIsDisplayed().assertIsEnabled().performClick()
            settle()
        }
        fun tab(id: Int) {
            val tab = ui.onNode(hasText(text(id)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
            tab.assertIsDisplayed().performClick()
            settle()
            tab.assertIsSelected()
        }
        try {
            activity.setContent {
                Shell(emptyList(),linked = false,initial = initial,preferences = preferences,
                    observeConnection = { route = it })
            }
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            settle()
            ui.runOnIdle {
                val saved = checkNotNull(route)
                auth.launch { saved.load(unlocked = true) { _,_ -> ssh } }
            }
            ui.waitUntil(5_000) { route?.session === ssh }
            press(text(if (rdp) R.string.desktop else R.string.services))
            if (!rdp) ui.onNodeWithText(text(R.string.manager_vnc_default)).performScrollTo().assertIsDisplayed()
            press(text(if (rdp) R.string.manager_open_xrdp else R.string.manager_open_tigervnc))
            assertEquals(0,reads)
            if (rdp) ui.onNodeWithText(text(R.string.manager_start_vnc)).assertDoesNotExist()
            if (start) {
                press(text(R.string.manager_start_vnc))
                val display = ui.onNode(hasContentDescription(text(R.string.manager_vnc_display)) and hasSetTextAction())
                display.performScrollTo().performTextReplacement("0")
                ui.onNodeWithText(text(R.string.manager_vnc_review_start)).assertIsNotEnabled()
                assertEquals(0,preparations.get())
                assertEquals(0,starts)
                display.performTextReplacement("2")
                val prepared = "TigerVNC start fixture :2 · port 5902"
                press(text(R.string.manager_vnc_review_start))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(prepared).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(1,preparations.get())
                assertEquals(0,starts)
                press(text(R.string.cancel_run))
                assertEquals(0,starts)
                press(text(R.string.manager_vnc_review_start))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(prepared).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(2,preparations.get())
                press(text(R.string.once))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(observed).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(1,starts)
                ui.onNodeWithContentDescription(text(R.string.back)).assertIsDisplayed().performClick()
                settle()
                tab(R.string.manager_history)
                ui.onNodeWithText(text(R.string.manager_vnc_start_confirmed)).assertIsDisplayed()
                ui.onNodeWithText(activity.getString(R.string.manager_port,5902)).assertIsDisplayed()
                assertEquals(0,reads)
                assertNull(shadowOf(activity).nextStartedActivity)
                return
            }
            assertEquals(0,checks)
            press(text(R.string.manager_transport_title))
            if (rdp) {
                assertEquals(0,checks)
                val fingerprint = ui.onNode(hasContentDescription(text(R.string.rdp_sha256)) and hasSetTextAction())
                fingerprint.performScrollTo().performTextReplacement("A1".repeat(32))
                press(text(R.string.manager_transport_confirm_pin))
            }
            val transport = text(if (rdp) R.string.manager_transport_rdp_ok else R.string.manager_transport_vnc_ok)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(transport).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1,checks)
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()

            ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
            val headline = text(if (rdp) R.string.manager_service_failed else R.string.manager_observed)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(headline).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(headline).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.manager_untested)).performScrollTo().assertIsDisplayed()
            assertEquals(1,reads)

            tab(R.string.manager_host)
            ui.onNodeWithText("manager.test.invalid:22 · demo").assertIsDisplayed()
            tab(R.string.manager_setup)
            ui.onNodeWithText(text(if (rdp) R.string.manager_provisioning else R.string.manager_vnc_provisioning))
                .assertIsDisplayed()
            tab(R.string.manager_manual)
            press(text(R.string.manager_manual_verify))
            ui.onNodeWithText(text(R.string.manager_manual_verify_hint)).performScrollTo().assertIsDisplayed()
            tab(R.string.manager_history)
            ui.onNodeWithText(text(R.string.manager_no_changes)).assertIsDisplayed()
            assertEquals(1,reads)

            tab(R.string.manager_status)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(false)
            settle()
            ui.onNodeWithText(headline).assertDoesNotExist()
            ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsNotEnabled()
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            settle()
            ui.onNodeWithText(headline).assertDoesNotExist()
            assertEquals(1,reads)

            press(activity.getString(R.string.manager_open_viewer,if (rdp) "RDP" else "VNC"))
            ui.onNode(hasContentDescription(text(R.string.port)) and hasSetTextAction()).assertTextEquals(expectedPort.toString())
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            auth.cancel()
            try { owner.pause().stop().destroy() }
            finally {
                vault.beginClose(ticket)
                vault.closed(ticket)
                previous?.let { System.setProperty(libraryOverride,it) } ?: System.clearProperty(libraryOverride)
            }
        }
    }
}
