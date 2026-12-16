package dev.serverlauncher.data

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Destination
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Route
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.screens.Proot
import dev.serverlauncher.ui.screens.Setup
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Link Termux and review a PRoot guest on a compact phone. Only Android's permission prompt and Termux are fakes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
internal class TermuxSetupRoboTest : TermuxFixture() {
    @get:Rule val ui = createEmptyComposeRule()

    private fun actions() = Actions(
        go = {}, back = {}, panel = {}, review = {}, workspace = "phone",
        save = {}, delete = {}, unlock = {}, trust = { _, _, _ -> }, preview = false, identity = {},
        connection = null, covered = false, recent = emptyList(), record = {}, integration = integration,
        servers = emptyList(), saveServer = { _, _, _ -> }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
    )

    @Test fun aDeniedGuestRefreshExplainsThisTransitionOnly() = withHostCore {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val show = mutableStateOf(true)
        val reason = "Termux blocked external commands"
        try {
            owner.get().setContent {
                LauncherTheme {
                    if (show.value) Destination(Route(Page.Proot, Page.More), actions(), null, integration.linked, 0, null)
                }
            }
            ui.onAllNodesWithText("Refresh").onLast().performClick()
            ui.waitForIdle()
            assertEquals(1, fake.starts)
            respond(refusal().apply { putString("errmsg", "Error: $policy\nPrivate file path") })
            ui.waitForIdle()
            assertFalse(integration.linked)
            ui.onNodeWithText("Check access").assertIsDisplayed()
            ui.onNodeWithText(reason, substring = true).assertIsDisplayed()
            ui.onNodeWithText("Private file path", substring = true).assertDoesNotExist()
            ui.runOnIdle { show.value = false }
            ui.waitForIdle()
            ui.runOnIdle { show.value = true }
            ui.onNodeWithText(reason, substring = true).assertDoesNotExist()
            assertEquals(1, fake.starts)
            ui.onNodeWithText("Check access").performClick()
            ui.waitForIdle()
            assertEquals(2, fake.starts)
            respond(data("launcher-ok\n"))
            ui.waitForIdle()
            assertTrue(integration.linked)
            assertNull(integration.profileError)
            ui.onNodeWithText(reason, substring = true).assertDoesNotExist()
            assertEquals(2, fake.starts)
        } finally { owner.pause().stop().destroy() }
    }

    private fun launchableTermux(): ComponentName = ComponentName(TERMUX_PACKAGE, "com.termux.app.TermuxActivity").also {
        shadowOf(fake.packageManager).apply {
            addActivityIfNotPresent(it)
            addIntentFilterForActivity(it, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            })
        }
    }

    @Test fun aReviewedGuestOpensTermuxOnlyAfterExplicitActivityTap() = withHostCore {
        val launcher = launchableTermux()
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            owner.get().setContent { LauncherTheme { Proot(actions(), null) } }
            ui.onAllNodesWithText("Refresh").onLast().performClick()
            ui.waitForIdle()
            assertEquals(1, fake.starts)
            respond(data("ubuntu\n"))
            ui.onNodeWithText("ubuntu").performScrollTo().performClick()
            ui.onNodeWithText("Open Linux shell").performClick()
            ui.onNodeWithText("Run once").performClick()
            ui.waitForIdle()
            assertEquals(2, fake.starts)
            assertEquals("2", fake.sent.last().getStringExtra("com.termux.RUN_COMMAND_SESSION_ACTION"))
            assertTrue(fake.activityStarts.isEmpty())
            ui.onNodeWithText("Request sent to Termux").assertIsDisplayed()
            ui.onNodeWithText("Open Termux").performClick()
            ui.waitForIdle()
            assertEquals(listOf(launcher), fake.activityStarts)
            assertEquals(2, fake.starts)
            ui.onNodeWithText("Request sent to Termux").assertDoesNotExist()

            ui.onNodeWithText("Open Linux shell").performClick()
            ui.onNodeWithText("Run once").performClick()
            ui.onNodeWithText("Request sent to Termux").assertIsDisplayed()
            owner.pause()
            owner.resume()
            ui.waitForIdle()
            ui.onNodeWithText("Request sent to Termux").assertDoesNotExist()
            assertEquals(listOf(launcher), fake.activityStarts)
            assertEquals(3, fake.starts)
        } finally { owner.pause().stop().destroy() }
    }

    @Test @Config(fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun checkAccessShowsTheFailureAndSetupStepsStayInServerLauncher() = withHostCore {
        integration.disconnect()
        val launcher = launchableTermux()
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            owner.get().setContent { LauncherTheme { Setup(actions(), false) } }
            ui.onNodeWithText("Commands run with Termux", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Confirm these choices").assertIsNotDisplayed()
            ui.onNodeWithText("Check access").assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertEquals(1, fake.starts)
            respond(refusal())
            ui.mainClock.advanceTimeBy(1_000)
            ui.waitForIdle()
            ui.onNodeWithText("Termux blocked external commands", substring = true).assertIsDisplayed()
            assertFalse(integration.linked)
            val show = ui.onNode(hasText("Show setup steps") and hasClickAction())
            show.performScrollTo().assertIsDisplayed().performClick()
            ui.waitForIdle()
            ui.onNodeWithText("In Termux, edit one file.", substring = true).assertIsDisplayed().assertIsFocused()
            ui.onNodeWithText("nano ~/.termux/termux.properties", useUnmergedTree = true).assertIsDisplayed()
            assertTrue(fake.activityStarts.isEmpty())
            assertEquals(1, fake.starts)
            ui.onNode(hasText("Open Termux 0.118.3") and hasClickAction()).performScrollTo().performClick()
            ui.waitForIdle()
            assertEquals(listOf(launcher), fake.activityStarts)
            assertEquals(1, fake.starts)
        } finally { owner.pause().stop().destroy() }
    }

    private fun whole(node: SemanticsNodeInteraction, minLines: Int = 2) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val text = layouts.single()
        assertTrue(text.size.width > 0 && text.lineCount >= minLines)
        assertFalse(text.hasVisualOverflow)
        assertFalse(text.isLineEllipsized(text.lineCount - 1))
    }

    private fun missingFile() = data("").apply {
        putInt("err", 150); remove("exitCode"); putString("errmsg", "Private file path")
    }

    @Test fun denialInterruptedAndLateChecksNeedFreshConsent() = withHostCore {
        integration.disconnect()
        integration.retire()
        fake.granted = false
        var code: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                         input: I, options: ActivityOptionsCompat?) {
                assertTrue(contract is ActivityResultContracts.RequestPermission)
                assertEquals(PERMISSION, input)
                assertNull(code)
                code = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        var linked = 0
        fun grant(yes: Boolean) {
            ui.onNode(hasText("Grant command access") and hasText("In Android settings for Server Launcher."))
                .performScrollTo().performClick()
            owner.pause()
            fake.granted = yes
            val result = if (yes) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            val reply = Intent().putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS, arrayOf(PERMISSION))
                .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS, intArrayOf(result))
            assertTrue(registry.dispatchResult(requireNotNull(code), Activity.RESULT_OK, reply))
            code = null
            owner.resume()
            ui.waitForIdle()
            assertEquals(yes, integration.allowed)
            assertEquals(0, fake.starts)
        }
        fun probe(expected: Int) {
            ui.onNodeWithText("Check access").performClick()
            ui.waitForIdle()
            assertEquals(expected, fake.starts)
            val sent = fake.sent.last()
            assertEquals(TERMUX_BIN + "echo", sent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertArrayEquals(arrayOf("launcher-ok"), sent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS"))
            assertTrue(sent.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false))
            assertFalse(integration.linked)
            assertEquals(0, linked)
        }
        try {
            owner.get().setContent {
                CompositionLocalProvider(LocalContext provides fake) { integration = rememberTermux() }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    LauncherTheme { Setup(actions(), false) { linked++ } }
                }
            }
            ui.onNodeWithText("Open Termux 0.118.3").performScrollTo().assertIsDisplayed()
            val precedence = ui.onNodeWithText("If both exist, the first takes priority", substring = true,
                useUnmergedTree = true)
            whole(precedence.performScrollTo().assertIsDisplayed())
            for (literal in listOf("nano ~/.termux/termux.properties", "nano ~/.config/termux/termux.properties",
                "allow-external-apps=true", "termux-reload-settings")) {
                whole(ui.onNodeWithText(literal, useUnmergedTree = true).performScrollTo().assertIsDisplayed(), 1)
            }
            assertEquals(0, fake.starts)
            grant(false)
            ui.onNodeWithText("Additional permissions", substring = true).performScrollTo().assertIsDisplayed()
            grant(true)
            probe(1)
            respond(refusal())
            ui.onNodeWithText("Termux blocked external commands", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("RunCommandService", substring = true).assertDoesNotExist()
            probe(2)
            respond(missingFile())
            ui.onNodeWithText("may still need first-time setup", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("\"\$PREFIX/bin/echo\" launcher-ok", substring = true).assertExists()
            ui.onNodeWithText("Private file path", substring = true).assertDoesNotExist()
            probe(3)
            respond(data("", 150)) // A normal exit code is not Termux's missing-file service error.
            ui.onNodeWithText("The test failed.", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("may still need first-time setup", substring = true).assertDoesNotExist()
            probe(4)
            owner.pause().resume()
            deliver(data("launcher-ok\n"))
            ui.onNodeWithText("Check interrupted", substring = true).performScrollTo().assertIsDisplayed()
            probe(5)
            deliver(data("launcher-ok\n"), index = 3)
            ui.waitForIdle()
            assertFalse(integration.linked)
            respond(data("launcher-ok\n"))
            ui.waitForIdle()
            assertTrue(integration.linked)
            assertEquals(1, linked)
            assertEquals(5, fake.starts)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun refreshNeverUsesACatalogAndLongGuestsAreDistinctBeforeApproval() = withHostCore {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val blocked = listOf("b".repeat(251), "c".repeat(255))
        val common = "a".repeat(249)
        val first = common + "0"
        val second = common + "1"
        fun refresh(reply: Bundle) {
            ui.onAllNodesWithText("Refresh").onLast().performClick()
            ui.waitForIdle()
            val sent = fake.sent.last()
            assertEquals(TERMUX_BIN + "proot-distro", sent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertArrayEquals(arrayOf("list", "--quiet"), sent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS"))
            respond(reply)
            ui.waitForIdle()
        }
        try {
            owner.get().setContent { LauncherTheme { Proot(actions(), null) } }
            refresh(missingFile())
            val missing = ui.onNodeWithText("missing file before listing guests", substring = true)
            missing.assertExists()
            ui.onNodeWithText("Private file path", substring = true).assertDoesNotExist()
            assertTrue(integration.linked)
            refresh(data("ubuntu\n", 150)) // Process exit 150 is not a pre-start error.
            missing.assertDoesNotExist()
            assertTrue(integration.profiles.isEmpty())
            ui.onNodeWithText("Could not read a complete list", substring = true).assertExists()
            refresh(data(""))
            ui.onNodeWithText("Back up your guest", substring = true).assertExists()
            refresh(data((listOf(first, second) + blocked).joinToString("\n")))
            assertEquals(listOf(first, second), integration.profiles)
            ui.onAllNodesWithText("Name too long to launch safely", substring = true).assertCountEquals(2)
            for (name in blocked) {
                val row = ui.onNodeWithText(name, useUnmergedTree = true)
                whole(row)
                ui.onAllNodes(hasText(name) and hasClickAction()).assertCountEquals(0)
                integration.selectProfile(name)
                assertNull(integration.selectedProfile)
            }
            whole(ui.onNodeWithText(first, useUnmergedTree = true))
            whole(ui.onNodeWithText(second, useUnmergedTree = true))
            ui.onNodeWithText(second).performScrollTo().performClick()
            ui.waitForIdle()
            integration.selectProfile(blocked.first())
            assertEquals(second, integration.selectedProfile)
            whole(ui.onAllNodesWithText(second, useUnmergedTree = true).onFirst())
            ui.onNodeWithText("Open Linux shell").performClick()
            whole(ui.onNode(hasText("login $second --user root", substring = true) and
                hasAnyAncestor(isDialog()), useUnmergedTree = true))
            ui.onNodeWithText("Cancel").performClick()
            ui.waitForIdle()
            assertEquals("Only the four requested list checks", 4, fake.starts)
        } finally { owner.pause().stop().destroy() }
    }
}
