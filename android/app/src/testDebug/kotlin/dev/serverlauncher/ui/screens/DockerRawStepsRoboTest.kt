package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.DockerStep

/** The real job detail panes; synthetic captured progress, no daemon, export or clipboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerRawStepsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun rawFollowsTheEndAndADragHoldsTheDisplayedSnapshotUntilResume() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        fun sample(revision: Int, limit: Boolean = false): EngineJob {
            val body = (1..120).joinToString("\n") { "revision-$revision · fixture-line-$it" }
            return EngineJob(EngineChange.Build, 1L, ExecutionOutput(body, truncated = limit))
        }
        val current = mutableStateOf(sample(0, limit = true))
        val live = mutableStateOf(true)
        val actualOwner = Any()
        val toggle = ui.onNode(hasText("Follow latest") and isToggleable())
        val list = ui.onNode(hasScrollToIndexAction())
        fun press(label: String) {
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            ui.waitForIdle()
        }
        fun see(line: String) {
            ui.waitUntil(8_000) {
                ui.onAllNodesWithText(line, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(line, substring = true).assertIsDisplayed()
        }

        try {
            owner.get().setContent {
                LauncherTheme {
                    DockerJobDetails("Fixture", current.value, live.value, liveOwner = actualOwner,
                        parseSteps = { _, _ -> emptyList() }) {}
                }
            }
            press("Logs")
            press("Raw")
            toggle.assertIsOn().assertIsDisplayed()
            see("revision-0 · fixture-line-120")
            list.performTouchInput { swipeDown(durationMillis = 500) }
            ui.waitForIdle()
            toggle.assertIsOff().assertIsDisplayed()

            // Captured data continues to arrive, but none can replace the held Raw snapshot.
            ui.runOnIdle { current.value = sample(1) }
            list.performScrollToIndex(0)
            see("revision-0 · fixture-line-1")
            ui.onNodeWithText("revision-1", substring = true).assertDoesNotExist()
            ui.onNodeWithText("Copy").assertIsDisplayed().assertIsEnabled()
            ui.onNodeWithText("Save log").assertIsDisplayed().assertIsEnabled()

            toggle.performClick()
            see("revision-1 · fixture-line-120")
            toggle.assertIsOn()
            toggle.performClick()
            ui.runOnIdle {
                current.value = sample(2)
                live.value = false
            }
            ui.waitForIdle()
            toggle.assertDoesNotExist()
            list.performScrollToIndex(0)
            see("revision-2 · fixture-line-1")
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun rawRevisionsDoNotParseAndOnlyTheCurrentVisibleSnapshotCanReturn() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        fun snapshot(id: String) = EngineJob(EngineChange.Build,1L,ExecutionOutput("stdout $id\n","stderr $id\n"))
        val job = mutableStateOf(snapshot("seed"))
        val live = mutableStateOf(true)
        val calls = ConcurrentLinkedQueue<Pair<String,Boolean>>()
        val answer = CompletableDeferred<List<DockerStep>>()
        val lateReturned = AtomicBoolean(false)
        val stale = snapshot("late")
        val newest = snapshot("current")
        val final = snapshot("final")
        val parser: suspend (String,Boolean) -> List<DockerStep> = { text, finished ->
            calls.add(text to finished)
            if (text == stale.combined()) withContext(NonCancellable) {
                answer.await().also { lateReturned.set(true) }
            } else listOf(DockerStep("one",if (finished) "finalized step" else "selected step",
                "Dockerfile","#1","Done","0.1s","expanded detail")) +
                if (text == newest.combined()) listOf(DockerStep("two","second step","Dockerfile","#2","Running","",""))
                else emptyList()
        }
        fun press(label: String) {
            ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun see(label: String) {
            ui.waitUntil(8_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        val allSteps = "1 of 1 reported build steps completed"
        val partial = "1 of 2 reported build steps completed"
        val parsing = "Reading reported build steps…"
        val latestOutput = ui.onNodeWithText("Copy")
        val saveLog = ui.onNodeWithText("Save log")

        try {
            owner.get().setContent {
                LauncherTheme { DockerJobDetails("Fixture",job.value,live.value,parseSteps = parser) {} }
            }
            see(allSteps)
            assertEquals(listOf(snapshot("seed").combined() to false),calls.toList())
            press("Logs")
            see("#1 selected step")
            press("Raw")
            see(snapshot("seed").combined())
            for (revision in 1..4) {
                val update = snapshot(revision.toString())
                ui.runOnIdle { job.value = update }
                see(update.combined())
                latestOutput.assertIsEnabled()
                saveLog.assertIsEnabled()
                assertEquals(1,calls.size)
            }
            ui.runOnIdle { job.value = job.value.copy(result = ExecutionOutput()) }
            ui.waitForIdle()
            latestOutput.assertIsNotEnabled()
            saveLog.assertIsNotEnabled()
            ui.runOnIdle { job.value = newest }
            see(newest.combined())
            assertEquals(1,calls.size)

            press("Steps")
            see("#1 selected step")
            assertEquals(newest.combined() to false,calls.last())
            assertEquals(2,calls.size)
            ui.onNodeWithText("expanded detail").assertDoesNotExist()
            press("#1 selected step")
            see("expanded detail")

            press("Overview")
            see(partial)
            assertEquals(2,calls.size)
            ui.runOnIdle { job.value = stale }
            see(parsing)
            ui.waitUntil(8_000) { calls.size == 3 }
            ui.onNodeWithText(partial).assertDoesNotExist()
            press("Logs")
            press("Raw")
            ui.runOnIdle { job.value = final }
            see(final.combined())
            answer.complete(listOf(DockerStep("retired","retired step","Old","#9","Failed","","")))
            ui.waitUntil(8_000) { lateReturned.get() }
            assertEquals(3,calls.size)
            press("Overview")
            see(allSteps)
            assertEquals(final.combined() to false,calls.last())
            press("Logs")
            press("Steps")
            see("#1 selected step")
            ui.onNodeWithText("#9 retired step").assertDoesNotExist()
            assertEquals(5,calls.size)

            // A live-to-complete change reinterprets the exact same bytes once.
            ui.runOnIdle { live.value = false }
            ui.waitForIdle()
            see("#1 finalized step")
            ui.onNodeWithText("#1 selected step").assertDoesNotExist()
            assertEquals(final.combined() to true,calls.last())
            assertEquals(6,calls.size)
        } finally {
            answer.complete(emptyList())
            owner.pause().stop().destroy()
        }
    }
}
