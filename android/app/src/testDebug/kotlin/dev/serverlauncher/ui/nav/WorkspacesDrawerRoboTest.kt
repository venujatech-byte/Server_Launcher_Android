package dev.serverlauncher.ui.nav

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.HostConfig

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36],qualifiers = "en-rUS-w320dp-h740dp-port-mdpi",fontScale = 1.5f)
class WorkspacesDrawerRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun narrowDrawerKeepsOneLineAddressesAndSeparatesPortStatusFromSshLogin() {
        val ctrl = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val short = "192.0.2.1"
        val long = "very-long-documentation-only-address.testing-the-drawer.example.invalid"
        fun fixture(id: String, name: String, address: String, online: Boolean = false) =
            Host(id,name,"","",online,config = HostConfig(id,name,address,22u,"tester","",true,false,30u,true))
        val hosts = listOf(fixture("short","Short address",short),fixture("long","Long address",long),
            fixture("connected","Connected host","192.0.2.3",online = true))
        val active = mutableStateOf("connected")
        val sample = mutableStateOf(WorkspaceReachability.Unknown)
        val open = mutableStateOf(true)
        var chose: String? = null

        fun row(name: String) = ui.onNode(hasText(name) and hasClickAction())
        fun status(name: String, expected: String) = row(name).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,expected))
        fun layout(address: String): TextLayoutResult {
            val node = ui.onNodeWithText(address,useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            val result = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(result)) }
            return result.single()
        }

        try {
            ctrl.get().setContent {
                LauncherTheme {
                    Box(Modifier.fillMaxWidth(.75f)) {
                        Workspaces(open.value,hosts,active.value,false,emptyList(),{},{},{},
                            reachability = { if (it.id == "short") sample.value else WorkspaceReachability.Unreachable }) {
                            chose = it
                            active.value = it
                        }
                    }
                }
            }
            val normal = layout(short)
            assertEquals(1,normal.lineCount)
            assertFalse(normal.isLineEllipsized(0))
            status("Short address","Not checked")
            ui.onNodeWithText("Not checked").assertDoesNotExist()

            val constrained = layout(long)
            assertEquals(1,constrained.lineCount)
            assertTrue(constrained.isLineEllipsized(0))
            row("Long address").assert(hasText(long))
            status("Long address","SSH port not reachable")
            row("Connected host").performScrollTo().assertIsSelected()
            status("Connected host","SSH connected")

            ui.runOnIdle { sample.value = WorkspaceReachability.Checking }
            row("Short address").performScrollTo()
            status("Short address","Checking SSH port")
            ui.runOnIdle { sample.value = WorkspaceReachability.Reachable }
            status("Short address","SSH port reachable. Not signed in.")
            row("Short address").performClick()
            assertEquals("short",chose)
            row("Short address").assertIsSelected()

            ui.runOnIdle { open.value = false }
            status("Short address","Not checked")
        } finally {
            ctrl.pause().stop().destroy()
        }
    }
}
