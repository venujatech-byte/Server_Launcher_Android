package dev.serverlauncher.ui.screens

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
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.Challenge
import dev.serverlauncher.data.DeviceAccess
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.TAILSCALE_WAIT_MS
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
    private val prefs = LauncherPreferences(null)
    private val cfg = HostConfig("fixture","Demo","host.test",22u,"demo","",true,false,30u,false)
    private val info = Remote(cfg.address,22,cfg.user,"","","",false,"","SHA256:" + "A".repeat(43))
    private val pending = CompletableDeferred<Unit>()
    private val challenge = Challenge(SystemClock::elapsedRealtime)
    private val device = DeviceAccess(challenge) { require(challenge.begin(it)) }
    private val destination = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private var covered by mutableStateOf(false)
    private var calls = 0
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
    @After fun close() { activity.pause().stop().destroy() }

    private fun show(target: Remote = info, check: String? = "0123456789ab",
                     protected: Boolean = false, password: Boolean = false) {
        val profile = cfg.copy(port = target.port.toUShort(),unlock = protected,passwordAuth = password)
        if (protected) destination.lifecycle.currentState = Lifecycle.State.RESUMED
        val host = Host(profile.id,profile.name,"Linux","",false,target,profile)
        activity.get().setContent { LauncherTheme {
            route = checkNotNull(rememberConnection(host))
            val a = Actions(go = {},back = {},panel = {},review = {},workspace = profile.id,
                save = {},delete = {},unlock = device.request,trust = { _,_,_ -> },
                preview = false,identity = { error("Unexpected import") },connection = route,covered = covered,
                recent = emptyList(),record = {},integration = null,servers = emptyList(),
                saveServer = { _,_,_ -> },openServer = {},preferences = prefs,lock = {},canRestore = false,restored = {})
            val page = if (protected) destination else LocalLifecycleOwner.current
            CompositionLocalProvider(LocalLifecycleOwner provides page,LocalAccess provides device) {
                Overview(a,host,target) { config, pin, login ->
                    assertEquals(profile,config)
                    assertEquals(info.fingerprint,pin)
                    calls++
                    if (check != null) login.requireLogin(check)
                    pending.await()
                    peer
                }
            }
        } }
        ui.waitForIdle()
        assertNull(route.host.identity)
    }

    private fun press(label: String) {
        ui.onNode(hasClickAction() and hasText(label)).performClick()
        ui.waitForIdle()
    }

    private fun start() {
        press("Use Tailscale SSH")
        assertEquals(0,calls)
        press("Connect with Tailscale")
        assertEquals(1,calls)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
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
        press("Open Tailscale login") // Simulate split screen: no stop for the browser.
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
        assertNull(shadowOf(activity.get()).nextStartedActivity)
    }

    @Test fun pinnedHostWithoutKeyOrPasswordOnlyLaunchesAfterTapAndLoadsAfterConfirmation() {
        show()
        start()
        ui.onNodeWithText("0123456789ab",substring = true).assertDoesNotExist()
        press("Open Tailscale login")
        val intent = checkNotNull(shadowOf(activity.get()).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://login.tailscale.com/a/0123456789ab",intent.dataString)
        assertNull(intent.extras)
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
        press("Open Tailscale login")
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
        press("Back")
        press("Use Tailscale SSH")
        assertEquals(1,calls)
        press("Connect with Tailscale")
        assertEquals(2,calls)
        press("Cancel")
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
        prefs.vaultPassword = true
        show()
        start()
        press("Open Tailscale login")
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
        press("Open Tailscale login")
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
    }

    @Test fun acceptedPolicyDoesNotInventAnExtraCheck() {
        show(check = null)
        start()
        pending.complete(Unit)
        ui.waitForIdle()
        assertSame(peer,route.session)
        assertEquals(1,summaries)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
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
