package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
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

    @Test fun overviewOnlyReadsLoadedServicesForTheSelectedScope() {
        val host = HostConfig("manager", "Test host", "host.invalid", 22u, "demo", "", true, false, 30u, true)
        val info = Remote(host.address, 22, host.user, "", "", "", true, "", "SHA256:" + "A".repeat(43))
        val connection = Connection(Host(host.id, host.name, "", "", false, info, host))
        val calls = CopyOnWriteArrayList<Boolean>()
        val installed = AtomicInteger()
        val checks = AtomicInteger()
        val peer = object : Session(NoHandle) {
            override fun connected() = !uniffiIsDestroyed
            override fun retire() {}
            override suspend fun summary() = Summary(null,null,null,null,0uL)
            override suspend fun units(user: Boolean): List<ServiceRow> {
                calls += user
                val id = if (user) "user-fixture.service" else "system-fixture.service"
                return listOf(ServiceRow(id,"loaded","active","running","Fixture worker"))
            }
            override suspend fun installedUnits(user: Boolean): List<InstalledUnit> {
                installed.incrementAndGet()
                return emptyList()
            }
            override suspend fun systemdReadiness(user: Boolean): ManagerReadiness {
                checks.incrementAndGet()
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
            fun noOtherViews() {
                for (label in listOf(R.string.service_runtime,R.string.service_installed,
                    R.string.service_manager_check,R.string.service_manager_degraded)) {
                    ui.onNodeWithText(activity.getString(label)).assertDoesNotExist()
                }
            }
            ui.waitUntil(5_000) { ui.onNodeWithText("system-fixture.service").isDisplayed() }
            noOtherViews()
            assertEquals(listOf(false),calls.toList())
            ui.onNodeWithText(activity.getString(R.string.service_user)).performClick()
            ui.waitUntil(5_000) { ui.onNodeWithText("user-fixture.service").isDisplayed() }
            ui.onNodeWithText("system-fixture.service").assertDoesNotExist()
            noOtherViews()
            assertEquals(listOf(false,true),calls.toList())
            ui.onNodeWithContentDescription(activity.getString(R.string.refresh)).performClick()
            ui.waitUntil(5_000) { calls.size == 3 }
            ui.waitUntil(5_000) { ui.onNodeWithText("user-fixture.service").isDisplayed() }
            assertEquals(listOf(false,true,true),calls.toList())
            assertEquals(0,installed.get())
            assertEquals(0,checks.get())
            noOtherViews()
        } finally {
            controller.pause().stop().destroy()
            connection.close()
        }
    }
}
