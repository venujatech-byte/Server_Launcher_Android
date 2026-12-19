package dev.serverlauncher.ui.screens

import android.content.Intent
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.rememberConnection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** Real remote navigation/focus and synthetic session results; no DNS, device, sign-in or secret. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36],qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class HostAutoArrivalRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var activity: ActivityController<FragmentActivity>
    private var vault = 0L
    private var covered by mutableStateOf(false)
    private val accepted = CompletableDeferred<Unit>()
    private var savedCalls = 0
    private var manualCalls = 0
    private var openedPage: Page? = null
    private var summaries = 0
    private var tailscaleCalls = 0
    private lateinit var owner: Connection
    private lateinit var navigate: (Page) -> Unit
    private val pin = "SHA256:" + "A".repeat(43)
    private val token = "Server_check-2026"
    private val peer = object : Session(NoHandle) {
        private var stopped = false
        override fun retire() { stopped = true }
        override fun connected() = !stopped
        override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/",emptyList(),false)
        override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = emptyList()
        override fun dockerReadSudoRemembered() = false
        override suspend fun summary(): Summary {
            summaries++
            return Summary("Fixture OS",0uL,0u,0u,0uL)
        }
    }

    @Before fun setup() {
        val owners = VaultLease.owners
        vault = owners.claim(owners.state.value)
        check(vault != 0L)
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
    }

    @After fun finished() {
        try {
            if (::owner.isInitialized) owner.close()
            if (::activity.isInitialized) activity.pause().stop().destroy()
        } finally {
            if (VaultLease.owners.beginClose(vault)) VaultLease.owners.closed(vault)
        }
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
    }

    private fun hostFocus(focused: Boolean) {
        ui.runOnIdle {
            val root = checkNotNull(activity.get().window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
        }
        settle()
    }

    private fun show(mode: HostAutoMode?, locked: Boolean = false, configured: Boolean = true,
                     verified: Boolean = true, legacyOptIn: Boolean = false, page: Page = Page.Home,
                     openAgain: (suspend () -> Session)? = null, openFirst: (suspend () -> Session)? = null,
                     openManual: (suspend () -> Session)? = null) {
        val config = HostConfig("fixture","Saved fixture","host.invalid",22u,"demo","",true,false,30u,true)
        val remote = Remote(config.address,22,config.user,"","","",false,"",if (verified) pin else "")
        val host = Host(config.id,config.name,"Linux","",false,remote,config,Identity(null,null,configured),mode)
        val savedFixture = if (mode == HostAutoMode.TAILSCALE) null else Connection(host,
            openSaved = { reviewed,key ->
                assertEquals(config,reviewed)
                assertEquals(pin,key)
                manualCalls++
                checkNotNull(openManual) { "Unexpected manual authentication" }.invoke()
            },
            openAutomatic = { reviewed,key,expected ->
                assertEquals(config,reviewed)
                assertEquals(pin,key)
                assertEquals(mode,expected)
                savedCalls++
                if (savedCalls == 1) openFirst?.invoke() ?: peer else checkNotNull(openAgain).invoke()
            })
        val settings = activity.get().getSharedPreferences("auto-fixture",0)
        settings.edit().putBoolean("protection",locked).commit()
        val preferences = LauncherPreferences(settings).apply { startup(Page.Home,legacyOptIn,false) }
        activity.get().setContent { LauncherTheme {
            // Match Shell: the Activity, not the Home destination, owns STOP/RESUME.
            val connection = savedFixture ?: checkNotNull(rememberConnection(host))
            SideEffect { owner = connection }
            val nav = rememberNavController()
            val tab = if (page == Page.Files || page == Page.Desktop || page == Page.Services) Page.Home else page
            val route = Route(page,tab)
            SideEffect { navigate = { next -> nav.navigate(Route(next,next)) } }
            NavHost(nav,route) {
                composable<Route> { entry ->
                    val a = Actions(go = { openedPage = it },back = {},panel = {},review = {},workspace = config.id,
                        save = { error("Unexpected save") },delete = {},unlock = { error("Unexpected unlock") },
                        trust = { _,_,_ -> error("Unexpected trust") },preview = false,
                        identity = { error("Unexpected credential change") },connection = connection,covered = covered,
                        recent = emptyList(),record = {},integration = null,servers = emptyList(),
                        saveServer = { _,_,_ -> },openServer = {},preferences = preferences,lock = {},
                        canRestore = false,restored = {})
                    CompositionLocalProvider(LocalPickerNavigation provides nav) {
                        if (mode != HostAutoMode.TAILSCALE) Destination(entry.toRoute<Route>(),a,host,false,1,null)
                        else RemoteOverview(a,host,remote,home = true,linked = false,automaticTailscale = { reviewed,key,challenge ->
                            assertEquals(config,reviewed)
                            assertEquals(pin,key)
                            tailscaleCalls++
                            challenge.requireLogin(token)
                            accepted.await()
                            peer
                        },tailscale = { _,_,_ -> error("Unexpected manual Tailscale fallback") })
                    }
                }
            }
        } }
        ui.mainClock.advanceTimeBy(800)
        settle()
    }

    @Test fun savedModeStartsOnceOnForegroundArrivalAndNeverFallsBackToTailscale() {
        covered = true
        show(HostAutoMode.SAVED_SSH)
        hostFocus(true)
        assertEquals(0,savedCalls)
        ui.runOnIdle { covered = false }
        settle()
        assertEquals(1,savedCalls)
        assertSame(peer,owner.session)
        ui.onNodeWithText("Use saved password").assertDoesNotExist()
        ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
        ui.runOnIdle { owner.close() }
        hostFocus(false)
        hostFocus(true)
        assertEquals(1,savedCalls)
        assertEquals(0,tailscaleCalls)
    }

    @Test fun savedHostStartsInConsoleAndRecoversOneLostLeaseWithoutReissuingWork() {
        val second = object : Session(NoHandle) {
            private var retired = false
            override fun connected() = !retired
            override fun retire() { retired = true }
            override suspend fun summary() = Summary("Recovered fixture",0uL,0u,0u,0uL)
        }
        covered = true
        show(HostAutoMode.SAVED_SSH,page = Page.Console,openAgain = { second })
        hostFocus(true)
        assertEquals(0,savedCalls)
        ui.runOnIdle { covered = false }
        settle()
        assertEquals(1,savedCalls)
        assertSame(peer,owner.session)
        ui.runOnIdle { peer.retire() }
        ui.mainClock.advanceTimeBy(3_500)
        settle()
        assertEquals(2,savedCalls)
        assertSame(second,owner.session)
        ui.runOnIdle { second.retire() }
        ui.mainClock.advanceTimeBy(5_000)
        settle()
        assertEquals(2,savedCalls)
        assertNull(owner.session)
        assertEquals(0,tailscaleCalls)
    }

    @Test fun filesShowOnlyTheManagedRecoveryWhileItsExactSshLeaseIsPending() =
        verifyManagedDestinationRecovery(Page.Files,activity.get().getString(R.string.png_connect))

    @Test fun offlineDockerReconnectsInPlaceOnlyAfterAnExplicitTap() {
        show(HostAutoMode.DISABLED,page = Page.Docker,openManual = { peer })
        hostFocus(true)
        assertEquals(0,manualCalls)
        assertEquals(0,savedCalls)
        val reconnect = ui.onNode(hasText(activity.get().getString(R.string.png_connect)) and hasClickAction())
        val captured = checkNotNull(reconnect.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        reconnect.performClick()
        settle()
        assertSame(peer,owner.session)
        assertEquals(1,manualCalls)
        assertNull(openedPage)
        ui.runOnIdle { captured() }
        settle()
        assertEquals(1,manualCalls)
        assertEquals(0,savedCalls)
        reconnect.assertDoesNotExist()
    }

    @Test fun offlineDockerWithAnUnverifiedRouteCanOnlyOpenSshSetup() {
        show(HostAutoMode.DISABLED,verified = false,page = Page.Docker)
        hostFocus(true)
        ui.onNodeWithText(activity.get().getString(R.string.png_connect)).assertDoesNotExist()
        ui.onNode(hasText(activity.get().getString(R.string.engine_ssh_setup)) and hasClickAction()).performClick()
        assertEquals(Page.Overview,openedPage)
        assertEquals(0,manualCalls)
        assertEquals(0,savedCalls)
    }

    @Test fun dockerShowsOnlyTheManagedRecoveryWhileItsExactSshLeaseIsPending() =
        verifyManagedDestinationRecovery(Page.Docker,activity.get().getString(R.string.engine_ssh_hint))

    @Test fun appsShowOnlyManagedRecoveryThenRequireAnExplicitPackageReview() {
        verifyManagedDestinationRecovery(Page.Apps,"Connect a verified SSH host")
        ui.onNodeWithText("Read installed packages").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun desktopShowsOnlyManagedRecoveryBeforeTheBuiltInViewerReview() {
        // Desktop opens the local settings notebook; authorize the test library, not a real vault or host.
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        Assume.assumeTrue("Optional host library for Desktop settings read",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        try {
            verifyManagedDestinationRecovery(Page.Desktop,activity.get().getString(R.string.vnc_need_ssh))
            val builtIn = activity.get().getString(R.string.viewer_builtin_open,"RDP")
            ui.onNode(hasText(builtIn) and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsEnabled()
        } finally {
            previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
        }
    }

    @Test fun navigatingFromServicesDuringAutoSignInLeavesOneExplicitRetryOnApps() {
        var interrupted = false
        covered = true
        show(HostAutoMode.SAVED_SSH,page = Page.Services,openFirst = {
            try { awaitCancellation() } finally { interrupted = true }
        },openAgain = { peer })
        hostFocus(true)
        ui.runOnIdle { covered = false }
        settle()
        assertTrue(owner.busy)
        assertEquals(1,savedCalls)
        assertNull(owner.session)

        ui.runOnIdle { navigate(Page.Apps) }
        ui.mainClock.advanceTimeBy(1_000)
        settle()
        assertTrue(interrupted)
        assertFalse(owner.busy)
        assertNull(owner.session)
        assertEquals(0,owner.error)
        assertEquals(1,savedCalls)
        ui.onNodeWithText("Connect a verified SSH host").assertDoesNotExist()
        ui.onNodeWithText(activity.get().getString(R.string.ssh_retry_ready)).assertIsDisplayed()
        val retry = ui.onNode(hasText(activity.get().getString(R.string.host_auto_retry)) and hasClickAction())
        val captured = checkNotNull(retry.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        retry.performClick()
        settle()
        assertSame(peer,owner.session)
        assertEquals(2,savedCalls)
        assertEquals(1,summaries)
        ui.runOnIdle { captured() }
        settle()
        assertEquals(2,savedCalls)
        assertEquals(1,summaries)
        retry.assertDoesNotExist()
        ui.onNodeWithText("Read installed packages").assertIsDisplayed().assertIsEnabled()
    }

    private fun verifyManagedDestinationRecovery(page: Page, redundant: String) {
        val reconnected = CompletableDeferred<Unit>()
        val second = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Recovered fixture",0uL,0u,0u,0uL)
            override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/",emptyList(),false)
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = emptyList()
            override fun dockerReadSudoRemembered() = false
        }
        covered = true
        show(HostAutoMode.SAVED_SSH,page = page,openAgain = { reconnected.await(); second })
        hostFocus(true)
        assertEquals(0,savedCalls)
        ui.runOnIdle { covered = false }
        settle()
        assertSame(peer,owner.session)
        ui.runOnIdle { peer.retire() }
        ui.mainClock.advanceTimeBy(3_500)
        settle()
        assertEquals(2,savedCalls)
        assertNull(owner.session)
        ui.onNodeWithText(activity.get().getString(R.string.ssh_reconnecting)).assertIsDisplayed()
        ui.onNodeWithText(redundant).assertDoesNotExist()
        ui.onNodeWithText(activity.get().getString(R.string.connect_first)).assertDoesNotExist()
        reconnected.complete(Unit)
        settle()
        assertSame(second,owner.session)
        assertEquals(2,savedCalls)
        assertEquals(0,tailscaleCalls)
    }

    @Test fun legacyStartupOptInStartsOnlyConfiguredSavedSshThroughHome() {
        covered = true
        show(null,legacyOptIn = true)
        hostFocus(true)
        ui.runOnIdle { covered = false }
        settle()
        assertEquals(1,savedCalls)
        assertEquals(0,tailscaleCalls)
        assertSame(peer,owner.session)
    }

    @Test fun configuredTailscaleStartsOnceAndLateRefreshDoesNotFallBack() {
        covered = true
        show(HostAutoMode.TAILSCALE,configured = false)
        hostFocus(true)
        assertEquals(0,tailscaleCalls)
        ui.runOnIdle { covered = false }
        settle()
        viewerWindowFocus(true)
        settle()
        val browser = checkNotNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW,browser.action)
        assertTrue(browser.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://login.tailscale.com/a/" + token,browser.dataString)
        assertEquals(1,tailscaleCalls)
        assertEquals(0,savedCalls)
        assertNull(owner.session)
        viewerWindowFocus(false)
        viewerWindowFocus(true)
        settle()
        assertNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(1,tailscaleCalls)
        ui.onNodeWithText("Continue").assertDoesNotExist()

        // A shadow intent doesn't background the host. Drive Android's real observer.
        activity.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(owner.browserHandoff)
        accepted.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(owner.busy)
        assertNull(owner.session)
        assertEquals(0,summaries)

        activity.restart().start().resume().visible()
        settle()
        viewerWindowFocus(true)
        settle()
        assertFalse(owner.browserHandoff)
        assertNull(owner.session)
        assertEquals(0,summaries)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(1,tailscaleCalls)
        ui.onNode(hasText("Continue") and hasClickAction()).assertIsDisplayed().performClick()
        settle()
        assertSame(peer,owner.session)
        val refresh = ui.onNodeWithContentDescription(activity.get().getString(R.string.refresh))
        refresh.performClick()
        settle()
        assertEquals(2,summaries)
        val observed = checkNotNull(refresh.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            peer.retire() // The previously rendered Refresh still observes the old session.
            assertTrue(observed())
        }
        settle()
        assertEquals(2,summaries)
        assertEquals(0,owner.error) // Generic fallback would instead ask for a saved password.
        assertNull(owner.session)
        assertEquals(0,savedCalls)
        assertEquals(1,tailscaleCalls)
    }

    @Test fun foregroundTailscaleStillNeverAutoOpensBrowserWithAppLock() {
        covered = true
        show(HostAutoMode.TAILSCALE,locked = true)
        hostFocus(true)
        ui.runOnIdle { covered = false }
        settle()
        viewerWindowFocus(true)
        settle()
        assertEquals(1,tailscaleCalls)
        assertEquals(0,savedCalls)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
        ui.onNodeWithText("Open Tailscale login").assertIsDisplayed()
    }

    @Test fun savedModeWithNoCredentialDoesNotUseTailscale() {
        show(HostAutoMode.SAVED_SSH,configured = false)
        hostFocus(true)
        assertEquals(0,savedCalls)
        assertEquals(0,tailscaleCalls)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
    }

    @Test fun noPinNeverMakesAnAutomaticRequest() {
        show(HostAutoMode.SAVED_SSH,verified = false)
        hostFocus(true)
        ui.onNodeWithText("Verify host").assertIsDisplayed()
        assertEquals(0,savedCalls)
        assertEquals(0,tailscaleCalls)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
    }
}
