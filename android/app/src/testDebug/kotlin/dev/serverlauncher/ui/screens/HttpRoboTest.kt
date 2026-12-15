package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.HttpReply
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.*
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pure interaction fixtures: no request, clipboard write or external intent is sent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
class HttpRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>

    @Before fun setup() { owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible() }
    @After fun close() { if (::owner.isInitialized) owner.pause().stop().destroy() }

    @Test fun fullSizeReviewAdmitsAtMostOneTap() = review(interrupted = false)
    @Test fun queuedConfirmationExpiresOnPause() = review(interrupted = true)

    private fun review(interrupted: Boolean) {
        var submitted = 0
        val preview = "POST https://service.example/\n" + "\n".repeat(65_536)
        owner.get().setContent {
            LauncherTheme {
                ConfirmOnce("Send from this phone?", preview, "Send once", {}) { submitted++ }
            }
        }
        val send = ui.onNodeWithText("Send once").assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        if (interrupted) owner.pause().resume()
        ui.runOnIdle { send(); send() }
        assertEquals(if (interrupted) 0 else 1, submitted)
    }

    @Test fun replacedOrDismissedReviewCannotSubmitOrCloseAnotherRequest() {
        var target by mutableStateOf("first")
        var dismissed = 0
        var submitted = 0
        owner.get().setContent {
            LauncherTheme {
                ConfirmOnce("Review", target, "Run once", { dismissed++ }) { submitted++ }
            }
        }
        fun tap(label: String) = ui.onNodeWithText(label).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        val stale = tap("Run once")
        ui.runOnIdle { target = "second" }
        ui.onNodeWithText("second").assertIsDisplayed()
        val cancel = tap("Cancel")
        val current = tap("Run once")
        ui.runOnIdle { stale(); cancel(); current() }
        assertEquals(0, submitted)
        assertEquals(1, dismissed)
    }

    @Test fun responseDrawsBoundedScrollablePartsInsteadOfOneTallTextNode() {
        val reply = HttpReply(200, 25, "HTTP/2 200", "ok\n".repeat(21_845), false, false)
        owner.get().setContent {
            LauncherTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    HttpResponse(reply, false)
                }
            }
        }
        ui.onNodeWithText("Response headers").assertIsDisplayed()
        ui.onNodeWithText("Response body").assertIsDisplayed()
        ui.onAllNodesWithText("Copy preview").assertCountEquals(2)
    }
}
