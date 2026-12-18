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

    private fun exercise(rdp: Boolean) {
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
        val ssh = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture Linux",65uL,null,null,1uL)
            override suspend fun units(user: Boolean): List<ServiceRow> = emptyList()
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
            ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
            val headline = text(if (rdp) R.string.manager_service_failed else R.string.manager_observed)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(headline).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(headline).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.manager_untested)).performScrollTo().assertIsDisplayed()
            assertEquals(1,reads)

            tab(R.string.manager_host)
            ui.onNodeWithText("manager.test.invalid:22 · demo").assertIsDisplayed()
            tab(R.string.manager_setup)
            ui.onNodeWithText(text(R.string.manager_provisioning)).assertIsDisplayed()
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
