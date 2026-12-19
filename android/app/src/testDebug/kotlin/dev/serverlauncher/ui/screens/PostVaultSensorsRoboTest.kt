package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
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

    @Test
    @Config(sdk = [36], qualifiers = "en-rUS-w320dp-h650dp-port-mdpi")
    fun processTabsUseExactPidAndDoNotReadItAgainAfterRefocusWithoutRefresh() {
        val reads = CopyOnWriteArrayList<String>()
        val release = CompletableDeferred<Unit>()
        val maps = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = when (panel) {
                RemotePanel.PROCESSES -> {
                    assertEquals("",target)
                    listOf(PanelRow("731","fixture list process","PID 731 · fixture",
                        "36 MiB resident · 2.5% memory · S","5.0% CPU"))
                }
                RemotePanel.PROCESS_DETAIL -> {
                    assertEquals("731",target)
                    reads += "status"
                    listOf(field("Pid","731"),field("Name","Fixture worker"),field("State","S (sleeping)"),
                        field("VmRSS","36864 kB"),field("Threads","11"),field("PPid","4242"),
                        field("cmdline","not a public status field"))
                }
                else -> error("Unexpected process panel")
            }
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> = when (source) {
                MonitorSource.HIGHLIGHTS -> {
                    assertEquals("",target)
                    sample("24.0%","39.0%")
                }
                MonitorSource.DESCRIPTORS -> {
                    assertEquals("731",target)
                    reads += "descriptors"
                    listOf(PanelRow("0","ignored","ignored","fixture hidden path",""),
                        field("23","Open descriptor"))
                }
                MonitorSource.PROCESS_MEMORY -> {
                    assertEquals("731",target)
                    reads += "maps"
                    if (maps.incrementAndGet() == 1) {
                        withContext(NonCancellable) { release.await() }
                        listOf(field("Rss","999.0 MiB"))
                    } else listOf(field("Rss","36.0 MiB"),field("Pss","21.0 MiB"))
                }
                else -> error("Unexpected process reading")
            }
        }
        try {
            Scene(peer).use { scene ->
                scene.waitFor("24.0%")
                scene.click(scene.text(R.string.monitor_top))
                scene.waitFor("fixture list process")
                scene.click("fixture list process")
                scene.waitFor("Fixture worker")
                scene.click(scene.text(R.string.monitor_process_details_tab))
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("4242"))
                scene.waitFor("4242")
                ui.onNodeWithText("not a public status field").assertDoesNotExist()
                assertEquals(listOf("status"),reads.toList())

                scene.click(scene.text(R.string.monitor_files))
                ui.waitUntil(5_000) { reads.size == 2 }
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("FD 23"))
                scene.waitFor("FD 23")
                ui.onNodeWithText("fixture hidden path").assertDoesNotExist()
                ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                ui.onNodeWithContentDescription(scene.text(R.string.monitor_process_find_fd)).performTextReplacement("23")
                scene.settle()
                ui.onNodeWithText("FD 0").assertDoesNotExist()
                scene.click(scene.text(R.string.monitor_maps))
                ui.waitUntil(5_000) { maps.get() == 1 }

                scene.focus(false)
                scene.focus(true)
                scene.click(scene.text(R.string.monitor_process_details_tab))
                scene.waitFor(scene.text(R.string.monitor_process_refresh_pid))
                ui.onNodeWithText("Fixture worker").assertDoesNotExist()
                scene.click(scene.text(R.string.monitor_files))
                scene.waitFor(scene.text(R.string.monitor_process_refresh_pid))
                scene.click(scene.text(R.string.monitor_maps))
                release.complete(Unit)
                scene.settle()
                assertEquals(listOf("status","descriptors","maps"),reads.toList())
                ui.onNodeWithText("999.0 MiB").assertDoesNotExist()
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { maps.get() == 2 }
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("36.0 MiB"))
                scene.waitFor("36.0 MiB")
                assertEquals(listOf("status","descriptors","maps","maps"),reads.toList())
                ui.onNodeWithText("999.0 MiB").assertDoesNotExist()
                ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
                scene.settle()
                scene.waitFor("fixture list process")
            }
        } finally { release.complete(Unit) }
    }

    private fun field(key: String,value: String) = PanelRow(key,key,value,"","")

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
                val nav = scene.activity.resources.getStringArray(R.array.nav)
                assertEquals(listOf("Home","Servers","Console","Docker","Sensors","Apps"),nav.toList())
                for (tab in nav) ui.onNode(hasText(tab) and
                    SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab)).assertIsDisplayed()
                ui.onNodeWithText(scene.text(R.string.monitor_ram_tile)).assertIsDisplayed()
                ui.onNodeWithText(scene.text(R.string.monitor_gpu_tile)).assertIsDisplayed()
                val sensorIcons = listOf(
                    R.drawable.ic_sensor_layers,R.drawable.ic_sensor_cpu,R.drawable.ic_sensor_ram,
                    R.drawable.ic_sensor_storage,R.drawable.ic_sensor_wifi,R.drawable.ic_sensor_data,
                    R.drawable.ic_sensor_battery,R.drawable.ic_sensor_bluetooth,R.drawable.ic_sensor_thermometer,
                )
                for (icon in sensorIcons) {
                    val drawable = scene.activity.getDrawable(icon)!!
                    check(drawable.intrinsicWidth > 0)
                    assertEquals(drawable.intrinsicWidth,drawable.intrinsicHeight)
                }
                fun tile(id: Int) = ui.onNode(hasText(scene.text(id)) and hasClickAction())
                    .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val topApps = tile(R.string.monitor_top)
                val cpu = tile(R.string.monitor_cpu)
                val ram = tile(R.string.monitor_ram_tile)
                val gpu = tile(R.string.monitor_gpu_tile)
                val storage = tile(R.string.monitor_storage)
                val wifi = tile(R.string.monitor_wifi)
                check(topApps.left < cpu.left && cpu.left < ram.left)
                check(gpu.left < storage.left && storage.left < wifi.left)
                check(topApps.center.y < gpu.center.y)
                val observedTemperature = ui.onNodeWithText("52.0 °C").fetchSemanticsNode().boundsInRoot
                check(observedTemperature.bottom < topApps.top)
                val interval = ui.onNodeWithText(scene.text(R.string.monitor_interval))
                val refresh = ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsDisplayed()
                val overflow = ui.onNodeWithContentDescription(scene.text(R.string.monitor_sensor_options)).assertIsDisplayed()
                check(refresh.fetchSemanticsNode().boundsInRoot.left < overflow.fetchSemanticsNode().boundsInRoot.left)
                interval.assertDoesNotExist()
                overflow.assertIsEnabled().performClick()
                scene.settle()
                interval.assertIsDisplayed()
                ui.onNodeWithText(scene.activity.getString(R.string.monitor_every,5)).performScrollTo().assertIsDisplayed()
                ui.onAllNodes(isPopup()).assertCountEquals(0)
                assertEquals(1,reads.get()) // Looking at intervals does not opt in.
                ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
                scene.settle()
                interval.assertDoesNotExist()
                refresh.assertIsEnabled().performClick()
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

    @Test fun refreshKeepsTheExplicitManualOrAutomaticChoice() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                reads.incrementAndGet()
                return sample("24.0%","39.0%")
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            val refresh = ui.onNodeWithContentDescription(scene.text(R.string.refresh))
            val overflow = ui.onNodeWithContentDescription(scene.text(R.string.monitor_sensor_options))
            val manual = ui.onNode(hasText(scene.text(R.string.monitor_manual)) and hasClickAction())
            val every = ui.onNode(hasText(scene.activity.getString(R.string.monitor_every,30)) and hasClickAction())
            fun refreshAndWait(expected: Int) {
                ui.waitUntil(5_000) {
                    ui.onAllNodes(hasContentDescription(scene.text(R.string.refresh)) and isEnabled())
                        .fetchSemanticsNodes().size == 1
                }
                refresh.performClick()
                ui.waitUntil(5_000) { reads.get() == expected }
                scene.settle()
            }
            overflow.performClick()
            scene.settle()
            every.performScrollTo().performClick()
            ui.waitUntil(5_000) { reads.get() == 2 }
            scene.settle()
            refreshAndWait(3)
            overflow.performClick()
            scene.settle()
            every.performScrollTo().assertIsSelected()
            manual.performScrollTo().performClick()
            scene.settle()
            assertEquals(3,reads.get())
            refreshAndWait(4)
            overflow.performClick()
            scene.settle()
            manual.performScrollTo().assertIsSelected()
            assertEquals(4,reads.get())
        }
    }

    @Test fun sensorDetailsKeepIntervalsInHeaderOverflowAndDoNotReadWhenItOpens() {
        val reads = CopyOnWriteArrayList<String>()
        val peer = object : Peer() {
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
                assertEquals("",target)
                reads += panel.name
                return when (panel) {
                    RemotePanel.NETWORK_IO -> listOf(PanelRow("eth0","eth0","↓ 10 B · ↑ 4 B","↓ 2 B/s · ↑ 1 B/s",""))
                    RemotePanel.BATTERY -> listOf(PanelRow("BAT0","BAT0","86%","12.50 W","Discharging"))
                    RemotePanel.TEMPERATURES -> listOf(PanelRow("cpu_temp","cpu_temp","52.0 °C","/sys/sensor",""))
                    else -> error("Unexpected panel")
                }
            }
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> {
                assertEquals("",target)
                if (source == MonitorSource.HIGHLIGHTS) return sample("24.0%","39.0%")
                reads += source.name
                return when (source) {
                    MonitorSource.WIRELESS -> listOf(PanelRow("wlan0","wlan0","Signal -53","Quality 48 · Driver units",""))
                    MonitorSource.BLUETOOTH -> listOf(PanelRow("rfkill0","rfkill0","Unblocked","Bluetooth radio switch",""))
                    else -> error("Unexpected source")
                }
            }
        }
        Scene(peer).use { scene ->
            val headings = listOf(
                Triple(R.string.monitor_wifi,R.string.monitor_wifi,MonitorSource.WIRELESS.name),
                Triple(R.string.monitor_data_tile,R.string.monitor_data,RemotePanel.NETWORK_IO.name),
                Triple(R.string.monitor_power,R.string.monitor_power,RemotePanel.BATTERY.name),
                Triple(R.string.monitor_bluetooth,R.string.monitor_bluetooth,MonitorSource.BLUETOOTH.name),
                Triple(R.string.monitor_temp,R.string.monitor_temp,RemotePanel.TEMPERATURES.name),
            )
            val interval = ui.onNodeWithText(scene.text(R.string.monitor_interval))
            val refresh = ui.onNodeWithContentDescription(scene.text(R.string.refresh))
            val overflow = ui.onNodeWithContentDescription(scene.text(R.string.monitor_sensor_options))
            fun back() {
                ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
                scene.settle()
            }
            for ((index,ids) in headings.withIndex()) {
                val (tile,title) = ids
                scene.waitFor("24.0%")
                scene.click(scene.text(tile))
                ui.waitUntil(5_000) { reads.size == index + 1 }
                scene.settle()
                val heading = ui.onNode(hasText(scene.text(title)) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
                interval.assertDoesNotExist()
                check(refresh.assertIsEnabled().fetchSemanticsNode().boundsInRoot.right <=
                    overflow.assertIsEnabled().fetchSemanticsNode().boundsInRoot.left)
                overflow.performClick()
                scene.settle()
                interval.assertIsDisplayed()
                ui.onNode(hasText(scene.text(R.string.monitor_manual)) and hasClickAction()).assertIsSelected()
                ui.onAllNodes(isPopup()).assertCountEquals(0)
                check(scene.activity.window.decorView.hasWindowFocus())
                assertEquals(headings.take(index + 1).map { it.third },reads.toList())
                back()
                interval.assertDoesNotExist()
                heading.assertIsDisplayed()
                back()
            }
        }
    }

    @Test fun powerUsesActualWattsAndChargeWithoutBorrowingAnotherSupply() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                return sample("24.0%","39.0%")
            }
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.BATTERY,panel)
                assertEquals("",target)
                val other = PanelRow("BAT0","BAT0","Unknown","","0%")
                return when (reads.incrementAndGet()) {
                    1 -> listOf(other,PanelRow("BAT1","BAT1","Discharging","5.80 W · 3.99 V · 20 cycles · Full/design 75.0%","63%"))
                    2 -> listOf(PanelRow("BAT1","BAT1","Discharging","6.20 W","60%"),other)
                    else -> error("Unexpected Power read")
                }
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_power))
            scene.waitFor("5.80 W")
            scene.waitFor("Discharging")
            val list = ui.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText("3.99 V"))
            scene.waitFor("3.99 V")
            list.performScrollToNode(hasText("75.0%"))
            scene.waitFor("75.0%")
            ui.onNodeWithText("4h 15m").assertDoesNotExist()
            val caption = scene.activity.getString(R.string.monitor_power_history,2,"6.20 W")
            ui.onNodeWithText(caption).assertDoesNotExist()
            ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
            ui.waitUntil(5_000) { reads.get() == 2 }
            scene.settle()
            list.performScrollToNode(hasText(caption))
            scene.waitFor(caption)
            val choice = hasText("BAT0") and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
            list.performScrollToNode(choice)
            ui.onNode(choice).performClick().assertIsSelected()
            scene.settle()
            val unavailable = scene.text(R.string.monitor_metric_unavailable)
            list.performScrollToNode(hasText(unavailable))
            scene.waitFor(unavailable)
            ui.onNodeWithText(caption).assertDoesNotExist()
            assertEquals(2,reads.get())
        }
    }

    @Test fun powerShowsASecondDriverAverageThenClearsItWhenCharging() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String) = sample("24.0%","39.0%")
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.BATTERY,panel)
                assertEquals("",target)
                val fields = when (reads.incrementAndGet()) {
                    1 -> "Discharging" to "6.00 W · Driver remaining 15320 s"
                    2 -> "Discharging" to "5.90 W · Driver remaining 15300 s"
                    3 -> "Charging" to "9.00 W · Driver remaining 15300 s"
                    else -> error("Unexpected Power read")
                }
                return listOf(PanelRow("BAT0","BAT0",fields.first,fields.second,"86%"))
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_power))
            val list = ui.onNode(hasScrollToIndexAction())
            val ready = scene.text(R.string.monitor_power_remaining)
            val estimate = android.text.format.DateUtils.formatElapsedTime(15300)
            fun show(text: String) {
                list.performScrollToNode(hasText(text))
                scene.waitFor(text)
            }
            fun refresh(count: Int) {
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { reads.get() == count }
                scene.settle()
            }
            scene.waitFor("6.00 W")
            show(ready)
            show(scene.text(R.string.monitor_power_remaining_wait))
            ui.onNodeWithText(estimate).assertDoesNotExist()
            refresh(2)
            show(estimate)
            refresh(3)
            show(scene.text(R.string.monitor_metric_unavailable))
            ui.onNodeWithText(estimate).assertDoesNotExist()
        }
    }

    @Test fun dataUsageShowsOnlySelectedInterfaceRatesAndRealBoundedObservedSamples() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                return sample("24.0%","39.0%")
            }
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.NETWORK_IO,panel)
                assertEquals("",target)
                val tunnel = PanelRow("tun0","tun0","↓ 512 B · ↑ 128 B","Rate unavailable","")
                return when (reads.incrementAndGet()) {
                    1 -> listOf(PanelRow("eth0","eth0","↓ 2.0 KiB · ↑ 612 B","↓ 1.0 KiB/s · ↑ 256 B/s",""),tunnel)
                    2 -> listOf(tunnel,PanelRow("eth0","eth0","↓ 4.0 KiB · ↑ 740 B","↓ 2.0 KiB/s · ↑ 128 B/s",""))
                    3 -> listOf(tunnel)
                    else -> error("Unexpected Data usage read")
                }
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_data_tile))
            scene.waitFor("1.0 KiB/s")
            scene.waitFor("256 B/s")
            val list = ui.onNode(hasScrollToIndexAction())
            val caption = scene.activity.getString(R.string.monitor_traffic_rate_history,2,"2.0 KiB/s")
            fun select(name: String) = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
            fun refresh(expected: Int) {
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { reads.get() == expected }
                scene.settle()
            }
            ui.onNodeWithText(caption).assertDoesNotExist()
            refresh(2)
            list.performScrollToNode(hasText(caption))
            scene.waitFor(caption)
            list.performScrollToNode(select("tun0"))
            ui.onNode(select("tun0")).performClick().assertIsSelected()
            scene.settle()
            val unavailable = scene.text(R.string.monitor_traffic_rate_missing)
            list.performScrollToNode(hasText(unavailable))
            scene.waitFor(unavailable)
            ui.onNodeWithText(caption).assertDoesNotExist()
            list.performScrollToNode(hasText("512 B"))
            scene.waitFor("512 B")
            refresh(3)
            list.performScrollToNode(hasText(unavailable))
            scene.waitFor(unavailable)
            assertEquals(3,reads.get())
        }
    }

    @Test fun temperatureDetailKeepsOneSensorThroughRefreshAndClearsItsMissingHistory() =
        temperatureDetail()

    @Test
    @Config(sdk = [36], qualifiers = "en-rUS-w320dp-h650dp-port-mdpi", fontScale = 1.5f)
    fun narrowTemperatureDetailKeepsStatsAndSensorChoicesReachable() = temperatureDetail()

    private fun temperatureDetail() {
        val thermalReads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                return sample("24.0%","39.0%")
            }
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.TEMPERATURES,panel)
                assertEquals("",target)
                fun cpu(value: String) = PanelRow("/sys/fixture/cpu","Package fixture",value,"","")
                fun nvme(value: String) = PanelRow("/sys/fixture/nvme","Storage fixture",value,"","")
                return when (thermalReads.incrementAndGet()) {
                    1 -> emptyList()
                    2 -> listOf(cpu("52.0 °C"),nvme("40.0 °C"),PanelRow("/sys/fixture/fan","Chassis fixture","1650 RPM","",""))
                    3 -> listOf(nvme("80.0 °C"),cpu("55.0 °C"))
                    4 -> listOf(cpu("56.0 °C")) // The selected storage sensor disappeared.
                    else -> error("Unexpected Temperature read")
                }
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_temp))
            scene.waitFor(scene.text(R.string.monitor_metric_unavailable))
            val list = ui.onNode(hasScrollToIndexAction())
            fun show(label: String) = list.performScrollToNode(hasText(label))
            fun choice(label: String) = ui.onNode(hasText(label) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton))
            fun refresh() {
                val expected = thermalReads.get() + 1
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { thermalReads.get() == expected }
                scene.settle()
            }
            val peak = scene.text(R.string.monitor_temperature_peak)
            val average = scene.text(R.string.monitor_temperature_average)
            ui.onNodeWithText(peak).assertDoesNotExist()
            ui.onNodeWithText(average).assertDoesNotExist()

            refresh()
            val first = scene.text(R.string.monitor_temperature_wait_history)
            show(first)
            scene.waitFor(first)
            list.performScrollToNode(hasText("Package fixture") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton))
            choice("Package fixture").assertIsSelected()
            show("1650 RPM")
            scene.waitFor("1650 RPM")

            val overflow = ui.onNodeWithContentDescription(scene.text(R.string.monitor_sensor_options))
            overflow.performClick()
            scene.settle()
            ui.onNodeWithText(scene.text(R.string.monitor_interval)).performScrollTo().assertIsDisplayed()
            assertEquals(2,thermalReads.get())
            ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
            scene.settle()

            refresh()
            show(peak)
            scene.waitFor(peak)
            show(average)
            show("53.5 °C")
            scene.waitFor("53.5 °C")
            list.performScrollToNode(hasText("Package fixture") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton))
            choice("Package fixture").assertIsSelected()

            show("Storage fixture")
            choice("Storage fixture").assertIsNotSelected().performClick()
            scene.settle()
            show(first)
            scene.waitFor(first)
            ui.onNodeWithText(peak).assertDoesNotExist()
            ui.onNodeWithText(average).assertDoesNotExist()
            list.performScrollToNode(hasText("Storage fixture") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton))
            choice("Storage fixture").assertIsSelected()

            refresh()
            show(scene.text(R.string.monitor_metric_unavailable))
            scene.waitFor(scene.text(R.string.monitor_metric_unavailable))
            ui.onNodeWithText(peak).assertDoesNotExist()
            assertEquals(4,thermalReads.get())
            for (tab in scene.activity.resources.getStringArray(R.array.nav))
                ui.onNode(hasText(tab) and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab)).assertIsDisplayed()
            assertEquals(listOf("Home","Servers","Console","Docker","Sensors","Apps"),
                scene.activity.resources.getStringArray(R.array.nav).toList())
        }
    }

    @Test fun wifiShowsOnlyDriverReadingsAndASelectedInterfaceHistory() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals("",target)
                if (source == MonitorSource.HIGHLIGHTS) return sample("24.0%","39.0%")
                assertEquals(MonitorSource.WIRELESS,source)
                fun wifi(name: String,signal: Int) =
                    PanelRow(name,name,"Signal $signal","Quality 55 · Noise -256 · Driver units","")
                return when (reads.incrementAndGet()) {
                    1 -> emptyList()
                    2 -> listOf(wifi("wlan0",-53),wifi("wlan1",194))
                    3 -> listOf(wifi("wlan0",-49),wifi("wlan1",195))
                    4 -> listOf(wifi("wlan0",-44))
                    else -> error("Unexpected Wi-Fi read")
                }
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_wifi))
            val unavailable = scene.text(R.string.monitor_metric_unavailable)
            scene.waitFor(unavailable)
            val list = ui.onNode(hasScrollToIndexAction())
            fun show(label: String) { list.performScrollToNode(hasText(label)); scene.waitFor(label) }
            fun refresh(expected: Int) {
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { reads.get() == expected }
                scene.settle()
            }
            val chart = scene.activity.getString(R.string.monitor_wifi_history,2,-53,-49)
            refresh(2)
            show("-53 driver units")
            show("55 driver units")
            show("-256 driver units")
            show(scene.text(R.string.monitor_host_wifi))
            ui.onNodeWithText(chart).assertDoesNotExist()
            refresh(3)
            show(chart)
            val choice = hasText("wlan1") and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
            list.performScrollToNode(choice)
            ui.onNode(choice).performClick().assertIsSelected()
            show("195 driver units")
            ui.onNodeWithText(chart).assertDoesNotExist()
            refresh(4)
            show(unavailable)
            show(scene.text(R.string.monitor_wifi_pick_other))
            assertEquals(4,reads.get())
        }
    }

    @Test fun storageShowsRealRootAndMountCapacityWithoutReadingDeviceIoUntilOpened() {
        val filesystemReads = AtomicInteger()
        val diskReads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals("",target)
                if (source == MonitorSource.HIGHLIGHTS) return sample("24.0%","39.0%")
                assertEquals(MonitorSource.DISK_COUNTERS,source)
                diskReads.incrementAndGet()
                return listOf(PanelRow("sda","sda","↓ 1.0 KiB/s · ↑ 0 B/s","",""))
            }
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.STORAGE,panel)
                assertEquals("",target)
                val other = PanelRow("/data","/data","0 0 0","tmpfs","")
                return if (filesystemReads.incrementAndGet() == 1) listOf(
                    PanelRow("/","/","524288 1048576 393216","/dev/root",""),other) else listOf(other)
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_storage))
            val list = ui.onNode(hasScrollToIndexAction())
            fun show(label: String) { list.performScrollToNode(hasText(label)); scene.waitFor(label) }
            show("512.0 KiB")
            show("384.0 KiB")
            show("/data")
            show(scene.text(R.string.monitor_storage_fraction_missing))
            show("Available: 0 B")
            assertEquals(0,diskReads.get())
            ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
            ui.waitUntil(5_000) { filesystemReads.get() == 2 }
            scene.settle()
            show(scene.text(R.string.monitor_metric_unavailable))
            ui.onNodeWithText("384.0 KiB").assertDoesNotExist()
            show("/data")
            assertEquals(0,diskReads.get())
            val io = scene.text(R.string.monitor_disk_io)
            show(io)
            scene.click(io)
            ui.waitUntil(5_000) { diskReads.get() == 1 }
            assertEquals(2,filesystemReads.get())
        }
    }

    @Test fun bluetoothShowsReportedBlocksAndDoesNotInventDevices() {
        val reads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals("",target)
                if (source == MonitorSource.HIGHLIGHTS) return sample("24.0%","39.0%")
                assertEquals(MonitorSource.BLUETOOTH,source)
                fun radio(id: String,state: String) = PanelRow(id,id,state,"Bluetooth radio switch","")
                return if (reads.incrementAndGet() == 1) emptyList()
                    else listOf(radio("rfkill0","Unblocked"),radio("rfkill1","Hardware and software blocked"))
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_bluetooth))
            scene.waitFor(scene.text(R.string.monitor_bt_empty))
            val list = ui.onNode(hasScrollToIndexAction())
            fun show(label: String) { list.performScrollToNode(hasText(label)); scene.waitFor(label) }
            val notReported = scene.text(R.string.monitor_bt_not_reported)
            show(notReported)
            assertEquals(1,reads.get())
            ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
            ui.waitUntil(5_000) { reads.get() == 2 }
            scene.settle()
            show(scene.activity.getString(R.string.monitor_bt_counts,1,1))
            show("rfkill0")
            show(scene.text(R.string.monitor_bt_both_blocked))
            show(notReported)
            assertEquals(2,reads.get())
        }
    }

    @Test fun blockIoUsesPairedDeviceCountersAndClearsItsTrendAfterIdentityChanges() {
        val diskReads = AtomicInteger()
        val filesystemReads = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
                assertEquals(RemotePanel.STORAGE,panel)
                assertEquals("",target)
                filesystemReads.incrementAndGet()
                return listOf(PanelRow("/","/","0 1024 1024","fixture",""))
            }
            override suspend fun monitor(source: MonitorSource,target: String): List<PanelRow> {
                assertEquals("",target)
                if (source == MonitorSource.HIGHLIGHTS) return sample("24.0%","39.0%")
                assertEquals(MonitorSource.DISK_COUNTERS,source)
                fun data(name: String,value: String) = PanelRow(name,name,"","",value)
                return when (diskReads.incrementAndGet()) {
                    1 -> listOf(data("sda","disk-io/1 8 0 200 10240 20480 100 9216 18432 1024 2048"))
                    2 -> listOf(data("sda","disk-io/1 8 0 500 20480 40960 300 16384 32768 2048 4096"))
                    3 -> listOf(data("sda","disk-io/1 9 0 600 40960 81920 500 39936 79872 1024 2048"))
                    else -> error("Unexpected disk read")
                }
            }
        }
        Scene(peer).use { scene ->
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_storage))
            val list = ui.onNode(hasScrollToIndexAction())
            fun show(value: String) { list.performScrollToNode(hasText(value)); scene.waitFor(value) }
            val disk = scene.text(R.string.monitor_disk_io)
            show(disk)
            scene.click(disk)
            show("1.0 KiB/s")
            val trend = scene.activity.getString(R.string.monitor_disk_trend,2,3.0,"2.0 KiB/s")
            ui.onNodeWithText(trend).assertDoesNotExist()
            fun refresh(expected: Int) {
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { diskReads.get() == expected }
                scene.settle()
            }
            refresh(2)
            show(trend)
            refresh(3)
            show(scene.text(R.string.monitor_metric_unavailable))
            ui.onNodeWithText(trend).assertDoesNotExist()
            val alternative = hasText("Device 9:0") and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
            list.performScrollToNode(alternative)
            ui.onNode(alternative).performClick().assertIsSelected()
            show("1.0 KiB/s")
            ui.onNodeWithText(trend).assertDoesNotExist()
            assertEquals(1,filesystemReads.get())
            assertEquals(3,diskReads.get())
        }
    }

    @Test fun cpuAndMemoryChartsUseOnlyTheExistingDedicatedSamples() {
        val cpuReads = AtomicInteger()
        val ramReads = AtomicInteger()
        val highlights = AtomicInteger()
        val peer = object : Peer() {
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
                assertEquals("",target)
                return when (panel) {
                    RemotePanel.CPU -> {
                        cpuReads.incrementAndGet()
                        listOf(PanelRow("Architecture","Architecture","x86_64","",""))
                    }
                    RemotePanel.MEMORY -> {
                        val value = if (ramReads.incrementAndGet() == 1) "31.0%" else "35.0%"
                        listOf(PanelRow("ram","Memory",value,"",""),
                            PanelRow("MemAvailable","Available RAM","3.0 GiB","",""))
                    }
                    else -> error("Unexpected chart panel")
                }
            }
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                val cpu = when (highlights.incrementAndGet()) {
                    2 -> "18.0%"
                    3 -> "47.0%"
                    else -> "24.0%"
                }
                return sample(cpu,"39.0%")
            }
        }
        Scene(peer).use { scene ->
            val twoSamples = scene.activity.getString(R.string.monitor_usage_samples,2)
            fun refresh() {
                ui.onNodeWithContentDescription(scene.text(R.string.refresh)).assertIsEnabled().performClick()
            }
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_cpu))
            scene.waitFor("18.0%")
            ui.onNodeWithText(twoSamples).assertDoesNotExist()
            refresh()
            scene.waitFor("47.0%")
            scene.waitFor(twoSamples)
            assertEquals(2,cpuReads.get())
            assertEquals(3,highlights.get())

            ui.runOnIdle { scene.activity.onBackPressedDispatcher.onBackPressed() }
            scene.settle()
            scene.waitFor("24.0%")
            scene.click(scene.text(R.string.monitor_ram_tile))
            scene.waitFor("31.0%")
            ui.onNodeWithText(twoSamples).assertDoesNotExist()
            refresh()
            scene.waitFor("35.0%")
            scene.waitFor(twoSamples)
            assertEquals(2,ramReads.get())
            assertEquals(4,highlights.get())
        }
    }
}
