package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.ui.platform.LocalContext
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.Challenge
import dev.serverlauncher.data.DeviceAccess
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.TAILSCALE_WAIT_MS
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.rememberConnection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import java.time.Duration
import uniffi.server_launcher_core.*

/** Real Overview and lifecycle, synthetic pinned SSH peer. No server, browser, VPN or credential. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h720dp-port-mdpi")
class TailscaleRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var activity: ActivityController<FragmentActivity>
    private lateinit var route: Connection
    private var prefs = LauncherPreferences(null)
    private val cfg = HostConfig("fixture","Demo","host.test",22u,"demo","",true,false,30u,false)
    private val info = Remote(cfg.address,22,cfg.user,"","","",false,"","SHA256:" + "A".repeat(43))
    private val pending = CompletableDeferred<Unit>()
    private val challenge = Challenge(SystemClock::elapsedRealtime)
    private val device = DeviceAccess(challenge) { require(challenge.begin(it)) }
    private val destination = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private var covered by mutableStateOf(false)
    private var picker by mutableStateOf(false)
    private var nextPage: Page? = null
    private var calls = 0
    private var overviewVault = 0L
    private var summaries = 0
    private var retired = false
    private val peer = object : Session(NoHandle) {
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary(): Summary {
            summaries++
            return Summary("Linux",null,null,null,1uL)
        }
    }

    @Before fun setup() { activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible() }
    @After fun close() {
        try { activity.pause().stop().destroy() }
        finally {
            val vault = VaultLease.owners
            if (vault.beginClose(overviewVault)) vault.closed(overviewVault)
        }
    }

    private fun overviewFocus(focused: Boolean) {
        ui.runOnIdle {
            val root = checkNotNull(activity.get().window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
        }
        ui.waitForIdle()
    }

    private fun show(target: Remote = info, check: String? = "0123456789ab",
                     protected: Boolean = false, password: Boolean = false,
                     beforeCheck: CompletableDeferred<Unit>? = null,
                     startBrowser: ((Intent) -> Unit)? = null, overviewNavigation: Boolean = false,
                     firstTransportFailure: Boolean = false) {
        if (overviewNavigation) {
            val owners = VaultLease.owners
            overviewVault = owners.claim(owners.state.value)
            kotlin.check(overviewVault != 0L)
        }
        val profile = cfg.copy(port = target.port.toUShort(),unlock = protected,passwordAuth = password)
        if (protected) destination.lifecycle.currentState = Lifecycle.State.RESUMED
        val host = Host(profile.id,profile.name,"Linux","",false,target,profile)
        val context = if (startBrowser == null) activity.get() else object : ContextWrapper(activity.get()) {
            override fun startActivity(intent: Intent) = startBrowser(intent)
        }
        activity.get().setContent { LauncherTheme {
            route = checkNotNull(rememberConnection(host))
            val a = Actions(go = { nextPage = it },back = {},panel = {},review = {},workspace = profile.id,
                save = {},delete = {},unlock = device.request,trust = { _,_,_ -> },
                preview = false,identity = { error("Unexpected import") },connection = route,covered = covered,
                recent = emptyList(),record = {},integration = null,servers = emptyList(),
                saveServer = { _,_,_ -> },openServer = {},preferences = prefs,lock = {},canRestore = false,restored = {})
            val page = if (protected) destination else LocalLifecycleOwner.current
            val content: @Composable () -> Unit = {
                val connect: suspend (HostConfig,String,TailscaleCheck) -> Session = { config, pin, login ->
                    assertEquals(profile,config)
                    assertEquals(info.fingerprint,pin)
                    calls++
                    if (firstTransportFailure && calls == 1) throw RemoteException.Offline()
                    beforeCheck?.await()
                    (if (picker) "0123456789ab" else check)?.let(login::requireLogin)
                    if (picker) kotlinx.coroutines.awaitCancellation()
                    pending.await()
                    peer
                }
                if (picker) FrameReconnect(a,tailscale = connect) else Overview(a,host,target,connect)
            }
            CompositionLocalProvider(LocalAccess provides device,LocalContext provides context) {
                if (overviewNavigation) {
                    val nav = rememberNavController()
                    NavHost(nav,Route(Page.Overview,Page.Overview)) {
                        composable<Route> {
                            CompositionLocalProvider(LocalPickerNavigation provides nav,content = content)
                        }
                    }
                } else CompositionLocalProvider(LocalLifecycleOwner provides page,content = content)
            }
        } }
        if (overviewNavigation) ui.mainClock.advanceTimeBy(800)
        ui.waitForIdle()
        assertNull(route.host.identity)
    }

    private fun press(label: String) {
        val button = ui.onNode(hasClickAction() and hasText(label))
        if (!button.isDisplayed()) button.performScrollTo()
        button.assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitForIdle()
    }

    private fun start(called: Int = 0) {
        press("Use Tailscale SSH")
        assertEquals(called,calls)
        viewerWindowFocus(true)
        press("Connect with Tailscale")
        assertEquals(called + 1,calls)
    }

    private fun noBrowser() { assertNull(shadowOf(activity.get()).nextStartedActivity) }

    private fun browserOpened(token: String = "0123456789ab") {
        val intent = checkNotNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://login.tailscale.com/a/$token",intent.dataString)
        assertNull(intent.extras)
        noBrowser()
    }

    private fun returned() {
        activity.restart().start().resume().visible()
        ui.waitForIdle()
    }

    // The Activity dispatches its device result just before NavHost resumes the destination.
    private fun approveBeforePageResume(interrupted: Boolean = false) {
        ui.runOnIdle {
            destination.lifecycle.currentState = Lifecycle.State.STARTED
            assertTrue(challenge.result(true,true) { error("Unexpected lock") } == true)
            if (interrupted) destination.lifecycle.currentState = Lifecycle.State.CREATED
            destination.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
    }

    @Test fun protectedHostResumesAfterDeviceApprovalWithoutGrantingABrowserException() {
        prefs.vaultPassword = true
        show(protected = true)
        press("Use Tailscale SSH")
        press("Connect with Tailscale")
        assertEquals(0,calls)
        approveBeforePageResume()
        assertEquals(1,calls)
        noBrowser()
        viewerWindowFocus(true)
        press("Open Tailscale login") // Simulate split screen: no stop for the browser.
        browserOpened()
        pending.complete(Unit)
        press("Continue")
        assertTrue(challenge.holdForPrompt())
        activity.pause().stop() // Older Android keyguard activity.
        assertTrue(route.busy)
        assertNull(route.session)
        returned()
        assertEquals(0,summaries)
        approveBeforePageResume()
        assertSame(peer,route.session)
        assertEquals(1,summaries)
    }

    @Test fun approvalCannotSurviveAnotherStopBeforeDestinationResume() {
        show(protected = true)
        press("Use Tailscale SSH")
        press("Connect with Tailscale")
        approveBeforePageResume(interrupted = true)
        assertEquals(0,calls)
        assertNull(route.session)
    }

    @Test fun passwordPromptAlsoWaitsForTheProtectedDestination() {
        show(protected = true,password = true)
        press("Enter SSH password")
        ui.onNodeWithText("Connect once").assertDoesNotExist()
        approveBeforePageResume()
        ui.onNodeWithText("Connect once").assertIsNotEnabled()
        assertEquals(0,calls)
    }

    @Test fun serverRefusalNeverPublishesASessionOrRetries() {
        show(check = null)
        start()
        pending.completeExceptionally(RemoteException.Denied())
        ui.waitForIdle()
        assertEquals(R.string.tail_denied,route.error)
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(1,calls)
        noBrowser()
        press("Try again")
        ui.onNodeWithText("Connect with Tailscale").assertIsDisplayed()
        assertEquals(1,calls) // Retry opens a fresh review, never another request by itself.
        press("Cancel")
        noBrowser()
    }

    @Test fun acceptedOverviewTapShowsNoConnectingPopupAndNeedsNoBrowser() {
        show(check = null,overviewNavigation = true)
        overviewFocus(true)
        press("Use Tailscale SSH")
        assertEquals(1,calls)
        assertTrue(route.busy)
        ui.onNode(isDialog()).assertDoesNotExist()
        assertNull(route.session)
        noBrowser()

        pending.complete(Unit)
        ui.waitForIdle()
        ui.onNode(isDialog()).assertDoesNotExist()
        assertSame(peer,route.session)
        assertEquals(1,calls)
        assertEquals(1,summaries)
        noBrowser()
    }

    @Test fun inlineRetryWaitsForTheOriginalPageFocusAndNeverShowsASecondReview() {
        show(check = null, overviewNavigation = true, firstTransportFailure = true)
        overviewFocus(true)
        press("Use Tailscale SSH")
        assertEquals(1,calls)
        assertEquals(R.string.tail_unreachable,route.error)
        assertNull(route.session)
        noBrowser()

        overviewFocus(false)
        viewerWindowFocus(true)
        press("Retry connection")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText("Connect with Tailscale").assertDoesNotExist()
        assertEquals(1,calls)

        overviewFocus(true)
        assertEquals(2,calls)
        assertTrue(route.busy)
        ui.onNode(isDialog()).assertDoesNotExist()
        noBrowser()
        pending.complete(Unit)
        ui.waitForIdle()
        assertSame(peer,route.session)
        assertEquals(2,calls)
        assertEquals(1,summaries)
        noBrowser()
    }

    @Test fun inlineOverviewCheckCanBeCancelledBeforeAnyBrowserIsRequested() {
        val held = CompletableDeferred<Unit>()
        show(beforeCheck = held,overviewNavigation = true)
        overviewFocus(true)
        press("Use Tailscale SSH")
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(1,calls)
        press(activity.get().getString(R.string.cancel_run))
        held.complete(Unit)
        ui.waitForIdle()
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(1,calls)
        assertEquals(0,summaries)
        noBrowser()
    }

    @Test fun oneOverviewTapStartsOnlyOneVerifiedBrowserFlowAndStillRequiresContinue() {
        val held = CompletableDeferred<Unit>()
        show(beforeCheck = held,overviewNavigation = true)
        overviewFocus(true)
        assertEquals(0,calls)
        press("Use Tailscale SSH")
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(1,calls)
        noBrowser()
        held.complete(Unit)
        ui.waitForIdle()
        ui.onNode(isDialog()).assertExists()
        ui.onNodeWithText("Connect with Tailscale").assertDoesNotExist()
        viewerWindowFocus(true)
        browserOpened()
        assertEquals(1,calls)
        assertNull(route.session)
        activity.pause().stop()
        pending.complete(Unit)
        returned()
        viewerWindowFocus(true)
        assertNull(route.session)
        assertEquals(0,summaries)
        noBrowser()
        press("Continue")
        assertSame(peer,route.session)
        assertEquals(1,calls)
        assertEquals(1,summaries)
    }

    @Test fun retiringVaultAfterAnOverviewTapPreventsItsDelayedChallengeFromOpeningBrowser() {
        val held = CompletableDeferred<Unit>()
        show(beforeCheck = held,overviewNavigation = true)
        overviewFocus(true)
        press("Use Tailscale SSH")
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(1,calls)
        overviewFocus(false)
        ui.runOnIdle { assertTrue(VaultLease.owners.beginClose(overviewVault)) }
        held.complete(Unit)
        ui.waitForIdle()
        noBrowser()
        assertNull(route.session)
        assertEquals(0,summaries)
        assertEquals(1,calls)
        ui.runOnIdle { assertTrue(VaultLease.owners.closed(overviewVault)) }
    }

    @Test fun checkedOverviewLaunchesOneBrowserAndLoadsOnlyAfterConfirmation() {
        val check = "Server_check-2026"
        show(check = check)
        start()
        ui.onNodeWithText(check,substring = true).assertDoesNotExist()
        browserOpened(check)
        viewerWindowFocus(false)
        viewerWindowFocus(true)
        ui.waitForIdle()
        noBrowser()
        activity.pause().stop()
        pending.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(route.busy)
        assertNull(route.session)
        assertEquals(0,summaries)
        returned()
        assertNull(route.session)
        assertEquals(0,summaries)
        press("Continue")
        assertSame(peer,route.session)
        assertEquals(1,calls)
        assertEquals(1,summaries)
        activity.pause().stop()
        assertTrue(retired)
        assertTrue(peer.uniffiIsDestroyed)
        assertNull(route.session)
        returned()
    }

    @Test fun expiredBrowserAttemptStopsOnReturnBeforeTheTimeoutRuns() {
        show()
        start()
        browserOpened()
        activity.pause().stop()
        assertTrue(route.busy)
        val uptime = SystemClock.uptimeMillis()
        // Advance the ticket clock, not Android's uptime-based delayed callbacks.
        ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(TAILSCALE_WAIT_MS))
        assertEquals(uptime,SystemClock.uptimeMillis())

        returned()
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(0,summaries)
        ui.onNodeWithText(activity.get().getString(R.string.tail_expired)).assertIsDisplayed()
        press("Try again")
        assertEquals(1,calls)
        viewerWindowFocus(true)
        press("Connect with Tailscale")
        assertEquals(2,calls)
        press("Cancel")
    }

    @Test fun deadlineWithoutAnApprovalRequestDoesNotSayTheBrowserCheckExpired() {
        show(check = null)
        start()
        noBrowser()
        val uptime = SystemClock.uptimeMillis()
        ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(TAILSCALE_WAIT_MS))
        assertEquals(uptime,SystemClock.uptimeMillis())

        // No Stop: this is the same attempt returning from a pause, not a browser handoff.
        activity.pause().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()

        val context = activity.get()
        ui.onNode(hasText(context.getString(R.string.tail_no_approval)) and hasAnyAncestor(isDialog()))
            .performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(context.getString(R.string.tail_expired)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.tail_open)).assertDoesNotExist()
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(1,calls)
        assertEquals(0,summaries)
        noBrowser()
    }

    @Test fun explicitAppSetupDoesNotConnectOrAuthorize() {
        show()
        press("Use Tailscale SSH")
        press("Open Tailscale app")
        val intent = checkNotNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(Intent.ACTION_MAIN,intent.action)
        assertEquals("com.tailscale.ipn",intent.component?.packageName)
        assertNull(intent.data)
        assertEquals(0,calls)
    }

    @Test fun lockOnExitDoesNotParkEvenAnExplicitBrowserRequest() {
        val settings = activity.get().getSharedPreferences("tailscale-lock-fixture",0)
        assertTrue(settings.edit().putBoolean("protection",true).commit())
        prefs = LauncherPreferences(settings)
        show()
        press("Use Tailscale SSH")
        ui.onNodeWithText(activity.get().getString(R.string.tail_lock)).performScrollTo().assertIsDisplayed()
        viewerWindowFocus(true)
        press("Connect with Tailscale")
        noBrowser()
        press("Open Tailscale login")
        browserOpened()
        activity.pause().stop()
        pending.complete(Unit)
        returned()
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(0,summaries)
        ui.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test fun coveredRouteDiscardsAnApprovedButUnconfirmedSession() {
        show()
        start()
        browserOpened()
        pending.complete(Unit)
        ui.onNodeWithText("Continue").assertExists()
        ui.runOnIdle { covered = true }
        ui.waitForIdle()
        assertTrue(retired)
        assertTrue(peer.uniffiIsDestroyed)
        assertNull(route.session)
        assertEquals(0,summaries)
    }

    @Test fun unexpectedBannerNeverOpensAnything() {
        show(check = "0123456789ab?next=1")
        start()
        ui.onNodeWithText(activity.get().getString(R.string.tail_invalid)).assertIsDisplayed()
        ui.onNodeWithText("Open Tailscale login").assertDoesNotExist()
        assertNull(route.session)
        noBrowser()
    }

    @Test fun acceptedPolicyDoesNotInventAnExtraCheck() {
        show(check = null)
        start()
        pending.complete(Unit)
        ui.waitForIdle()
        assertSame(peer,route.session)
        assertEquals(1,calls)
        assertEquals(1,summaries)
        ui.onNodeWithText(activity.get().getString(R.string.tail_continue)).assertDoesNotExist()
        noBrowser()
    }

    @Test fun plainSshActionDoesNotRequestTailscaleOrOpenABrowser() {
        show()
        press("Set up SSH key")
        assertEquals(Page.Ssh,nextPage)
        assertEquals(0,calls)
        noBrowser()
    }

    @Test fun challengeCannotDispatchBehindTheActualDialogWindow() {
        val gate = CompletableDeferred<Unit>()
        show(beforeCheck = gate)
        start()
        viewerWindowFocus(false)
        gate.complete(Unit)
        ui.onNodeWithText("Open Tailscale login").assertIsNotEnabled()
        noBrowser()
        viewerWindowFocus(true)
        ui.waitForIdle()
        browserOpened()
        press("Cancel")
        assertFalse(route.busy)
        assertNull(route.session)
        assertEquals(1,calls)
    }

    @Test fun staleUnfocusedChallengeDoesNotOpenAfterRouteIsCovered() {
        val gate = CompletableDeferred<Unit>()
        show(beforeCheck = gate)
        start()
        viewerWindowFocus(false)
        gate.complete(Unit)
        ui.onNodeWithText("Open Tailscale login").assertIsNotEnabled()
        ui.runOnIdle { covered = true }
        ui.waitForIdle()
        assertFalse(route.busy)
        assertNull(route.session)
        noBrowser()
    }

    @Test fun failedAutoLaunchKeepsOneManualOpportunityOnTheSameAttempt() {
        var launches = 0
        show(startBrowser = { intent ->
            launches++
            if (launches == 1) throw ActivityNotFoundException()
            activity.get().startActivity(intent)
        })
        start()
        assertEquals(1,launches)
        ui.onNodeWithText(activity.get().getString(R.string.tail_no_browser)).performScrollTo().assertIsDisplayed()
        noBrowser()
        viewerWindowFocus(false)
        viewerWindowFocus(true)
        ui.waitForIdle()
        assertEquals(1,launches)
        assertTrue(route.busy)
        assertEquals(1,calls)
        press("Open Tailscale login")
        browserOpened()
        assertEquals(2,launches)
        assertEquals(1,calls)
        ui.onNodeWithText("Open Tailscale login").assertDoesNotExist()
        press("Cancel")
        assertFalse(route.busy)
        assertNull(route.session)
    }

    @Test fun pickerReconnectRemainsExplicitlyManualWithoutAppLock() {
        show(check = null)
        start()
        pending.complete(Unit)
        ui.waitForIdle()
        assertSame(peer,route.session)
        activity.pause().stop()
        returned()
        assertNull(route.session)
        ui.runOnIdle { picker = true }
        start(called = 1)
        noBrowser()
        press("Open Tailscale login")
        browserOpened()
        press("Cancel")
        assertEquals(2,calls)
        assertNull(route.session)
    }

    @Test fun missingPinBlocksTailscale() {
        show(info.copy(fingerprint = ""))
        ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
    }

    @Test fun alternatePortDoesNotAdvertiseTailscale() {
        show(info.copy(port = 2222))
        ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
    }
}
