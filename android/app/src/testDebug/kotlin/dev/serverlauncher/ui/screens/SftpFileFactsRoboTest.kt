package dev.serverlauncher.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.EntryKind
import uniffi.server_launcher_core.RemoteEntry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h640dp-port-mdpi", fontScale = 1.5f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SftpFileFactsRoboTest {
    @get:Rule val ui = createComposeRule()

    @Test fun showsActualModeAndDoesNotFollowALinkForItsFileType() {
        val regular = RemoteEntry("README.MD",EntryKind.FILE,2867uL,null,"644".toUInt(8),1000u,1001u)
        val entry = mutableStateOf(regular)
        ui.setContent { FileMetadataFacts(entry.value,modified = null) }
        ui.onNodeWithText("Type").assertIsDisplayed()
        ui.onNodeWithText("Markdown (by filename)").assertIsDisplayed()
        ui.onNodeWithText("1000 / 1001").assertIsDisplayed()
        ui.onNodeWithText("rw-r--r--").assertIsDisplayed()
        ui.onNodeWithText("Mode 0644").assertIsDisplayed()

        ui.runOnIdle { entry.value = regular.copy(kind = EntryKind.LINK,permissions = null) }
        ui.onNodeWithText("Symbolic link").assertIsDisplayed()
        ui.onNodeWithText("Unavailable").assertIsDisplayed()
        ui.onNodeWithText("Markdown (by filename)").assertDoesNotExist()
        ui.onNodeWithText("rw-r--r--").assertDoesNotExist()
        ui.onNodeWithText("Mode 0644").assertDoesNotExist()
    }
}
