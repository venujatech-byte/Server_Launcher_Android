package dev.serverlauncher.ui.screens

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.HttpDraft
import dev.serverlauncher.data.HttpTemplate
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** No actual SSH, Termux, ADB or package managers are present or contacted. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
class RuntimeWorkspaceRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private var panel = false
    private var destination: Page? = null

    @Before fun setup() { owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible() }
    @After fun close() { if (::owner.isInitialized) owner.pause().stop().destroy() }

    private fun actions(id: String) = Actions(
        go = { destination = it }, back = {}, panel = { panel = true }, review = {}, workspace = id,
        save = { error("Unexpected save") }, delete = { error("Unexpected delete") },
        unlock = {}, trust = { _, _, _ -> error("Unexpected trust") }, preview = false,
        identity = {}, connection = null, covered = false, recent = emptyList(),
        record = {}, integration = null, servers = emptyList(),
        saveServer = { _, _, _ -> error("Unexpected save") }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
    )

    @Test fun phoneToolsFromRemoteWorkspaceRequireExplicitSwitch() {
        val a = actions("remote")
        owner.get().setContent { LauncherTheme { Phone(a, false, false) } }
        ui.onNodeWithText("Choose This phone to use its tools").performClick()
        ui.runOnIdle { assertTrue(panel); assertNull(destination) }
    }

    @Test fun disconnectedHostCannotRunLocalPackageAction() {
        val a = actions("remote")
        owner.get().setContent { LauncherTheme { Applications(a, "Remote") } }
        ui.onNodeWithText("Choose a local runtime").assertDoesNotExist()
        ui.onNodeWithText("Connect a verified SSH host").performClick()
        ui.runOnIdle { assertEquals(Page.Overview, destination) }
    }

    @Test fun localAppsOpenSetupInsteadOfUnrelatedHost() {
        val a = actions("phone")
        owner.get().setContent { LauncherTheme { Applications(a, "This phone") } }
        ui.onNodeWithText("Connect a verified SSH host").assertDoesNotExist()
        ui.onNodeWithText("Choose a local runtime").performClick()
        ui.runOnIdle { assertEquals(Page.Setup, destination) }
    }

    @Test fun largeRouteBookComposesOnlyVisibleRowsAndSelectsTheFilteredDraft() {
        val a = actions("phone")
        val book = List(100) { HttpTemplate("Service $it", "GET", "https://service.example/$it") }
        var chosen: HttpDraft? = null
        owner.get().setContent {
            LauncherTheme {
                ScreenScaffold("HTTP requests", "This phone", {}, scroll = false) {
                    HttpRoutes(a, book, emptyMap(), loaded = true) { chosen = it }
                }
            }
        }
        ui.onNodeWithText("Service 0").assertIsDisplayed()
        ui.onNodeWithText("Service 99").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(100)
        ui.onNodeWithText("Service 99").assertIsDisplayed()
        ui.onNodeWithContentDescription("Search saved requests").assertIsDisplayed().performTextInput("/12")
        ui.onNodeWithText("Service 12").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(book[12].address, chosen?.address) }
    }

    @Test fun savedHttpRowsGroupRealStatusAndFilterByMethod() {
        val a = actions("phone")
        val checked = HttpTemplate("API health", "GET", "https://service.example/health")
        val draft = HttpTemplate("New order", "POST", "https://service.example/orders")
        var chosen: HttpDraft? = null
        owner.get().setContent {
            LauncherTheme {
                ScreenScaffold("HTTP requests", "This phone", {}, scroll = false) {
                    HttpRoutes(a, listOf(checked, draft), mapOf(checked to HttpStatus(204, 37)), loaded = true) {
                        chosen = it
                    }
                }
            }
        }
        val checkedRow = hasText(checked.name) and hasClickAction()
        ui.onNode(checkedRow and hasText("204")).assertIsDisplayed()
        ui.onNode(hasText(draft.name) and hasClickAction() and hasText("No status")).assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("37 ms"))
        ui.onNodeWithText("37 ms").assertIsDisplayed()
        ui.onNodeWithContentDescription("Filter by method: All methods").performClick()
        ui.onNodeWithText("POST").performClick()
        ui.onNodeWithContentDescription("Search saved requests").performTextInput("/orders")
        ui.onNode(checkedRow).assertDoesNotExist()
        ui.onNodeWithText("Latest response in this view").assertDoesNotExist()
        ui.onNodeWithText("37 ms").assertDoesNotExist()
        ui.onNode(hasText(draft.name) and hasClickAction()).performClick()
        ui.runOnIdle { assertEquals(draft.draft(), chosen) }
    }

    @Test fun deviceCheckRequiresATapAndStopsWhenSwitchingTabs() {
        val sensors = shadowOf(owner.get().application.getSystemService(SensorManager::class.java))
        val light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT)
        shadowOf(light).setName("Ambient light")
        sensors.addSensor(light)
        val a = actions("phone")
        owner.get().setContent { LauncherTheme { Devices(a, "This phone") } }
        ui.onNodeWithText("Hardware sensors").performScrollTo().performClick()
        ui.onNodeWithText("Ambient light").assertExists()
        assertTrue(sensors.listeners.isEmpty())
        ui.onNodeWithText("Start 60-second check").performScrollTo().performClick()
        ui.waitForIdle()
        assertTrue(sensors.listeners.isNotEmpty())
        ui.onNodeWithText("Connected").performScrollTo().performClick()
        ui.waitForIdle()
        assertTrue(sensors.listeners.isEmpty())
        ui.onNodeWithText("This phone").performClick()
        ui.onNodeWithText("Stop check").assertDoesNotExist()
        assertTrue(sensors.listeners.isEmpty())
    }

    @Test fun lateDeviceApprovalCannotOutliveTheListItCameFrom() {
        val a = actions("phone")
        var attempts = 0
        val ticket = WorkRequest(a.workspace, ActivityKind.Device, R.string.device_read, { it === a }) {
            PreparedWork("Synthetic device check") { attempts++; ExecutionOutput(exitCode = 0L) }
        }.forInventory(SystemClock.elapsedRealtime())
        assertFalse(ticket.matches(actions("remote")))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(100))
        assertTrue(ticket.matches(a))
        owner.get().setContent { LauncherTheme { WorkReview(a, "This phone", ticket) {} } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Synthetic device check").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Run once").assertIsEnabled()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        ui.onNodeWithText("Run once").performClick()
        ui.runOnIdle { assertFalse(ticket.matches(a)); assertEquals(0, attempts) }
    }

    @Test fun adbOnDisconnectedHostDoesNotFallBackToThePhone() {
        val a = actions("remote")
        owner.get().setContent { LauncherTheme { Devices(a, "Remote") } }
        ui.onNodeWithText("Connected").performClick()
        ui.onNodeWithText("Review connected devices").assertDoesNotExist()
        ui.onNodeWithText("Connect a verified SSH host").performClick()
        ui.runOnIdle { assertEquals(Page.Overview, destination) }
    }
}
