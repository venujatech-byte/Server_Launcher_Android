package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.buildStepTranscript
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.DockerStep

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerLiveStepsRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun previousExpandedRowsStayAnchoredOnlyInsideTheSameForegroundSteps() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val identity = Any()
        val live = mutableStateOf(true)
        fun snapshot(label: String): EngineJob {
            val clipped = label == "first"
            return EngineJob(EngineChange.Build, 1L,
                ExecutionOutput(if (clipped) "unknown prefix\n$label\n" else "$label\n", truncated = clipped))
        }
        val current = mutableStateOf(snapshot("first"))
        fun rows(label: String) = (1..16).map { number ->
            val child = when {
                number == 12 -> "$label detail"
                number == 11 && label == "header filled" -> "newly captured matching child"
                else -> ""
            }
            DockerStep("step$number", if (number == 12) "$label step" else "[$label] Fixture $number",
                "Dockerfile", "#$number", "Done", "", child)
        }
        val delays = listOf("superseded", "before overview", "before raw", "raw latest", "before cover",
            "before final").associateWith { CompletableDeferred<List<DockerStep>>() }
        val calls = ConcurrentLinkedQueue<Pair<String, Boolean>>()
        val completed = ConcurrentLinkedQueue<String>()
        val parser: suspend (String, Boolean) -> List<DockerStep> = { text, finished ->
            calls.add(text to finished)
            val label = text.removeSuffix("\n")
            val delayed = if (finished) null else delays[label]
            if (delayed == null) rows(if (finished) "final" else label)
            else withContext(NonCancellable) { delayed.await().also { completed.add(label) } }
        }
        val updating = "Showing previous steps while updating…"
        val pending = "Reading reported build steps…"
        val counts = "16 of 16 reported build steps completed"
        val list = ui.onNode(hasScrollToIndexAction())
        fun see(text: String) {
            ui.waitUntil(8_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(text).assertIsDisplayed()
        }
        fun tap(text: String) {
            ui.onNode(hasText(text) and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        fun change(label: String) {
            ui.runOnIdle { current.value = snapshot(label) }
            ui.waitForIdle()
        }
        fun waitForParse(label: String, finished: Boolean = false) {
            val expected = snapshot(label).buildStepTranscript(live = !finished) to finished
            try {
                ui.waitUntil(8_000) {
                    // The real parser is dispatched from a Compose effect. Drive
                    // the paused Robolectric main loop before polling its queue.
                    shadowOf(Looper.getMainLooper()).idle()
                    ui.onAllNodes(hasText(pending) or hasText(updating)).fetchSemanticsNodes()
                    calls.contains(expected)
                }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("Expected parser call $expected; observed ${calls.toList()}", failure)
            }
        }
        fun releaseLate(label: String) {
            delays.getValue(label).complete(rows("retired"))
            ui.waitUntil(8_000) { completed.contains(label) }
        }
        fun scrollToPublished(label: String, text: String) {
            // A parsed callback has not necessarily been committed to Compose.
            // Any visible row for this revision, even a filler, proves admission
            // without assuming the requested LazyColumn row is already composed.
            val marker = hasText("[$label] Fixture ", substring = true) or
                hasText("#12 $label step") or hasText("$label detail")
            try {
                ui.waitUntil(8_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    ui.onAllNodes(marker).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("Compose never published rows for $label; parser calls: ${calls.toList()}", failure)
            }
            list.performScrollToNode(hasText(text))
        }
        fun assertAction(text: String, label: Int) {
            val node = ui.onNode(hasText(text) and hasClickAction()).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(activity.get().getString(label),node.config[SemanticsActions.OnClick].label)
        }
        fun openStep(label: String) {
            scrollToPublished(label, "#12 $label step")
            tap("#12 $label step")
            list.performScrollToNode(hasText("$label detail"))
            see("$label detail")
        }

        try {
            activity.get().setContent {
                LauncherTheme {
                    DockerJobDetails("Fixture", current.value, live.value, liveOwner = identity, parseSteps = parser) {}
                }
            }
            see(counts)
            tap("Logs")
            val noChild = activity.get().getString(R.string.engine_step_no_lines)
            see(activity.get().getString(R.string.execution_limit))
            val header = "#11 [first] Fixture 11"
            scrollToPublished("first",header)
            assertAction(header,R.string.engine_expand_step)
            ui.onNodeWithText(noChild).assertDoesNotExist()
            tap(header)
            list.performScrollToNode(hasText(noChild))
            see(noChild)
            scrollToPublished("first",header)
            assertAction(header,R.string.engine_collapse_step)

            change("header filled")
            scrollToPublished("header filled","newly captured matching child")
            see("newly captured matching child")
            ui.onNodeWithText(noChild).assertDoesNotExist()
            scrollToPublished("header filled","#12 header filled step")
            assertAction("#12 header filled step",R.string.engine_expand_step)
            ui.onNodeWithText("header filled detail").assertDoesNotExist()
            scrollToPublished("header filled","#11 [header filled] Fixture 11")
            assertAction("#11 [header filled] Fixture 11",R.string.engine_collapse_step)
            tap("#11 [header filled] Fixture 11")
            change("first")
            openStep("first")
            change("superseded")
            waitForParse("superseded")
            see(updating)
            see("first detail") // No scroll call between revision and this assertion.
            change("newest")
            see("newest detail") // Same expanded step and scroll anchor across the result.
            releaseLate("superseded")
            ui.onNodeWithText("retired detail").assertDoesNotExist()
            ui.onNodeWithText(updating).assertDoesNotExist()

            change("before overview")
            waitForParse("before overview")
            see(updating)
            tap("Overview")
            see(pending)
            ui.onNodeWithText(counts).assertDoesNotExist()
            tap("Logs")
            see(pending)
            ui.onNodeWithText(updating).assertDoesNotExist()
            change("after overview")
            releaseLate("before overview")
            scrollToPublished("after overview", "after overview detail")
            see("after overview detail")

            change("before raw")
            waitForParse("before raw")
            see(updating)
            tap("Raw")
            val rawStart = calls.size
            change("raw latest")
            see("raw latest\n")
            releaseLate("before raw")
            assertEquals(rawStart, calls.size)
            tap("Steps")
            waitForParse("raw latest")
            see(pending)
            ui.onNodeWithText(updating).assertDoesNotExist()
            delays.getValue("raw latest").complete(rows("back from raw"))
            scrollToPublished("back from raw", "back from raw detail")
            see("back from raw detail")

            change("before cover")
            waitForParse("before cover")
            see(updating)
            activity.pause().stop()
            activity.restart().start().resume().visible()
            see(pending)
            ui.onNodeWithText(updating).assertDoesNotExist()
            change("resumed")
            releaseLate("before cover")
            scrollToPublished("resumed", "resumed detail")
            see("resumed detail")

            change("before final")
            waitForParse("before final")
            see(updating)
            ui.runOnIdle { live.value = false }
            waitForParse("before final", finished = true)
            scrollToPublished("final", "#12 final step")
            see("#12 final step")
            assertAction("#12 final step",R.string.engine_expand_step)
            ui.onNodeWithText("final detail").assertDoesNotExist()
            openStep("final")
            releaseLate("before final")
            ui.onNodeWithText(updating).assertDoesNotExist()
            ui.onNodeWithText("#12 retired step").assertDoesNotExist()
        } finally {
            delays.values.forEach { it.complete(emptyList()) }
            activity.pause().stop().destroy()
        }
    }
}
