package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
class ContainerStatsTrendRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun rows(cpu: String, memory: String) = listOf(
        PanelRow("CPUPerc","CPU",cpu,"",""), PanelRow("MemPerc","Memory used",memory,"",""),
        PanelRow("MemUsage","Memory","64MiB / 256MiB","",""),
        PanelRow("NetIO","Network I/O","539kB / 606kB","",""),
        PanelRow("BlockIO","Block I/O","0B / 13.3kB","","")
    )

    @Test fun largeCpuEqualReadingsMissingValuesAndResetHaveNoFakePoints() {
        val history = ContainerTrend()
        val ticket = history.revision
        repeat(2) { history.record(ticket,rows("250.50%","25.00%")) }
        assertEquals(listOf(250.5f,250.5f),history.samples.recent(ContainerUsage::cpu))
        history.record(ticket,rows("--","24.00%"))
        assertTrue(history.samples.recent(ContainerUsage::cpu).isEmpty())
        assertEquals(listOf(25f,25f,24f),history.samples.recent(ContainerUsage::memory))
        history.record(ticket,rows("0.00%","NaN%"))
        assertEquals(listOf(0f),history.samples.recent(ContainerUsage::cpu))
        assertTrue(history.samples.recent(ContainerUsage::memory).isEmpty())
        repeat(28) { history.record(ticket,rows("$it%","25%")) }
        assertEquals((4..27).map(Int::toFloat),history.samples.recent(ContainerUsage::cpu))
        history.invalidate(ticket)
        history.record(ticket,rows("250%","25%"))
        assertTrue(history.samples.isEmpty())
        history.record(history.revision,rows("310.25%","25%"))
        history.invalidate(ticket)
        assertEquals(listOf(ContainerUsage(310.25f,25f)),history.samples)
    }

    private class Engine(private val includeSecond: Boolean = false) : Session(NoHandle) {
        val id = "ab".repeat(32)
        val second = "cd".repeat(32)
        @Volatile var detailStates: Map<String, String> = emptyMap()
        @Volatile var statsRequests: List<String> = emptyList()
        @Volatile var pending: CompletableDeferred<List<PanelRow>>? = null
        override fun connected() = true
        override fun retire() = Unit
        override suspend fun summary() = Summary("Test",0uL,null,null,1uL)
        override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> = when (panel) {
            RemotePanel.ENGINE -> emptyList()
            RemotePanel.CONTAINER_DETAIL -> detailStates[target]?.let {
                listOf(PanelRow("Status","Status",it,"",""))
            }.orEmpty()
            RemotePanel.CONTAINERS -> listOf(PanelRow(id,"Fixture container","demo","","running")) +
                if (includeSecond) listOf(PanelRow(second,"Other container","demo","","running")) else emptyList()
            RemotePanel.CONTAINER_STATS -> {
                assertTrue(target == id || includeSecond && target == second)
                statsRequests = statsRequests + target
                val next = CompletableDeferred<List<PanelRow>>()
                pending = next
                try { next.await() } finally { if (pending === next) pending = null }
            }
            else -> error("Unexpected panel")
        }
    }

    private fun workspace(): Pair<HostConfig, Actions> {
        val cfg = HostConfig("stats-fixture","Test host","host.invalid",22u,"tester","",true,false,30u,true)
        val remote = Remote(cfg.address,22,cfg.user,"","–","–",true,"","SHA256:" + "A".repeat(43))
        val connection = Connection(Host(cfg.id,cfg.name,"","",false,remote,cfg))
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = cfg.id,
            save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = {},connection = connection,covered = false,recent = emptyList(),
            record = {},integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        return cfg to a
    }

    @Test fun overviewSamplesTheSelectedRunningContainerAndRetiresStaleOrFailedReadings() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val engine = Engine(includeSecond = true)
        engine.detailStates = mapOf(engine.id to "running", engine.second to "exited")
        val (cfg, a) = workspace()
        val connection = checkNotNull(a.connection)
        val list = ui.onNode(hasScrollToIndexAction())
        fun see(label: String) {
            ui.waitUntil(8_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            list.performScrollToNode(hasText(label))
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        fun press(label: String) {
            list.performScrollToNode(hasText(label))
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            ui.waitForIdle()
        }
        fun requested(number: Int): CompletableDeferred<List<PanelRow>> {
            ui.waitUntil(8_000) { engine.statsRequests.size == number && engine.pending != null }
            return checkNotNull(engine.pending)
        }
        fun refresh() {
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            ui.waitForIdle()
        }
        fun back() {
            ui.runOnIdle { controller.get().onBackPressedDispatcher.onBackPressed() }
            ui.waitForIdle()
        }
        try {
            runBlocking { connection.load(refresh = true) { _, _ -> engine } }
            controller.get().setContent { LauncherTheme { Docker(a,cfg.name) } }
            ui.waitForIdle()
            press("Containers")
            press("Fixture container")
            val first = requested(1)
            ui.runOnIdle { assertTrue(first.complete(rows("0.00%","25.00%"))) }
            see("0.00%")
            see("64MiB of 256MiB")
            see("One reading from this container. Tap Refresh to update.")

            refresh()
            val failing = requested(2)
            see("Reading CPU and memory…")
            ui.onNodeWithText("64MiB of 256MiB").assertDoesNotExist()
            ui.runOnIdle { assertTrue(failing.completeExceptionally(IllegalStateException("no sample"))) }
            see("Container statistics unavailable")

            refresh()
            val stale = requested(3)
            back()
            press("Other container")
            see("No running state was confirmed. No usage was sampled.")
            assertEquals(listOf(engine.id, engine.id, engine.id),engine.statsRequests)
            ui.runOnIdle { stale.complete(rows("777.00%","25.00%")) }
            ui.onNodeWithText("777.00%").assertDoesNotExist()

            engine.detailStates = mapOf(engine.second to "running")
            refresh()
            val other = requested(4)
            assertEquals(engine.second,engine.statsRequests.last())
            ui.runOnIdle { assertTrue(other.complete(rows("177.00%","25.00%"))) }
            see("177.00%")
            ui.onNodeWithText("777.00%").assertDoesNotExist()
        } finally {
            connection.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun followedContainerCountsEqualCompletionsAndKeepsAbsoluteMemory() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val engine = Engine()
        val (cfg, a) = workspace()
        val connection = checkNotNull(a.connection)
        val inventory = ui.onNode(hasScrollToIndexAction())
        fun see(label: String) = inventory.performScrollToNode(hasText(label))
        fun press(label: String) {
            see(label)
            ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun reply() {
            ui.waitUntil(8_000) { engine.pending != null }
            ui.runOnIdle { assertTrue(checkNotNull(engine.pending).complete(rows("250.50%","25.00%"))) }
            ui.waitForIdle()
        }
        val latest = "Latest 250.50% · Low 250.50% · High 250.50% · Readings: "
        try {
            runBlocking { connection.load(refresh = true) { _, _ -> engine } }
            controller.get().setContent { LauncherTheme { Docker(a,cfg.name) } }
            ui.waitForIdle()
            press("Containers")
            press("Fixture container")
            press("Resource usage")
            reply()
            see("Network received")
            ui.onNodeWithText("539kB").assertIsDisplayed()
            see("Block written")
            ui.onNodeWithText("13.3kB").assertIsDisplayed()
            see("64MiB / 256MiB")
            ui.onNodeWithText("Recent usage").assertDoesNotExist()
            assertNull(engine.pending)
            press("Follow statistics")
            reply()
            see(latest + "1")
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            ui.waitForIdle()
            reply()
            see(latest + "2")
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            ui.waitUntil(8_000) { engine.pending != null }
            ui.runOnIdle {
                assertTrue(checkNotNull(engine.pending).completeExceptionally(IllegalStateException("unreadable statistics")))
            }
            see("Container statistics unavailable")
            ui.onNodeWithText("Recent usage").assertDoesNotExist()
            ui.onNodeWithText("Network received").assertDoesNotExist()
            assertNull(engine.pending)
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            reply()
            see(latest + "1")
            press("Follow statistics")
            ui.onNodeWithText("Recent usage").assertDoesNotExist()
            see("64MiB / 256MiB")
            ui.onNodeWithContentDescription("Refresh Docker data").performClick()
            ui.waitUntil(8_000) { engine.pending != null }
            ui.runOnIdle {
                val held = checkNotNull(engine.pending)
                connection.close()
                held.complete(rows("111.00%","77.00%"))
            }
            ui.onNodeWithText("Choose a Linux workspace with Docker Engine", substring = true).assertIsDisplayed()
            ui.onNodeWithText("Recent usage").assertDoesNotExist()
            ui.onNodeWithText("Network received").assertDoesNotExist()
        } finally {
            connection.close()
            controller.pause().stop().destroy()
        }
    }
}
