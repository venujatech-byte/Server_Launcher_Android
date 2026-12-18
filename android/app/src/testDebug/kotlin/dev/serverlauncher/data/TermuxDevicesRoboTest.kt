package dev.serverlauncher.data

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
import dev.serverlauncher.ui.screens.TermuxDenialNotice
import java.io.Closeable
import org.junit.Assert.*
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
import uniffi.server_launcher_core.Workspaces

/** Real post-vault navigation with simulated Termux; no device or service is installed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
internal class TermuxDevicesRoboTest : TermuxFixture() {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun verifiedLinkReturnsToTheSameConnectedTab() = withConnected {
        link()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun showsOnlyThisReviewedBridgeRefusalAndRetiresItOnFocusOrNavigation() = withConnected {
        val optOut = activity.getString(R.string.device_termux_opt_out)
        link()

        beginRead()
        val unrelated = "allow-external-apps: PRIVATE"
        respond(data("", 1).apply {
            putString("stderr", unrelated)
            putString("stderr_original_length", unrelated.length.toString())
        })
        settle()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        ui.onNodeWithText("PRIVATE", substring = true).assertDoesNotExist()
        assertTrue(storage.contains("linkedInstall"))

        beginRead()
        respond(refusal().apply { putString("errmsg", "Error: $policy\nPRIVATE") })
        settle()
        ui.onNodeWithText(optOut).assertIsDisplayed()
        ui.onNodeWithText("PRIVATE", substring = true).assertDoesNotExist()
        assertFalse(storage.contains("linkedInstall"))
        assertEquals(3, fake.starts)
        link()
        ui.onNodeWithText(optOut).assertDoesNotExist()

        beginRead()
        focus(false)
        focus(true)
        respond(refusal())
        settle()
        ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        assertFalse(storage.contains("linkedInstall"))
        assertEquals(5, fake.starts)
        link()

        beginRead()
        openHome()
        ui.onNode(hasText(activity.getString(R.string.devices)) and hasClickAction()).assertIsDisplayed()
        deliver(refusal()) // Retired review: the late reply must not change this route.
        openConnected()
        ui.onNodeWithText("Review connected devices").assertIsDisplayed()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        assertTrue(storage.contains("linkedInstall"))
        assertEquals(7, fake.starts)
    }

    @Test fun clearingOldRelinkHelpDoesNotRetireTheCurrentReview() {
        val notice = TermuxDenialNotice { true }
        val current = notice.capture()
        notice.clearRefusal()
        current()
        assertTrue(notice.shown)
        notice.clearRefusal()
        assertFalse(notice.shown)
        current() // A consumed refusal cannot reopen after relinking.
        assertFalse(notice.shown)
    }

    @Test fun consoleShowsOnlyItsOwnReviewedExternalAppsDenial() = withConnected {
        val optOut = activity.getString(R.string.device_termux_opt_out)
        val privateDetail = "PRIVATE_TERMUX_DETAIL"
        link()
        openConsole()

        beginConsoleRun()
        respond(refusal().apply { putString("errmsg", "Unrelated path contains allow-external-apps: $privateDetail") })
        settle()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        ui.onNodeWithText(privateDetail, substring = true).assertDoesNotExist()
        assertTrue(storage.contains("linkedInstall"))

        openHome()
        openConsole()
        beginConsoleRun()
        respond(refusal().apply { putString("errmsg", "Error: $policy\n$privateDetail") })
        settle()
        ui.onNodeWithText(optOut).assertIsDisplayed()
        ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
        ui.onNodeWithText(privateDetail, substring = true).assertDoesNotExist()
        assertTrue(fake.granted)
        assertFalse(storage.contains("linkedInstall"))
        assertEquals(3, fake.starts)

        openHome()
        openConnected()
        link()
        openConsole()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        beginConsoleRun()
        val retired = fake.sent.lastIndex
        openHome()
        openConsole()
        beginConsoleRun()
        deliver(refusal(), retired)
        settle()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        assertTrue(storage.contains("linkedInstall"))
        respond(data("fixture\n"))
        settle()
        ui.onNodeWithText(optOut).assertDoesNotExist()
        assertEquals(6, fake.starts)
    }

    @Test fun consoleShowsOnlyFixedUnknownIfTermuxPermissionChangesAfterRunOnce() = commandPermissionDrift(false)

    @Test fun commandPermissionDriftCannotPublishEvenUnknownAfterPauseAndResume() = commandPermissionDrift(true)

    private fun commandPermissionDrift(paused: Boolean) = withConnected {
        link()
        openConsole()
        beginConsoleRun()
        val before = fake.starts
        val rawOut = "PRIVATE_DRIFT_STDOUT"
        val rawErr = "PRIVATE_DRIFT_STDERR"
        if (paused) pauseAndResume()
        ui.runOnIdle { fake.granted = false }
        respond(data(rawOut,0).apply {
            putString("stderr",rawErr)
            putString("stderr_original_length",rawErr.length.toString())
        })
        settle()
        assertFalse(storage.contains("linkedInstall"))
        val explanation = activity.getString(R.string.execution_unknown_detail)
        if (paused) {
            ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
            ui.onNodeWithText(explanation).assertDoesNotExist()
        } else {
            ui.onNodeWithText(activity.getString(R.string.execution_output)).assertIsDisplayed()
            ui.onNodeWithText(explanation).assertIsDisplayed()
            ui.onNodeWithText(activity.getString(R.string.execution_exit,0)).assertDoesNotExist()
        }
        ui.onNodeWithText(rawOut,substring = true).assertDoesNotExist()
        ui.onNodeWithText(rawErr,substring = true).assertDoesNotExist()
        ui.onNodeWithText(activity.getString(R.string.device_termux_opt_out)).assertDoesNotExist()
        assertEquals(before,fake.starts)
        openHome()
        openConsole()
        ui.onNodeWithText(explanation).assertDoesNotExist()
        assertEquals(before,fake.starts)
    }

    @Test fun localConsoleNeedsFreshConfirmationAfterWindowFocusLossWithoutPause() = withConnected {
        link()
        openConsole()
        val before = fake.starts
        val run = reviewConsoleRun()
        val stale = checkNotNull(run.fetchSemanticsNode().config[SemanticsActions.OnClick].action)

        focus(false)
        ui.runOnIdle {
            assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
            assertFalse(activity.window.decorView.hasWindowFocus())
            stale()
        }
        run.assertIsNotEnabled()
        ui.onNodeWithText(activity.getString(R.string.execution_expired)).assertExists()
        assertEquals(before, fake.starts)

        focus(true)
        ui.runOnIdle {
            assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
            assertTrue(activity.window.decorView.hasWindowFocus())
            stale()
        }
        run.assertIsNotEnabled()
        assertEquals(before, fake.starts)

        ui.onNode(hasText(activity.getString(R.string.cancel_run)) and hasClickAction()).performClick()
        settle()
        beginConsoleRun()
        focus(false)
        respond(data("focused fixture output"))
        focus(true)
        ui.onNodeWithText("focused fixture output").assertIsDisplayed()
        assertEquals(before + 1, fake.starts)
    }

    private fun withConnected(block: Scene.() -> Unit) = withHostCore {
        integration.disconnect()
        integration.retire()
        Scene().use {
            it.open()
            it.openConnected()
            assertEquals(0, fake.starts)
            it.block()
        }
    }

    private inner class Scene : Closeable {
        private val vault = VaultLease.owners
        private val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        private val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val label = activity.getString(R.string.link_termux)
        val storage get() = fake.getSharedPreferences("integration", 0)

        fun open() {
            activity.enableEdgeToEdge()
            fake = CapturingTermuxContext(activity)
            install()
            val phone = Workspaces(hosts = emptyList(), active = "phone", recent = emptyList(),
                servers = emptyList(), identities = emptyMap(), pins = emptyMap())
            activity.setContent {
                CompositionLocalProvider(LocalContext provides fake) {
                    Shell(emptyList(), linked = false, initial = phone, preferences = LauncherPreferences(null))
                }
            }
            settle()
            focus(true)
        }
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        fun focus(value: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
            settle()
        }
        fun pauseAndResume() {
            owner.pause()
            assertEquals(Lifecycle.State.STARTED,activity.lifecycle.currentState)
            settle()
            owner.resume().visible()
            assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
            focus(true)
        }
        fun openHome() {
            val home = activity.resources.getStringArray(R.array.nav).first()
            ui.onNode(hasText(home) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
            settle()
        }
        fun openConsole() {
            val console = activity.getString(R.string.console_title)
            ui.onNode(hasText(console) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
            focus(true)
        }
        fun reviewConsoleRun(): SemanticsNodeInteraction {
            val command = activity.getString(R.string.command)
            ui.onNode(hasContentDescription(command) and hasSetTextAction())
                .performScrollTo().performTextReplacement("printf fixture")
            val review = activity.getString(R.string.review_command)
            ui.onNode(hasText(review) and hasClickAction()).performClick()
            settle()
            val run = ui.onNode(hasText(activity.getString(R.string.once)) and hasClickAction())
            ui.waitUntil(5_000) { runCatching { run.assertIsEnabled() }.isSuccess }
            return run.assertIsEnabled()
        }
        fun beginConsoleRun() {
            val before = fake.starts
            reviewConsoleRun().performClick()
            settle()
            assertEquals(before + 1, fake.starts)
            val sent = fake.sent.last()
            assertEquals(TERMUX_BIN + "sh", sent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertEquals("printf fixture", sent.getStringExtra("com.termux.RUN_COMMAND_STDIN"))
            assertTrue(sent.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false))
        }
        fun openConnected() {
            ui.onNode(hasText(activity.getString(R.string.devices)) and hasClickAction()).performClick()
            settle()
            ui.onNodeWithText("Connected").performClick()
            settle()
        }
        fun link() {
            val before = fake.starts
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            settle()
            ui.onNodeWithText(activity.getString(R.string.check_access)).assertIsDisplayed().performClick()
            settle()
            assertEquals(before + 1, fake.starts)
            assertEquals(TERMUX_BIN + "echo", fake.sent.last().getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertFalse(storage.contains("linkedInstall"))
            respond(data("launcher-ok\n"))
            settle()
            ui.onNodeWithText("Review connected devices").assertIsDisplayed()
            ui.onNodeWithText(activity.getString(R.string.runtime_title)).assertDoesNotExist()
            assertTrue(storage.contains("linkedInstall"))
            assertEquals(before + 1, fake.starts)
        }
        fun beginRead() {
            val before = fake.starts
            ui.onNodeWithText("Review connected devices").performClick()
            settle()
            val run = ui.onNodeWithText(activity.getString(R.string.once))
            ui.waitUntil(5_000) { runCatching { run.assertIsEnabled() }.isSuccess }
            run.performClick()
            settle()
            assertEquals(before + 1, fake.starts)
            val sent = fake.sent.last()
            assertEquals(TERMUX_BIN + "env", sent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertEquals(listOf(TERMUX_BIN + "adb", "devices", "-l"),
                sent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")!!.toList().takeLast(3))
        }
        override fun close() {
            owner.pause().stop().destroy()
            if (vault.current(ticket)) check(vault.beginClose(ticket))
            if (vault.state.value.phase == VaultOwners.Phase.Closing) check(vault.closed(ticket))
        }
    }
}
