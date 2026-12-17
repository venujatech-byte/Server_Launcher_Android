package dev.serverlauncher.data

import android.content.ComponentName
import android.os.Looper
import java.time.Duration
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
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
import uniffi.server_launcher_core.Workspaces

/** Actual post-vault navigation: both activity and destination must resume before the probe. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
internal class TermuxShellRoboTest : TermuxFixture() {
    @get:Rule val ui = createEmptyComposeRule()

    // Do not pause a pre-authorized activity: a resume can hide a broken route transition.
    @Test fun authorizedRouteChecksAccessWithoutLeavingTheActivity() = link(grant = false)
    @Test fun freshRouteChecksAccessOnlyAfterPermissionReturns() = link(grant = true)
    @Test fun dispatchRefusalsAndLateReplyAreDistinctOnTheActualSetupRoute() =
        link(grant = false, refusals = true)

    private fun link(grant: Boolean, refusals: Boolean = false) = withHostCore {
        integration.disconnect()
        integration.retire()
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        activity.enableEdgeToEdge()
        fake = CapturingTermuxContext(activity).apply { granted = !grant }
        install()
        var pending: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                         input: I, options: ActivityOptionsCompat?) {
                assertTrue(contract is ActivityResultContracts.RequestPermission)
                assertEquals(PERMISSION, input)
                assertNull(pending)
                pending = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        try {
            val phone = Workspaces(hosts = emptyList(), active = "phone", recent = emptyList(),
                servers = emptyList(), identities = emptyMap(), pins = emptyMap())
            val prefs = LauncherPreferences(null).apply { startup(Page.Home, connect = false, check = false) }
            activity.setContent {
                CompositionLocalProvider(LocalContext provides fake, LocalActivityResultRegistryOwner provides caller) {
                    Shell(emptyList(), linked = false, initial = phone, preferences = prefs)
                }
            }
            settle()
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            settle()
            ui.onNode(hasText(activity.getString(R.string.phone)) and hasClickAction() and visible)
                .assertIsDisplayed().performClick()
            settle()
            val title = activity.getString(R.string.link_termux)
            ui.onNodeWithContentDescription(title).assertIsDisplayed().performClick()
            settle()
            ui.onNode(hasText(title) and heading).assertIsDisplayed()
            fun grantCommandAccess() {
                ui.onNode(hasText(activity.getString(R.string.grant)) and hasText(activity.getString(R.string.only_app)))
                    .performScrollTo().assertIsDisplayed().performClick()
                owner.pause()
                fake.granted = true
                assertTrue(registry.dispatchResult(requireNotNull(pending), true))
                pending = null
                owner.resume()
                settle()
            }
            if (grant) grantCommandAccess()
            val settings = fake.getSharedPreferences("integration", 0)
            assertFalse(settings.contains("linkedInstall"))
            assertEquals(0, fake.starts)
            fun checkAccess() {
                val previous = fake.starts
                ui.onNodeWithText(activity.getString(R.string.check_access))
                    .assertIsDisplayed().assertIsEnabled().performClick()
                ui.waitForIdle()
                assertEquals("One explicit service dispatch", previous + 1, fake.starts)
            }
            fun expectFailure(reason: Int) {
                settle()
                ui.onNodeWithText(activity.getString(reason)).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("Synthetic", substring = true).assertDoesNotExist()
                assertFalse(settings.contains("linkedInstall"))
            }
            if (refusals) {
                fake.reject = true
                checkAccess()
                expectFailure(R.string.termux_start_denied)
                fake.reject = false

                fake.denyForeground = true
                checkAccess()
                expectFailure(R.string.termux_start_blocked)
                fake.denyForeground = false

                fake.startReply = { null }
                checkAccess()
                expectFailure(R.string.termux_start_unavailable)
                fake.startReply = { ComponentName("dev.synthetic.other", "dev.synthetic.OtherService") }
                checkAccess()
                expectFailure(R.string.termux_start_unavailable)

                fake.startReply = {
                    fake.granted = false
                    throw SecurityException("Synthetic permission loss")
                }
                checkAccess()
                expectFailure(R.string.termux_start_permission_changed)
                assertTrue(fake.sent.isEmpty())
                assertEquals(5, fake.starts)
                fake.startReply = null
                grantCommandAccess()
                assertEquals(5, fake.starts)
                ui.onNodeWithText(activity.getString(R.string.termux_start_permission_changed)).assertDoesNotExist()

                checkAccess()
                ui.onNodeWithText(activity.getString(R.string.checking)).assertIsDisplayed()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
                expectFailure(R.string.termux_probe_timeout)
                deliver(data("launcher-ok\n"))
                expectFailure(R.string.termux_probe_timeout)
                assertEquals(6, fake.starts)

                checkAccess()
                fake.granted = false
                respond(data("launcher-ok\n"))
                expectFailure(R.string.termux_start_permission_changed)
                grantCommandAccess()
                assertEquals(7, fake.starts)
            }

            checkAccess()
            val sent = fake.sent.last()
            assertEquals(TERMUX_BIN + "echo", sent.getStringExtra("com.termux.RUN_COMMAND_PATH"))
            assertArrayEquals(arrayOf("launcher-ok"), sent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS"))
            assertTrue(sent.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false))
            assertFalse(settings.contains("linkedInstall"))
            respond(data("launcher-ok\n"))
            settle()
            ui.onNode(hasText(activity.getString(R.string.runtime_title)) and heading).assertIsDisplayed()
            assertEquals("20123:11:22", settings.getString("linkedInstall", null))
            assertEquals(if (refusals) 8 else 1, fake.starts)
            assertNull(pending)
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { owner.pause().stop().destroy() }
    }
}
