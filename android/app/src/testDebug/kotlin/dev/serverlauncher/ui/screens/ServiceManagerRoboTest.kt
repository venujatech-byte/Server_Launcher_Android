package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServiceManagerRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun checkNeedsExplicitTapForEachScopeAndFocusWindow() {
        val host = HostConfig("manager", "Test host", "host.invalid", 22u, "demo", "", true, false, 30u, true)
        val info = Remote(host.address, 22, host.user, "", "", "", true, "", "SHA256:" + "A".repeat(43))
        val connection = Connection(Host(host.id, host.name, "", "", false, info, host))
        val calls = mutableListOf<Boolean>()
        var cancelled = 0
        val peer = object : Session(NoHandle) {
            override fun connected() = !uniffiIsDestroyed
            override fun retire() {}
            override suspend fun summary() = Summary(null, null, null, null, 0uL)
            override suspend fun units(user: Boolean): List<ServiceRow> = emptyList()
            override suspend fun systemdReadiness(user: Boolean): ManagerReadiness {
                calls += user
                if (calls.size == 1) {
                    try { awaitCancellation() } finally { cancelled++ }
                }
                return ManagerReadiness.DEGRADED
            }
        }
        runBlocking { connection.load(refresh = true) { _, _ -> peer } }
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        fun focus(focused: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        try {
            val actions = Actions(go = {}, back = {}, panel = {}, review = {}, workspace = host.id,
                save = {}, delete = {}, unlock = {}, trust = { _, _, _ -> }, preview = false, identity = {},
                connection = connection, covered = false, recent = emptyList(), record = {}, integration = null,
                servers = emptyList(), saveServer = { _, _, _ -> }, openServer = {}, preferences = LauncherPreferences(null),
                lock = {}, canRestore = false, restored = {})
            activity.setContent { LauncherTheme { Services(actions, host.name) } }
            focus(true)
            ui.onNodeWithText("Check manager").assertIsDisplayed()
            assertEquals(emptyList<Boolean>(), calls)
            ui.onNodeWithText("Check manager").performClick()
            ui.waitForIdle()
            assertEquals(listOf(false), calls)
            focus(false)
            assertEquals(1, cancelled)
            focus(true)
            assertEquals(listOf(false), calls)
            ui.onNodeWithText("User").performClick()
            ui.onNodeWithText("Check manager").performClick()
            ui.onNodeWithText("The selected systemd manager reports degraded. Check failed services.").assertIsDisplayed()
            assertEquals(listOf(false, true), calls)
            ui.onNodeWithText("System").performClick()
            ui.onNodeWithText("The selected systemd manager reports degraded. Check failed services.").assertDoesNotExist()
            assertEquals(listOf(false, true), calls)
        } finally {
            controller.pause().stop().destroy()
            connection.close()
        }
    }
}
