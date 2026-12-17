package dev.serverlauncher.data

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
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
        fun openConnected() {
            ui.onNodeWithText(activity.getString(R.string.more)).performClick()
            settle()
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
        override fun close() { owner.pause().stop().destroy() }
    }
}
