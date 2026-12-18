package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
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

/** Ordinary post-vault Sensors entry; only typed synthetic provider readings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PostVaultSensorsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private open class Peer : Session(NoHandle) {
        private var retired = false
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary() = Summary("Fixture Linux",0uL,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }

        protected fun sample(cpu: String, memory: String, temperature: String? = null) = buildList {
            add(PanelRow("cpu","CPU",cpu,"1 second sample",""))
            add(PanelRow("ram","Memory",memory,"",""))
            if (temperature != null) add(PanelRow("temp","Highest sensor",temperature,"fixture sensor",""))
        }
    }

    private inner class Scene(peer: Peer) : Closeable {
        private val property = "uniffi.component.server_launcher_core.libraryOverride"
        private val hostCore = System.getenv("LAUNCHER_HOST_CORE").also {
            assumeTrue("Optional host library for the Shell's activity journal",!it.isNullOrBlank())
        }
        private val previous = System.getProperty(property)
        private val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        private val vault = VaultLease.owners
        private val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var connection: Connection? = null

        init {
            val library = File(requireNotNull(hostCore))
            require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
            System.setProperty(property,library.absolutePath)
            val host = HostConfig("sensor-fixture","Sensor fixture host","sensor.test.invalid",22u,"fixture","",
                true,true,30u,false)
            val workspaces = Workspaces(hosts = listOf(host),active = host.id,recent = emptyList(),
                servers = emptyList(),identities = emptyMap(),pins = mapOf(host.id to "SHA256:" + "A".repeat(43)))
            val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                    observeConnection = { connection = it })
            }
            settle()
            focus(true)
            ui.runOnIdle {
                scope.launch { checkNotNull(connection).load(unlocked = true) { _,_ -> peer } }
            }
            ui.waitUntil(5_000) { connection?.session === peer }
            settle()
            click(text(R.string.sensors))
        }

        fun text(id: Int) = activity.getString(id)
        fun click(label: String) {
            val action = ui.onNode(hasText(label) and hasClickAction())
            if (!action.isDisplayed()) action.performScrollTo()
            action.assertIsDisplayed().assertIsEnabled().performClick()
            settle()
        }
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(600)
            ui.waitForIdle()
        }
        fun focus(value: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
            settle()
        }
        fun waitFor(label: String) {
            ui.waitUntil(5_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed()
        }

        override fun close() {
            scope.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.current(ticket)) check(vault.beginClose(ticket))
                check(vault.closed(ticket))
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }

    @Test fun topAppsSortsRealReadingsAndDiskOnlyInspectsTheSelectedPid() {
        val highlights = AtomicInteger()
        val processes = AtomicInteger()
        val reviewed = AtomicInteger()
        val inspected = CopyOnWriteArrayList<String>()
        val peer = object : Peer() {
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
                assertEquals(RemotePanel.PROCESSES,panel)
                assertEquals("",target)
                processes.incrementAndGet()
                return listOf(
                    PanelRow("701","cpu fixture","PID 701 · fixture","8 MiB resident · 1.2% memory · S","205.5% CPU"),
                    PanelRow("731","memory fixture","PID 731 · fixture","36 MiB resident · 48.7% memory · R","5.0% CPU"),
                    PanelRow("19","small fixture","PID 19 · fixture","1 MiB resident · 0.1% memory · S","0.4% CPU"),
                )
            }

            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> = when (source) {
                MonitorSource.HIGHLIGHTS -> {
                    assertEquals("",target)
                    highlights.incrementAndGet()
                    sample("24.0%","39.0%")
                }
                MonitorSource.PROCESS_IO -> {
                    inspected += target
                    val amount = if (inspected.size == 1) "64 KiB" else "73 KiB"
                    listOf(PanelRow("read_bytes","read_bytes",amount,"",""))
                }
                else -> error("Unexpected monitor source")
            }

            override suspend fun prepareProcessIoRate(selectedPid: String): ProcessIoReview {
                reviewed.incrementAndGet()
                error("The test does not request an I/O rate review")
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_top))
            scene.waitFor("205.5%")
            fun top(name: String) = ui.onNodeWithText(name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            check(top("cpu fixture") < top("memory fixture"))
            ui.onNodeWithText("24.0%").assertDoesNotExist()
            ui.onNodeWithText(scene.text(R.string.monitor_interval)).assertDoesNotExist()
            ui.onNodeWithContentDescription(scene.text(R.string.monitor_top_options)).performClick()
            ui.onNodeWithText(scene.text(R.string.monitor_interval)).assertIsDisplayed()
            ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
            scene.settle()
            ui.onNodeWithText(scene.text(R.string.monitor_interval)).assertDoesNotExist()

            scene.click(scene.text(R.string.memory))
            scene.waitFor("48.7%")
            check(top("memory fixture") < top("cpu fixture"))
            ui.onNodeWithContentDescription(scene.text(R.string.monitor_top_sort_pid)).performClick()
            scene.waitFor("48.7%")
            ui.waitUntil(5_000) { top("small fixture") < top("memory fixture") }

            ui.onNodeWithContentDescription(scene.text(R.string.monitor_find_process)).performTextReplacement("731")
            scene.settle()
            scene.waitFor("memory fixture")
            ui.onNodeWithText("cpu fixture").assertDoesNotExist()
            scene.click(scene.text(R.string.monitor_top_disk))
            ui.onNodeWithText(scene.text(R.string.monitor_top_disk_hint)).assertIsDisplayed()
            ui.onNodeWithText("48.7%").assertDoesNotExist()
            assertEquals(1,processes.get())
            assertEquals(1,highlights.get())
            check(inspected.isEmpty())

            scene.click("memory fixture")
            scene.waitFor("64 KiB")
            ui.onNodeWithText(scene.text(R.string.monitor_io_rate_review)).assertIsDisplayed()
            assertEquals(listOf("731"),inspected.toList())
            scene.focus(false)
            scene.focus(true)
            ui.onNodeWithText("64 KiB").assertDoesNotExist()
            assertEquals(listOf("731"),inspected.toList())
            ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
            scene.waitFor("73 KiB")
            assertEquals(listOf("731","731"),inspected.toList())
            assertEquals(0,reviewed.get())
            assertEquals(1,highlights.get())
        }
    }

    @Test fun measuredOverviewClearsOnActualFocusLossAndDropsLateSamples() {
        val reads = AtomicInteger()
        val pending = CompletableDeferred<Unit>()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                return when (reads.incrementAndGet()) {
                    1 -> sample("24.0%","39.0%","52.0 °C")
                    2 -> {
                        withContext(NonCancellable) { pending.await() }
                        sample("87.0%","90.0%","71.0 °C")
                    }
                    3 -> sample("31.0%","41.0%")
                    else -> error("Unexpected foreground sample")
                }
            }
        }
        try {
            Scene(peer).use { scene ->
                scene.waitFor("24.0%")
                ui.onNodeWithText("39.0%").assertIsDisplayed()
                ui.onNodeWithText("52.0 °C").assertIsDisplayed()
                assertEquals(1,reads.get())
                scene.click(scene.text(R.string.monitor_interval))
                ui.onNodeWithText(scene.activity.getString(R.string.monitor_every,5)).performScrollTo().assertIsDisplayed()
                assertEquals(1,reads.get()) // Looking at intervals does not opt in.
                ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { reads.get() == 2 }
                scene.focus(false)
                ui.onNodeWithText("24.0%").assertDoesNotExist()
                assertEquals(2,reads.get())
                scene.focus(true)
                scene.waitFor("31.0%")
                ui.onNodeWithText("Unavailable").assertIsDisplayed()
                pending.complete(Unit)
                scene.settle()
                ui.onNodeWithText("87.0%").assertDoesNotExist()
                ui.onNodeWithText("71.0 °C").assertDoesNotExist()
                assertEquals(3,reads.get())
            }
        } finally { pending.complete(Unit) }
    }
}
