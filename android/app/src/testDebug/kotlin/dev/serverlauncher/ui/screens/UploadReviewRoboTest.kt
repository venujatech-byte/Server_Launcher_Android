package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.AndroidDocument
import dev.serverlauncher.data.DocumentTransfer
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

    @Test fun editableNameSettlesAndCanBeCancelled() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val host = owner.get()
        val a = Actions(go = {},back = {},panel = {},review = {},workspace = "demo",
            save = {},delete = {},unlock = {},trust = { _,_,_ -> },preview = true,identity = {},
            connection = null,covered = false,recent = emptyList(),record = {},integration = null,
            servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},preferences = LauncherPreferences(null),
            lock = {},canRestore = false,restored = {})
        val doc = AndroidDocument(Uri.parse("content://selected.test/document/1"),"example.txt",24uL)
        try {
            host.setContent { LauncherTheme {
                val scope = rememberCoroutineScope()
                val state = remember {
                    FileWorkspace(a,scope,host.contentResolver).apply {
                        review = listOf(DocumentTransfer.Upload("/srv/demo",doc.displayName,doc))
                    }
                }
                state.review?.let { UploadReview(state,"Demo",it) }
            } }
            ui.onNodeWithText("/srv/demo/example.txt").assertExists()
            ui.onNode(hasSetTextAction()).performTextReplacement("next.txt")
            ui.onNodeWithText("/srv/demo/next.txt").assertExists()
            ui.onNodeWithText("Cancel").performClick()
            ui.onNodeWithText("Review upload").assertDoesNotExist()
        } finally { owner.pause().stop().destroy() }
    }
}
