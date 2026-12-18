package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class UploadReviewRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun editableNameSettlesAndCanBeCancelled() = review(1f)
    @Test @Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi") fun compactLargeText() = review(1.5f)
    @Test @Config(qualifiers = "en-rUS-w760dp-h810dp-port-mdpi") fun tablet() = review(1.3f)

    private fun review(scale: Float) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val host = owner.get()
        Robolectric.setupContentProvider(FilePickerUiRoboTest.Docs::class.java,"selected.test")
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = "demo",
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = false,identity = {},
            connection = null,covered = false,recent = emptyList(),record = {},integration = null,
            servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},preferences = LauncherPreferences(null),
            lock = {},canRestore = false,restored = {})
        val uri = Uri.parse("content://selected.test/document/1")
        val inert = uniffi.server_launcher_core.Session(uniffi.server_launcher_core.NoHandle)
        try {
            host.setContent { LauncherTheme {
                val scope = rememberCoroutineScope()
                val state = remember { FileWorkspace(a,scope,host.contentResolver) }
                LaunchedEffect(state) { state.reviewUpload("/srv/demo",listOf(uri)) }
                CompositionLocalProvider(LocalDensity provides Density(1f,scale)) {
                    state.uploadReview?.let { UploadReview(state,"Demo",it,inert) }
                }
            } }
            ui.waitUntil(5_000) { ui.onAllNodesWithText("/srv/demo/example.txt").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("/srv/demo/example.txt").assertExists()
            ui.onNode(hasText("Upload") and hasClickAction()).assertIsNotEnabled()
            val next = "customer-" + "archive".repeat(15) + ".txt"
            ui.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed().performTextReplacement(next)
            ui.onNodeWithText("/srv/demo/"+next).assertExists()
            ui.onNodeWithText("Cancel").assertIsDisplayed().performClick()
            ui.onNodeWithText("Review upload").assertDoesNotExist()
        } finally { inert.close(); owner.pause().stop().destroy() }
    }
}
