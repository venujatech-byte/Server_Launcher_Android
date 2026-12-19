package dev.serverlauncher

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Challenge
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.DeviceAccess
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.nav.Appearance
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import dev.serverlauncher.ui.screens.Remote
import dev.serverlauncher.ui.screens.SETTINGS_CAPTURE_NONCE
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowViewRootImpl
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
    private fun tab(label: String) = ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private fun openSettings() {
        ui.onNode(hasText(text(R.string.settings)) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        settle()
    }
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
        ui.onNodeWithContentDescription(text(R.string.workspaces)).assertIsDisplayed().performClick()
        settle()
        press(R.string.add_host)
        heading(R.string.add_host)
        action(R.string.password).assertDoesNotExist()
        action(R.string.tail_method).assertDoesNotExist()
        press(R.string.ssh)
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

    class DeniedPasswordDocument : ContentProvider() {
        val opens = AtomicInteger()
        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?) = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opens.incrementAndGet()
            throw SecurityException("fixture-only-provider-details")
        }
    }

    @Test fun passwordDocumentCanCancelThenReportReadDenialAndOpenAgain() {
        val provider = Robolectric.setupContentProvider(DeniedPasswordDocument::class.java,"password.fixture")
        val host = HostConfig("password-document","Password document host","password.test.invalid",
            22u,"demo","",true,false,30u,true)
        show(host)
        ui.onNode(hasText(text(R.string.edit_remote)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().performClick()
        settle()
        selectEditorTab(R.string.ssh)

        fun launchPicker(): Int {
            val label = text(R.string.import_password)
            ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
            ui.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().performClick()
            settle()
            val chooser = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,chooser.intent.action)
            assertTrue(chooser.intent.hasCategory(Intent.CATEGORY_OPENABLE))
            return chooser.requestCode
        }
        fun returnPicker(code: Int, result: Int, data: Intent? = null) {
            owner.pause().stop()
            assertTrue(activity.activityResultRegistry.dispatchResult(code,result,data))
            owner.restart().start().resume().visible()
            settle()
        }
        val confirm = hasText(text(R.string.identity_import)) and hasClickAction() and hasAnyAncestor(isDialog())
        returnPicker(launchPicker(),Activity.RESULT_CANCELED)
        ui.onNode(confirm).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.identity_pick_expired)).assertDoesNotExist()
        assertEquals(0,provider.opens.get())

        val document = Intent().setData(Uri.parse("content://password.fixture/document/fixture-only-path"))
        returnPicker(launchPicker(),Activity.RESULT_OK,document)
        ui.onNodeWithText(host.address + ":22 · demo",substring = true,useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0,provider.opens.get())
        ui.onNode(confirm).assertIsDisplayed().performClick()

        val notice = text(R.string.identity_password_unreadable)
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        assertEquals(1,provider.opens.get())
        ui.onNodeWithText("fixture-only-provider-details",substring = true).assertDoesNotExist()
        ui.onNodeWithText("fixture-only-path",substring = true).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.password_saved)).assertDoesNotExist()

        returnPicker(launchPicker(),Activity.RESULT_CANCELED)
        ui.onNodeWithText(notice).assertDoesNotExist()
        assertEquals(1,provider.opens.get())
    }

    @Test fun addAtTheSameAddressCannotUseTheActiveHostsDesktopControls() {
        val host = desktopEditorHost()
        show(host)
        ui.onNodeWithContentDescription(text(R.string.workspaces)).assertIsDisplayed().performClick()
        settle()
        press(R.string.add_host)
        heading(R.string.add_host)
        editField(R.string.hostname,host.address)
        editField(R.string.user,"another-user")

        selectEditorTab(R.string.rdp)
        expectUnboundDesktopEditor(R.string.host_rdp_section)
        selectEditorTab(R.string.vnc)
        expectUnboundDesktopEditor(R.string.host_vnc_section)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun desktopControlsFollowOnlyTheUnchangedSavedHostEndpoint() {
        val host = desktopEditorHost()
        show(host)
        ui.onNode(hasText(text(R.string.edit_remote)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().performClick()
        settle()
        heading(R.string.edit_remote)

        selectEditorTab(R.string.rdp)
        ui.onNode(hasText(text(R.string.manager_open_xrdp)) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled()
        ui.onNode(hasText(text(R.string.viewer_host_review)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        ui.onNode(hasText(text(R.string.host_desktop_load)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertIsEnabled()

        selectEditorTab(R.string.general)
        editField(R.string.user,"another-user")
        selectEditorTab(R.string.rdp)
        expectUnboundDesktopEditor(R.string.host_rdp_section)

        selectEditorTab(R.string.general)
        editField(R.string.user,host.user)
        editField(R.string.port,"2222")
        selectEditorTab(R.string.vnc)
        expectUnboundDesktopEditor(R.string.host_vnc_section)

        selectEditorTab(R.string.general)
        editField(R.string.port,host.port.toString())
        selectEditorTab(R.string.vnc)
        ui.onNode(hasText(text(R.string.manager_open_tigervnc)) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled()
        ui.onNode(hasText(text(R.string.host_desktop_load)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText(text(R.string.host_desktop_save_host_first)).assertDoesNotExist()

        val port = ui.onNode(hasContentDescription(text(R.string.host_vnc_port)) and hasSetTextAction())
        val usePort = ui.onNode(hasText(activity.getString(R.string.viewer_use_vnc_display,5901,"1")) and hasClickAction())
        fun vncAction(id: Int) = ui.onNode(hasText(text(id)) and hasClickAction())
        fun checkNoVncTarget() {
            vncAction(R.string.manager_open_tigervnc).assertDoesNotExist()
            vncAction(R.string.viewer_host_review).assertDoesNotExist()
            vncAction(R.string.vnc_need_ssh).assertDoesNotExist()
        }
        editField(R.string.host_vnc_port,"100")
        ui.onNodeWithText(text(R.string.host_vnc_port_hint)).performScrollTo().assertIsDisplayed()
        usePort.assertDoesNotExist()
        checkNoVncTarget()

        editField(R.string.host_vnc_port,"1")
        usePort.performScrollTo().assertIsDisplayed().assertIsEnabled()
        port.performScrollTo().assertIsDisplayed().assertTextEquals("1")
        checkNoVncTarget()
        assertNull(shadowOf(activity).nextStartedActivity)

        usePort.performScrollTo().assertIsDisplayed().performClick()
        settle()
        port.performScrollTo().assertIsDisplayed().assertTextEquals("5901")
        usePort.assertDoesNotExist()
        ui.onNodeWithText(text(R.string.host_desktop_vnc_limits)).performScrollTo().assertIsDisplayed()
        vncAction(R.string.vnc_need_ssh).performScrollTo().assertIsDisplayed()

        vncAction(R.string.manager_open_tigervnc).performScrollTo().assertIsDisplayed().performClick()
        settle()
        heading(R.string.manager_tigervnc)
        selectEditorTab(R.string.manager_setup)
        ui.onNodeWithText(activity.getString(R.string.manager_port,5901)).performScrollTo().assertIsDisplayed()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    private fun desktopEditorHost() = HostConfig("desktop-fixture","Saved desktop host","desktop.test.invalid",
        22u,"demo","",true,false,30u,false)

    private fun editField(id: Int, value: String) {
        ui.onNode(hasContentDescription(text(id)) and hasSetTextAction())
            .performScrollTo().assertIsDisplayed().performTextReplacement(value)
        settle()
    }

    private fun selectEditorTab(id: Int) {
        tab(text(id)).performScrollTo().assertIsDisplayed().performClick()
        settle()
        tab(text(id)).assertIsSelected()
    }

    private fun expectUnboundDesktopEditor(section: Int) {
        ui.onNodeWithText(text(section)).performScrollTo().assertIsDisplayed()
        for (id in listOf(R.string.host_desktop_load,R.string.viewer_host_review,R.string.host_desktop_same_user,
            R.string.viewer_profiles,R.string.png_prepare,R.string.manager_open_xrdp,R.string.manager_open_tigervnc)) {
            ui.onNodeWithText(text(id)).assertDoesNotExist()
        }
        ui.onNodeWithText(text(R.string.host_desktop_save_host_first)).performScrollTo().assertIsDisplayed()
    }

    @Test fun switchingOwnerOnRootHomeReturnsToTheNonHomeStart() {
        val preferences = LauncherPreferences(null).apply {
            startup(Page.Apps, connect = false, check = false)
        }
        val info = Remote("preview-fixture.invalid", 22, "demo", "", "–", "–", false, "", "")
        render { Shell(listOf(Host("preview-host", "Preview host", "Linux", "", false, info)),
            linked = false, preferences = preferences) }
        heading(R.string.apps)
        tab("Home").assertIsDisplayed().performClick()
        settle()
        ui.onNode(hasText("Preview host") and heading).assertIsDisplayed()
        ui.onNodeWithContentDescription(text(R.string.workspaces)).assertIsDisplayed().performClick()
        settle()
        ui.onNode(hasText(text(R.string.phone)) and hasText(text(R.string.space)) and hasClickAction())
            .assertIsDisplayed().performClick()
        settle()
        heading(R.string.app_name)
        ui.onNode(hasText("Preview host") and heading).assertDoesNotExist()
        ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        heading(R.string.apps)
    }

    @Test fun diagnosticsOpensAnIndependentSafeReportWithoutChangingMainProtection() {
        val config = HostConfig("private-fixture","Private fixture","private-fixture.invalid",22u,
            "demo","/private-fixture-dir",true,false,30u,true)
        val fixture = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = emptyMap())
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        render {
            SecureWindow() // Explicit screenshot blocking does not prevent a safe report.
            Shell(emptyList(),linked = false,initial = fixture,preferences = preferences)
        }
        fun mainSecure() = activity.window.attributes.flags and FLAG_SECURE != 0
        assertTrue(mainSecure())
        openSettings()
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
        ui.onNode(hasText(host.name) and heading).assertIsDisplayed()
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

    @Test fun realSettingsScreenshotViewsAreReadOnlyAndRefuseStaleNavigation() {
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value)
        assertNotEquals(0L,ticket)
        val chosenAppearance = Appearance(theme = 7,accent = 2,size = 1,customAccent = 0x123456)
        val preferences = LauncherPreferences(null).apply {
            startup(Page.Home,connect = false,check = false)
            appearance(chosenAppearance)
        }
        val fixture = Workspaces(hosts = emptyList(),active = "phone",recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = emptyMap())
        fun secure() = activity.window.attributes.flags and FLAG_SECURE != 0
        fun select(label: Int) {
            ui.onNode(hasText(text(label)) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
            settle()
        }
        fun launch(): android.content.Intent {
            select(R.string.settings_capture_open)
            return checkNotNull(shadowOf(activity).nextStartedActivity).also { intent ->
                assertEquals(ScreenshotReportActivity::class.java.name,intent.component?.className)
                assertNull(intent.data)
                assertEquals(setOf(SETTINGS_CAPTURE_NONCE),intent.extras?.keySet())
                assertEquals(36,intent.getStringExtra(SETTINGS_CAPTURE_NONCE)?.length)
                assertTrue(secure())
            }
        }
        try {
            render {
                SecureWindow()
                Shell(emptyList(),linked = false,initial = fixture,preferences = preferences)
            }
            openSettings()

            select(R.string.opt_keys)
            val stale = launch()
            back()
            val refused = Robolectric.buildActivity(ScreenshotReportActivity::class.java,stale).setup()
            try { assertTrue(refused.get().isFinishing) }
            finally { refused.pause().stop().destroy() }
            assertTrue(secure())

            select(R.string.opt_keys)
            val expired = launch()
            ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(3_001))
            back()
            for (page in listOf(R.string.opt_keys,R.string.appearance)) {
                select(page)
                val request = launch()
                if (page == R.string.appearance) {
                    assertNotEquals(expired.getStringExtra(SETTINGS_CAPTURE_NONCE),
                        request.getStringExtra(SETTINGS_CAPTURE_NONCE))
                    val late = Robolectric.buildActivity(ScreenshotReportActivity::class.java,expired).setup()
                    try { assertTrue(late.get().isFinishing) }
                    finally { late.pause().stop().destroy() }
                }
                owner.pause().stop()
                val capture = Robolectric.buildActivity(ScreenshotReportActivity::class.java,request).setup().visible()
                try {
                    settle()
                    assertFalse(capture.get().isFinishing)
                    assertEquals(0,capture.get().window.attributes.flags and FLAG_SECURE)
                    assertTrue(secure())
                    heading(page)
                    ui.onNodeWithText(text(R.string.settings_capture_title)).assertIsDisplayed()
                    if (page == R.string.appearance) {
                        ui.onNodeWithText("Nord").performScrollTo().assertIsDisplayed().assertIsSelected().assertIsNotEnabled()
                        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText)).assertDoesNotExist()
                        ui.onNodeWithText(text(R.string.opt_custom_accent)).assertDoesNotExist()
                        ui.runOnIdle { assertTrue(vault.beginClose(ticket)) }
                        settle()
                    } else {
                        ui.onNodeWithText(text(R.string.opt_nav)).assertIsDisplayed()
                        // Deliver the public Window.Callback events in order. The Robolectric
                        // ViewRoot shadow can coalesce two consecutive focus updates.
                        ui.runOnIdle {
                            val window = checkNotNull(capture.get().window.callback)
                            window.onWindowFocusChanged(true)
                            assertFalse("Gaining focus must not close the allowed capture",capture.get().isFinishing)
                            window.onWindowFocusChanged(false)
                        }
                    }
                    ui.waitUntil(timeoutMillis = 5_000) { capture.get().isFinishing }
                    assertTrue("Safe capture must close after focus loss or vault retirement: ${text(page)}",
                        capture.get().isFinishing)
                } finally {
                    capture.pause().stop().destroy()
                    owner.restart().start().resume().visible()
                    settle()
                }
                assertTrue(secure())
                assertEquals(chosenAppearance,preferences.appearance)
                back()
            }
        } finally {
            vault.beginClose(ticket)
            vault.closed(ticket)
        }
    }

    @Test fun pinnedHostOpensProtectedPasswordAndTailscaleReviewFromHome() {
        val host = HostConfig("fixture", "Saved host fixture", "host.test.invalid", 22u,
            "demo", "", true, false, 30u, true)
        show(host)
        assertEquals(0, activity.window.attributes.flags and FLAG_SECURE)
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
        ui.onNode(hasText(host.name) and heading).assertIsDisplayed()
        openSettings()
        assertEquals(0, activity.window.attributes.flags and FLAG_SECURE)
    }
}
