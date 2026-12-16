package dev.serverlauncher.ui.screens

import android.app.Application
import android.content.Intent
import android.content.ServiceConnection
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.IsolatedShellService
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.*
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the real manifest but never bind a shell, even if a queued confirmation regresses. */
class NoShellApplication : Application() {
    var attempts = 0
    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        if (service.component?.className != IsolatedShellService::class.java.name)
            return super.bindService(service, conn, flags)
        attempts++
        return false
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h570dp-port-mdpi", application = NoShellApplication::class)
class BasicShellUiRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private val route = mutableStateOf(actions())

    private fun actions(id: String = "phone", covered: Boolean = false, preview: Boolean = false) = Actions(
        go = {}, back = {}, panel = {}, review = {}, workspace = id,
        save = {}, delete = {}, unlock = {}, trust = { _, _, _ -> }, preview = preview, identity = {},
        connection = null, covered = covered, recent = emptyList(), record = {}, integration = null,
        servers = emptyList(), saveServer = { _, _, _ -> }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
    )

    @Before fun setup() {
        owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        owner.get().setContent { LauncherTheme { Phone(route.value, linked = false, runtime = false) } }
    }

    @After fun close() {
        if (::owner.isInitialized) {
            val app = owner.get().application as NoShellApplication
            owner.pause().stop().destroy()
            assertEquals("A canceled or hidden review must not bind", 0, app.attempts)
        }
    }

    private fun openReview(): () -> Boolean {
        ui.onNode(hasText("Android shell") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Review").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Android command").performTextInput("id")
        ui.onNodeWithText("Review").assertIsEnabled().performClick()
        ui.onNodeWithText("Run on this phone?").assertIsDisplayed()
        return ui.onNodeWithText("Run once").assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
    }

    @Test fun reviewCanBeCanceledWithoutDispatch() {
        val queued = openReview()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle { queued() }
        ui.onNodeWithText("Run once").assertDoesNotExist()
        ui.onNodeWithContentDescription("Android command").assertIsDisplayed()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("Android command").assertDoesNotExist()
    }

    @Test fun pauseDismissesTheDraftAndInvalidatesQueuedApproval() {
        val queued = openReview()
        owner.pause().resume()
        ui.runOnIdle { queued() }
        ui.onNodeWithText("Run once").assertDoesNotExist()
        ui.onNodeWithContentDescription("Android command").assertDoesNotExist()
    }

    @Test fun coveredPreviewAndOtherWorkspacesCannotRunPhoneCommands() {
        val queued = openReview()
        for (target in listOf(actions(covered = true), actions(preview = true), actions("termux"), actions("remote"))) {
            ui.runOnIdle { route.value = target }
            ui.onNodeWithText("Android shell").assertDoesNotExist()
            ui.onNodeWithText("Run once").assertDoesNotExist()
            ui.runOnIdle { queued() }
        }
    }
}
