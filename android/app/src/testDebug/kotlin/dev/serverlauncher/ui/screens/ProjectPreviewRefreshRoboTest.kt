package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.atomic.AtomicInteger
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class ProjectPreviewRefreshRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun aListeningPortNeedsAnExactLoopbackObservationBeforeItCanOpenReview() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val port = 5173
        val current = mutableStateOf(ProjectStatus(setOf(port)))
        var reviews = 0
        val label = activity.getString(R.string.project_http_preview)
        try {
            activity.setContent { LauncherTheme { ProjectPreviewEntry(current.value, port) { reviews++ } } }
            ui.onNodeWithText(activity.getString(R.string.project_http_unavailable)).assertIsDisplayed()
            ui.onNode(hasText(label) and hasClickAction()).assertDoesNotExist()
            assertEquals(0, reviews)

            ui.runOnIdle { current.value = ProjectStatus(setOf(port), exactLoopbackPorts = setOf(port)) }
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            ui.runOnIdle { assertEquals(1, reviews); current.value = ProjectStatus() }
            ui.onNode(hasText(label) and hasClickAction()).assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun refreshDiscardsTheTextAndRequiresOneNewReviewWithoutABrowser() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val config = HostConfig("project-preview","Fixture","host.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val info = Remote(config.address,22,config.user,"","","",true,"",pin)
        val route = Connection(Host(config.id,config.name,"Linux","",false,info,config))
        val target = SavedServer("Fixture project",5173u,"srv/fixture","npm run dev")
        val prepared = AtomicInteger()
        val runs = AtomicInteger()
        val reviewedMarkup = "<!doctype html><html><body><h1>Fixture reading</h1><p>fixture body 1</p></body></html>"
        val covered = mutableStateOf(false)
        val peer = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
            override fun prepareProjectPreview(server: SavedServer): ReviewedTask {
                assertEquals(target,server)
                val round = prepared.incrementAndGet()
                return object : ReviewedTask(NoHandle) {
                    override fun preview() = "Fixture GET / on host loopback review $round"
                    override suspend fun run(): TaskResult {
                        assertEquals(round,runs.incrementAndGet())
                        val body = if (round == 1) reviewedMarkup else "fixture body $round"
                        return TaskResult("$body\nHTTP 200\n","",0u,false)
                    }
                }
            }
        }
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = config.id,
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = route,covered = false,recent = emptyList(),record = {},integration = null,
            servers = listOf(target),saveServer = { _,_,_ -> },openServer = {},
            preferences = LauncherPreferences(null),lock = {},canRestore = false,restored = {})
        fun await(text: String) = ui.waitUntil(5_000) { ui.onNodeWithText(text).isDisplayed() }
        fun action(resource: Int) = ui.onNode(hasText(activity.getString(resource)) and hasClickAction())
        try {
            runBlocking { route.load { candidate,expectedPin ->
                assertEquals(config,candidate)
                assertEquals(pin,expectedPin)
                peer
            } }
            activity.setContent { LauncherTheme { ProjectPreview(a.copy(covered = covered.value),"Verified SSH",target) {} } }
            ui.waitForIdle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            await("Fixture GET / on host loopback review 1")
            assertEquals(0,runs.get())
            action(R.string.once).assertIsEnabled().performClick()
            await(reviewedMarkup)
            assertEquals(1,runs.get())
            action(R.string.project_http_reading).assertIsDisplayed().performClick()
            await("Fixture reading")
            ui.onNodeWithText("fixture body 1").assertIsDisplayed()
            ui.onNodeWithText(reviewedMarkup).assertDoesNotExist()
            assertEquals(1,prepared.get())
            assertEquals(1,runs.get())
            assertNull(shadowOf(activity).nextStartedActivity)
            action(R.string.project_http_raw).assertIsDisplayed().performClick()
            await(reviewedMarkup)
            assertEquals(1,runs.get())

            action(R.string.project_http_review_refresh).assertIsEnabled().performClick()
            await("Fixture GET / on host loopback review 2")
            ui.onNodeWithText("fixture body 1").assertDoesNotExist()
            assertEquals(2,prepared.get())
            assertEquals(1,runs.get())
            action(R.string.once).assertIsEnabled().performClick()
            await("fixture body 2")
            ui.onNodeWithText(reviewedMarkup).assertDoesNotExist()
            ui.onNodeWithText(activity.getString(R.string.project_http_reading)).assertDoesNotExist()
            assertEquals(2,runs.get())
            ui.runOnIdle { covered.value = true }
            ui.onNodeWithText("fixture body 2").assertDoesNotExist()
            assertEquals(2,runs.get())
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            route.close()
            try { controller.pause().stop().destroy() }
            finally { if (vault.beginClose(ticket)) vault.closed(ticket) }
        }
    }
}
