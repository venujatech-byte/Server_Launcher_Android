package dev.serverlauncher

import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.screens.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Debug fixtures only. No real launch, native calls, permissions, network or Termux process. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w412dp-h892dp-port-mdpi")
class LauncherUiRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private val host get() = owner.get()
    private val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }

    @Before fun setup() {
        owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        host.enableEdgeToEdge()
    }

    @After fun close() {
        if (::owner.isInitialized) owner.pause().stop().destroy()
    }

    private fun button(label: String) = ui.onNode(hasText(label) and visible and hasClickAction())
    private fun press(label: String) {
        button(label).assertIsEnabled().performClick()
        ui.waitForIdle()
    }
    private fun expect(label: String) {
        ui.onAllNodes(hasText(label) and visible).onFirst().assertIsDisplayed()
    }

    @Test fun dashboardToProjectsRejectsAnEmptyDraft() {
        host.setContent { Fixtures() }
        expect("Atlas")
        press("Servers")
        press("Add server")
        press("Save server")
        expect("Check project settings")
        press("Cancel")
        expect("Add server")
    }

    @Test fun portDetailAndServiceNavigation() {
        host.setContent { Fixtures(Page.More) }
        press("Ports")
        press("Storefront")
        expect("Port 5173")
        ui.onNode(hasContentDescription("Back") and visible).performClick()
        expect("Listening ports")
        press("More")
        press("Services")
        expect("System services")
        press("More")
        press("Activity logs")
        expect("Activity logs")
    }

    @Test fun sensitiveRoutesReachTheirRealContent() {
        var page by mutableStateOf(Page.Security)
        host.setContent { key(page) { Fixtures(page) } }
        listOf(Page.Security to "App lock", Page.Files to "Transfers", Page.Apps to "Apps",
            Page.Http to "HTTP requests", Page.Desktop to "Remote desktop",
            Page.Console to "Commands", Page.Settings to "Appearance").forEach { (route, expected) ->
            ui.runOnIdle { page = route }
            expect(expected)
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
    fun compactLightWithLargeTextKeepsPrimaryActionsReachable() {
        val prefs = LauncherPreferences(null).apply { appearance(Appearance(theme = 1, size = 2)) }
        host.setContent { Shell(emptyList(), linked = false, preferences = prefs) }
        press("Servers")
        press("Add server")
        button("Save server").assertIsDisplayed()
        press("Cancel")
        press("More")
        expect("Services")
    }

    @Test @Config(qualifiers = "en-rUS-w940dp-h500dp-land-mdpi")
    fun landscapeShowsBothColumnsAndClosesTheDrawer() {
        host.setContent { Fixtures() }
        expect("Storefront")
        expect("Server Launcher")
        ui.onNode(hasContentDescription("Workspaces") and visible).performClick()
        expect("Choose where actions run")
        ui.onNode(hasContentDescription("Back") and visible).performClick()
        expect("Server Launcher")
        press("Servers")
        expect("Add server")
    }

    @Test fun doubleSubmissionRunsOnlyOnce() = checkReview(interrupted = false)
    @Test fun returningFromBackgroundRequiresFreshReview() = checkReview(interrupted = true)

    private fun checkReview(interrupted: Boolean) {
        var released = 0
        var invoked = 0
        var completed by mutableStateOf<ExecutionOutput?>(null)
        val ready = CountDownLatch(1)
        val request = WorkRequest("fixture", ActivityKind.Command, R.string.project_warning, { true }) {
            PreparedWork("Synthetic preview", { released++ }) {
                invoked++
                ExecutionOutput("Synthetic success", exitCode = 0L)
            }.also { ready.countDown() }
        }
        val actions = Actions(
            go = {}, back = {}, panel = {}, review = {}, workspace = request.workspace,
            save = { error("Unexpected save") }, delete = { error("Unexpected delete") },
            unlock = {}, trust = { _, _, _ -> error("Unexpected trust") }, preview = false,
            identity = {}, connection = null, covered = false, recent = emptyList(),
            record = {}, integration = null, servers = emptyList(),
            saveServer = { _, _, _ -> error("Unexpected save") }, openServer = {},
            preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
        )
        host.setContent {
            LauncherTheme {
                val result = completed
                if (result == null) WorkReview(actions, "Test", request) { completed = it }
                else ExecutionResult("Test", result) {}
            }
        }
        ui.waitForIdle()
        check(ready.await(3, TimeUnit.SECONDS))
        ui.waitUntil(3_000) { ui.onAllNodes(hasText("Synthetic preview")).fetchSemanticsNodes().isNotEmpty() }
        val run = button("Run once").assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        check(invoked == 0)
        if (interrupted) {
            owner.pause().resume()
            expect("Run not available")
            // Even a queued pre-pause callback must not submit the now-stale action.
            ui.runOnIdle { run() }
            check(invoked == 0 && released == 1)
        } else {
            ui.runOnIdle { run(); run() }
            expect("Synthetic success")
            check(invoked == 1 && released == 1)
        }
    }
}
