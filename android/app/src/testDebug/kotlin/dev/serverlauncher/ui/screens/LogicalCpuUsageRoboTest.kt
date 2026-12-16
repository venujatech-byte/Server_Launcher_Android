package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.Closeable
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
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
class LogicalCpuUsageRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : Session(NoHandle) {
        @Volatile var samples = 0
        private var pending: Continuation<List<LogicalCpuExecution>>? = null
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Fixture", 0uL, null, null, 1uL)
        override suspend fun panel(panel: RemotePanel, target: String) = emptyList<PanelRow>()
        override suspend fun monitor(source: MonitorSource, target: String) = emptyList<PanelRow>()
        override suspend fun logicalCpuExecution(): List<LogicalCpuExecution> {
            samples++
            // Intentionally non-cooperative: exercise a result which returns after cancellation.
            return suspendCoroutine {
                check(pending == null)
                pending = it
            }
        }

        fun finish(result: Result<List<LogicalCpuExecution>>) {
            val resume = checkNotNull(pending)
            pending = null
            resume.resumeWith(result)
        }

        fun discard() { if (pending != null) finish(Result.success(emptyList())) }
    }

    private inner class Scene : Closeable {
        val owner = VaultLease.owners
        val ticket = owner.claim(owner.state.value).also { check(it != 0L) }
        val first = Peer()
        val second = Peer()
        val host = HostConfig("usage-fixture", "Fixture host", "metrics.invalid", 22u, "tester", "",
            true, false, 30u, true)
        private val info = Remote(host.address, 22, host.user, "", "", "", true, "", "SHA256:" + "A".repeat(43))
        private fun route(peer: Peer) = Connection(Host(host.id, host.name, "", "", false, info, host)).also {
            runBlocking { it.load(refresh = true) { _, _ -> peer } }
        }
        val original = route(first)
        val replacement = route(second)
        fun actions(connection: Connection, covered: Boolean = false) = Actions(go = {}, back = {},
            panel = {}, review = {}, workspace = host.id, save = {}, delete = {},
            unlock = { error("Unexpected unlock") }, trust = { _, _, _ -> error("Unexpected trust") },
            preview = false, identity = {}, connection = connection, covered = covered, recent = emptyList(),
            record = {}, integration = null, servers = emptyList(), saveServer = { _, _, _ -> },
            openServer = {}, preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {})
        val current = mutableStateOf(actions(original))
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val sample = ui.onNode(hasText("Sample logical CPU usage") and hasClickAction())
        val inventory get() = ui.onNode(hasScrollToIndexAction())
        private var paused = false

        init {
            activity.setContent { LauncherTheme { SystemMonitor(current.value, host.name) } }
            focus(true)
        }

        fun focus(focused: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        fun open() {
            ui.onNode(hasText("CPU") and hasClickAction()).assertIsDisplayed().performClick()
            inventory.performScrollToNode(hasText("Logical CPU usage"))
            ui.onNode(hasText("Logical CPU usage") and hasClickAction()).assertIsDisplayed().performClick()
            sample.assertIsDisplayed()
        }

        fun takeSample() {
            sample.assertIsEnabled().performClick()
            ui.waitForIdle()
            sample.assertIsNotEnabled()
        }

        fun late(peer: Peer) {
            ui.runOnIdle { peer.finish(Result.success(listOf(LogicalCpuExecution(111u, 91.0)))) }
            ui.onNodeWithText("Logical CPU 111").assertDoesNotExist()
        }

        fun pause() { controller.pause(); paused = true; ui.waitForIdle() }
        fun resume() { controller.resume(); paused = false; focus(true) }

        override fun close() {
            if (!paused) controller.pause()
            controller.stop().destroy()
            first.discard()
            second.discard()
            original.close()
            replacement.close()
            if (owner.current(ticket)) check(owner.beginClose(ticket))
            check(owner.closed(ticket))
        }
    }

    @Test fun explicitOneShotRendersMeasuredZeroAndUnavailableAndLazilyScrollsToLastCpu() = Scene().use { scene ->
        assertEquals(0, scene.first.samples)
        scene.open()
        assertEquals(0, scene.first.samples)
        scene.takeSample()
        assertEquals(1, scene.first.samples)
        ui.runOnIdle {
            scene.first.finish(Result.success(List(256) {
                LogicalCpuExecution(it.toUShort(), when (it) { 0 -> 0.0; 1 -> null; else -> 24.2 })
            }))
        }
        ui.onNode(hasText("Logical CPU 0") and hasText("0.0%")).assertIsDisplayed()
        ui.onNode(hasText("Logical CPU 1") and hasText("Unavailable")).assertIsDisplayed()
        ui.onNodeWithText("Logical CPU 255").assertDoesNotExist()
        scene.inventory.performScrollToIndex(256)
        ui.onNode(hasText("Logical CPU 255") and hasText("24.2%")).assertIsDisplayed()
        scene.focus(false)
        scene.focus(true)
        ui.onNodeWithText("Logical CPU 255").assertDoesNotExist()
        assertEquals(1, scene.first.samples)
        scene.takeSample()
        ui.runOnIdle { scene.first.finish(Result.failure(RemoteException.Failed())) }
        ui.onNodeWithText("Could not sample logical CPU usage on this host.").assertIsDisplayed()
        ui.onNodeWithText("0.0%").assertDoesNotExist()
        assertEquals(2, scene.first.samples)
    }

    @Test fun losingFocusCoverageOwnerResumeOrVaultDiscardsLateSamplesWithoutRetry() = Scene().use { scene ->
        scene.open()
        scene.takeSample()
        scene.focus(false)
        scene.sample.assertIsNotEnabled()
        scene.focus(true)
        scene.late(scene.first)
        scene.takeSample()
        ui.runOnIdle { scene.current.value = scene.actions(scene.original, covered = true) }
        scene.sample.assertDoesNotExist()
        scene.late(scene.first)
        ui.runOnIdle { scene.current.value = scene.actions(scene.original) }
        scene.open()
        scene.takeSample()
        ui.runOnIdle { scene.current.value = scene.actions(scene.replacement) }
        scene.late(scene.first)
        scene.open()
        assertEquals(0, scene.second.samples)
        scene.takeSample()
        scene.pause()
        scene.late(scene.second)
        scene.resume()
        scene.open()
        scene.takeSample()
        ui.runOnIdle {
            check(scene.owner.beginClose(scene.ticket))
            scene.second.finish(Result.success(listOf(LogicalCpuExecution(111u, 91.0))))
        }
        ui.onNodeWithText("Logical CPU 111").assertDoesNotExist()
        scene.sample.assertDoesNotExist()
        assertEquals(3, scene.first.samples)
        assertEquals(2, scene.second.samples)
    }
}
