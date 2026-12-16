package dev.serverlauncher.data

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.screens.Setup
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Link Termux on a compact phone. Only Android's permission prompt and Termux are fakes. */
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
            grant(false)
            ui.onNodeWithText("Additional permissions", substring = true).performScrollTo().assertIsDisplayed()
            grant(true)
            probe(1)
            respond(refusal())
            ui.onNodeWithText("Termux blocked external commands", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("RunCommandService", substring = true).assertDoesNotExist()
            probe(2)
            respond(data("").apply {
                putInt("err", 150); remove("exitCode"); putString("errmsg", "Private file path")
            })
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
}
