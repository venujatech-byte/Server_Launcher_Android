package dev.serverlauncher

import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.screens.DockerJobDetails
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.Session

/** Actual debug entry, preview data and host Rust. No account, server, or device required. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class EntryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val key = "uniffi.component.server_launcher_core.libraryOverride"
    private var previous: String? = null

    @Before fun bind() {
        previous = System.getProperty(key)
        val path = System.getenv("LAUNCHER_HOST_CORE")
        Assume.assumeTrue("Optional host UniFFI test", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        System.setProperty(key, library.absolutePath)
    }

    @After fun unbind() {
        previous?.let { System.setProperty(key, it) } ?: System.clearProperty(key)
    }

    private fun press(text: String) {
        ui.onNode(hasText(text) and hasClickAction()).performClick()
        ui.waitForIdle()
    }

    @Test fun previewLaunchCanReviewButNeverPublishARecipe() {
        val intent = Intent().putExtra("preview", true)
        val owner = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        try {
            ui.onAllNodesWithText("Atlas").onFirst().assertIsDisplayed()
            press("Docker")
            press("Dockerize a project")
            press("Review files")
            ui.onNodeWithText("RUN npm ci", substring = true).assertExists()
            press("compose.yaml")
            ui.onNodeWithText("127.0.0.1:8080:80", substring = true).assertExists()
            ui.onNodeWithText("Review on SSH").assertIsNotEnabled()
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun dockerHistoryDoesNotFollowAnOldConnectionIntoANewSession() {
        val connection = Connection(Host("sample", "Fixture", "Linux", "", true))
        fun session() = object : Session(NoHandle) {
            override fun retire() {}
            override fun connected() = true
        }
        // Keep the production setter private. These synthetic handles cannot open sockets.
        val attach = Connection::class.java.getDeclaredMethod("setSession", Session::class.java)
        attach.isAccessible = true
        val old = session()
        val job = EngineJob(EngineChange.Build, 1L, ExecutionOutput("sample"))
        attach.invoke(connection, old)
        Assert.assertTrue(connection.updateDockerJobs(old, job))
        Assert.assertEquals(listOf(job), connection.dockerJobs)
        connection.close()
        Assert.assertTrue(connection.dockerJobs.isEmpty())
        val current = session()
        attach.invoke(connection, current)
        Assert.assertFalse(connection.updateDockerJobs(old, job))
        Assert.assertTrue(connection.updateDockerJobs(current, job))
        Assert.assertFalse(connection.updateDockerJobs(old, null))
        Assert.assertEquals(listOf(job), connection.dockerJobs)
        Assert.assertTrue(connection.updateDockerJobs(current, null))
        Assert.assertTrue(connection.dockerJobs.isEmpty())
        connection.close()
    }

    @Test fun partialBuildRecordsRemainInRawButDoNotCountAsSteps() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val stream = "#70 DONE 0.1s\n#1 [1/2] FROM base\n#1 CACHED\n#71 [2/2] RUN incom"
        val job = EngineJob(EngineChange.Build, 1L, ExecutionOutput(stderr = stream, truncated = true))
        try {
            owner.get().setContent { LauncherTheme { DockerJobDetails("Fixture", job, live = true) {} } }
            val reported = hasText("1 of 1 reported build steps completed")
            ui.waitUntil(5_000) { ui.onAllNodes(reported).fetchSemanticsNodes().isNotEmpty() }
            press("Logs")
            val confirmed = hasText("FROM base", substring = true) and hasClickAction()
            ui.waitUntil(5_000) { ui.onAllNodes(confirmed).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(confirmed).assertExists()
            ui.onNode(hasText("RUN incom", substring = true)).assertDoesNotExist()
            press("Raw")
            ui.onNode(hasText(stream)).assertExists()
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun buildOutputIsCollapsedUntilItsStepIsChosen() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val stream = "#1 [internal] load Dockerfile\n#1 DONE 0.1s\n#2 [builder 2/4] RUN npm ci\n#2 0.5 downloading\n#2 CACHED\n"
        val job = EngineJob(EngineChange.Build, 1L, ExecutionOutput(stream, exitCode = 0))
        try {
            owner.get().setContent { LauncherTheme { DockerJobDetails("Fixture", job) {} } }
            val progress = hasText("2 of 2 reported build steps completed")
            ui.waitUntil(5_000) { ui.onAllNodes(progress).fetchSemanticsNodes().isNotEmpty() }
            Assert.assertTrue(owner.get().window.attributes.flags and FLAG_SECURE != 0)
            press("Logs")
            val output = hasText("downloading", substring = true)
            ui.onNode(output).assertDoesNotExist()
            ui.onNode(hasText("RUN npm ci", substring = true) and hasClickAction()).performClick()
            ui.onNode(output).assertExists()
            press("Raw")
            ui.onNode(hasText("#1 DONE", substring = true)).assertExists()
        } finally { owner.pause().stop().destroy() }
    }
}
