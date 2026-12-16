package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.runBlocking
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
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProcessIoRateRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Review(val label: String) : ProcessIoReview(NoHandle) {
        var measures = 0
        var pending: Continuation<ProcessIoSample>? = null
        override fun identity() = "$label\nPID 731"
        override suspend fun measure(): ProcessIoSample {
            measures++
            return suspendCoroutine { pending = it }
        }
        fun reply(rate: String) {
            val next = checkNotNull(pending)
            pending = null
            next.resume(ProcessIoSample(rate, "8 KiB/s", 1010u))
        }
    }

    private class Peer : Session(NoHandle) {
        val selected = mutableListOf<String>()
        var pending: Continuation<ProcessIoReview>? = null
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Test", 0uL, null, null, 1uL)
        // Non-cancellable fixtures exercise a native completion returned after losing ownership.
        override suspend fun prepareProcessIoRate(selectedPid: String): ProcessIoReview {
            selected += selectedPid
            return suspendCoroutine { pending = it }
        }
        fun reply(review: Review) {
            val next = checkNotNull(pending)
            pending = null
            next.resume(review)
        }
    }

    @Test fun explicitReviewMeasuresOnceAndLosingFocusOrOwnerRejectsLateResults() {
        val host = HostConfig("process-fixture", "Test host", "host.invalid", 22u, "tester", "", true, false, 30u, true)
        val pin = "SHA256:" + "A".repeat(43)
        val info = Remote(host.address, 22, host.user, "", "", "", true, "", pin)
        fun route(peer: Peer) = Connection(Host(host.id, host.name, "", "", false, info, host)).also {
            runBlocking { it.load(refresh = true) { _, _ -> peer } }
        }
        val first = Peer()
        val second = Peer()
        val old = route(first)
        val replacement = route(second)
        fun actions(connection: Connection) = Actions(go = {}, back = {}, panel = {}, review = {},
            workspace = host.id, save = {}, delete = {}, unlock = { error("Unexpected unlock") },
            trust = { _, _, _ -> error("Unexpected trust change") }, preview = false, identity = {},
            connection = connection, covered = false, recent = emptyList(), record = {}, integration = null,
            servers = emptyList(), saveServer = { _, _, _ -> }, openServer = {},
            preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {})
        val owner = mutableStateOf(actions(old))
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val staleReview = Review("Late identity")
        val ready = Review("Selected identity")
        val staleSample = Review("Previous owner")
        val value = "Read 128 KiB/s · Write 8 KiB/s · accounted storage I/O over 1010 ms"
        val lateValue = "Read 999 KiB/s · Write 8 KiB/s · accounted storage I/O over 1010 ms"
        val reviewButton = ui.onNode(hasText("Review I/O rate") and hasClickAction())
        val measureButton = ui.onNode(hasText("Measure once") and hasClickAction())
        fun focus(focused: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        try {
            activity.setContent { LauncherTheme { ProcessIoRate(owner.value, "731") } }
            focus(true)
            reviewButton.assertIsDisplayed()
            assertTrue(first.selected.isEmpty())

            reviewButton.performClick()
            ui.waitForIdle()
            assertEquals(listOf("731"), first.selected)
            measureButton.assertDoesNotExist()
            focus(false)
            focus(true)
            ui.runOnIdle { first.reply(staleReview) }
            ui.waitForIdle()
            assertTrue(staleReview.uniffiIsDestroyed)
            assertEquals(0, staleReview.measures)
            ui.onNodeWithText(staleReview.identity()).assertDoesNotExist()
            assertEquals(listOf("731"), first.selected)

            reviewButton.performClick()
            ui.runOnIdle { first.reply(ready) }
            ui.onNodeWithText(ready.identity()).assertIsDisplayed()
            assertEquals(0, ready.measures)
            measureButton.performClick()
            ui.waitForIdle()
            measureButton.assertDoesNotExist()
            assertEquals(1, ready.measures)
            ui.runOnIdle { ready.reply("128 KiB/s") }
            ui.onNodeWithText(value).assertIsDisplayed()
            assertTrue(ready.uniffiIsDestroyed)

            reviewButton.performClick()
            ui.runOnIdle { first.reply(staleSample) }
            ui.onNodeWithText(value).assertDoesNotExist()
            measureButton.performClick()
            ui.waitForIdle()
            assertEquals(1, staleSample.measures)
            // Same workspace, PID and pin, but not the same verified session.
            ui.runOnIdle { owner.value = actions(replacement) }
            ui.waitForIdle()
            ui.runOnIdle { staleSample.reply("999 KiB/s") }
            reviewButton.assertIsDisplayed()
            measureButton.assertDoesNotExist()
            ui.onNodeWithText(lateValue).assertDoesNotExist()
            assertTrue(staleSample.uniffiIsDestroyed)
            assertEquals(1, staleSample.measures)
            assertEquals(listOf("731", "731", "731"), first.selected)
            assertTrue(second.selected.isEmpty())
        } finally {
            controller.pause().stop().destroy()
            if (first.pending != null) first.reply(Review("Discarded"))
            for (review in listOf(ready, staleSample)) if (review.pending != null) review.reply("0 B/s")
            old.close()
            replacement.close()
        }
    }
}
