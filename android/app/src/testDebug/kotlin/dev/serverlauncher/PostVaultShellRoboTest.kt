package dev.serverlauncher

import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Challenge
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.DeviceAccess
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.shadow.api.Shadow
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Workspaces

/** Real post-vault navigation. Synthetic workspace only, without opening storage or signing in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class PostVaultShellRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private val activity get() = owner.get()
    private val libraryOverride = "uniffi.component.server_launcher_core.libraryOverride"
    private var previous: String? = null

    @Before fun setup() {
        previous = System.getProperty(libraryOverride)
        val path = System.getenv("LAUNCHER_HOST_CORE")
        Assume.assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        System.setProperty(libraryOverride, library.absolutePath)
        owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        activity.enableEdgeToEdge()
    }

    @After fun close() {
        try { if (::owner.isInitialized) owner.pause().stop().destroy() }
        finally { previous?.let { System.setProperty(libraryOverride, it) } ?: System.clearProperty(libraryOverride) }
    }

    private fun text(id: Int) = activity.getString(id)
    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }
    private fun action(id: Int) = ui.onNode(hasText(text(id)) and hasClickAction() and visible)
    private fun settle() {
        // NavHost delivers its entry's RESUMED state after the animated transition.
        shadowOf(Looper.getMainLooper()).idle()
        ui.mainClock.advanceTimeBy(800)
        ui.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
    }
    private fun press(id: Int) { action(id).assertIsDisplayed().assertIsEnabled().performClick(); settle() }
    private fun heading(id: Int) = ui.onNode(hasText(text(id)) and heading).assertIsDisplayed()
    private fun back() {
        ui.onNode(hasContentDescription(text(R.string.back)) and hasClickAction() and visible).performClick()
        settle()
    }
    private fun show(host: HostConfig? = null) {
        val fixture = Workspaces(hosts = listOfNotNull(host), active = host?.id ?: "phone",
            recent = emptyList(), servers = emptyList(), identities = emptyMap(),
            pins = if (host == null) emptyMap() else mapOf(host.id to "SHA256:" + "A".repeat(43)))
        val preferences = LauncherPreferences(null).apply { startup(Page.Home, connect = false, check = false) }
        render { Shell(emptyList(), linked = false, initial = fixture, preferences = preferences) }
    }
    private fun render(content: @Composable () -> Unit) {
        activity.setContent(content = content)
        settle()
        val root = checkNotNull(activity.window.decorView.parent)
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        settle()
    }

    @Test fun freshPhoneCanOpenAndLeaveLinkTermuxWithoutStartingAnything() {
        show()
        heading(R.string.app_name)
        press(R.string.phone)
        heading(R.string.phone)
        ui.onNodeWithContentDescription(text(R.string.link_termux)).assertIsDisplayed().performClick()
        settle()
        heading(R.string.link_termux)
        action(R.string.install_termux).assertIsDisplayed()
        press(R.string.not_now)
        heading(R.string.phone)
        back()
        heading(R.string.app_name)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun addHostExposesPasswordAndTailscaleWithoutAnIdentity() {
        show()
        press(R.string.add_host)
        heading(R.string.add_host)
        press(R.string.password)
        action(R.string.password).assertIsSelected()
        action(R.string.verify_host).assertIsDisplayed()
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()
        press(R.string.tail_method)
        action(R.string.tail_method).assertIsSelected()
        action(R.string.verify_host).assertIsDisplayed()
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()
        back()
        heading(R.string.app_name)
    }

    @Test fun switchingOwnerFromTheSamePhonePageReturnsToTheNonHomeStart() {
        val preferences = LauncherPreferences(null).apply {
            startup(Page.More, connect = false, check = false)
            updateShortcuts(listOf(Page.Phone.name))
        }
        render { Shell(listOf(Host("preview-host", "Preview host", "Linux", "", false)),
            linked = false, preferences = preferences) }
        heading(R.string.more)
        ui.onNode(hasText("Home") and hasClickAction() and visible).assertIsDisplayed().performClick()
        settle()
        press(R.string.phone) // Home shortcut shows This phone without switching the workspace.
        heading(R.string.phone)
        press(R.string.switch_workspace)
        // Both the shortcut and drawer can be composed during the transition. Choose the drawer row.
        ui.onNode(hasText(text(R.string.phone)) and hasText(text(R.string.space)) and hasClickAction())
            .assertIsDisplayed().performClick()
        settle()
        heading(R.string.phone)
        back()
        heading(R.string.more)
    }

    @Test fun diagnosticsOpensAnIndependentSafeReportWithoutChangingMainProtection() {
        val config = HostConfig("private-fixture","Private fixture","private-fixture.invalid",22u,
            "demo","/private-fixture-dir",true,false,30u,true)
        val fixture = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = emptyMap())
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        render {
            SecureWindow() // Same default capture policy as the real post-vault launcher.
            Shell(emptyList(),linked = false,initial = fixture,preferences = preferences)
        }
        fun mainSecure() = activity.window.attributes.flags and FLAG_SECURE != 0
        assertTrue(mainSecure())
        press(R.string.more)
        ui.onNodeWithContentDescription(text(R.string.settings)).assertIsDisplayed().performClick()
        settle()
        val diagnostic = ui.onNode(hasText(text(R.string.opt_diagnostics)) and hasClickAction())
        diagnostic.performScrollTo().assertIsDisplayed().performClick()
        settle()
        heading(R.string.opt_diagnostics)
        assertNull(shadowOf(activity).nextStartedActivity)
        val launch = ui.onNode(hasText(text(R.string.screenshot_report_open)) and hasClickAction())
        launch.performScrollTo().assertIsDisplayed().performClick()
        settle()
        val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(ScreenshotReportActivity::class.java.name,intent.component?.className)
        assertNull(intent.data)
        assertNull(intent.extras)
        assertTrue(mainSecure())

        owner.pause().stop()
        val report = Robolectric.buildActivity(ScreenshotReportActivity::class.java,intent).setup().visible()
        try {
            settle()
            heading(R.string.screenshot_report_title)
            ui.onNodeWithText(text(R.string.screenshot_report_hint)).assertIsDisplayed()
            ui.onNodeWithText(config.address,substring = true).assertDoesNotExist()
            assertEquals(0,report.get().window.attributes.flags and FLAG_SECURE)
            assertTrue(mainSecure())
            press(R.string.screenshot_report_close)
            assertTrue(report.get().isFinishing)
        } finally { report.pause().stop().destroy() }
        owner.restart().start().resume().visible()
        settle()
        heading(R.string.opt_diagnostics)
        assertTrue(mainSecure())
    }

    @Test fun tailscaleConnectFromHomeReviewsThePinnedHostAndDiscardsALateDeviceApproval() {
        val host = HostConfig("protected-tailscale-fixture","Tailscale fixture","tailnet-fixture.invalid",
            22u,"demo","",true,true,30u,false)
        val pin = "SHA256:" + "A".repeat(43)
        val data = Workspaces(hosts = listOf(host),active = host.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(host.id to pin))
        val gate = Challenge(SystemClock::elapsedRealtime)
        var requests = 0
        val access = DeviceAccess(gate) { requests++; assertTrue(gate.begin(it)) }
        var connection: Connection? = null
        val preferences = LauncherPreferences(null)
        render {
            CompositionLocalProvider(LocalAccess provides access) {
                Shell(emptyList(),linked = false,initial = data,preferences = preferences,
                    observeConnection = { connection = it })
            }
        }
        ui.onNode(hasText(host.name) and hasClickAction() and visible).assertIsDisplayed().performClick()
        settle()
        press(R.string.tail_use)
        fun dialogText(value: String) = ui.onNode(hasText(value) and hasAnyAncestor(isDialog()))
        dialogText("${host.address}:22 · ${host.user}").assertIsDisplayed()
        dialogText(pin).assertIsDisplayed()
        assertEquals(0,requests)
        assertTrue(checkNotNull(ShadowDialog.getLatestDialog()?.window).attributes.flags and FLAG_SECURE != 0)
        press(R.string.tail_connect)
        assertEquals(1,requests)
        assertTrue(gate.current)
        assertFalse(checkNotNull(connection).busy)
        press(R.string.cancel_run)
        // This is Android's result arriving after the real review left composition.
        ui.runOnIdle { assertEquals(true,gate.result(true,true) { fail("Unexpected relock") }) }
        settle()
        assertEquals(1,requests)
        assertFalse(checkNotNull(connection).busy)
        assertNull(checkNotNull(connection).session)
        assertNull(shadowOf(activity).nextStartedActivity)
        ui.onNodeWithText(text(R.string.tail_open)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.saved_ssh_host_key)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.unchecked)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.verified)).assertDoesNotExist()
    }

    @Test fun pinnedHostOpensProtectedPasswordAndTailscaleReviewFromHome() {
        val host = HostConfig("fixture", "Saved host fixture", "host.test.invalid", 22u,
            "demo", "", true, false, 30u, true)
        show(host)
        val label = hasText(host.name) and hasClickAction() and visible
        ui.onNode(label).assertIsDisplayed().performClick()
        settle()
        ui.onNode(hasText(host.name) and heading).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.verify_host)).assertDoesNotExist()
        press(R.string.ssh_enter_password)
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertTextEquals("")
        action(R.string.ssh_once_connect).assertIsNotEnabled()
        val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
        assertTrue(window.attributes.flags and FLAG_SECURE != 0)
        press(R.string.cancel_run)
        press(R.string.tail_use)
        action(R.string.tail_connect).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.tail_open)).assertDoesNotExist()
        press(R.string.cancel_run)
        assertNull(shadowOf(activity).nextStartedActivity)
        back()
        heading(R.string.app_name)
    }
}
