package dev.serverlauncher

import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Real launcher and real JVM load refusal, without changing native loading or vault state. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36],
    qualifiers = "en-rUS-w390dp-h820dp-port-mdpi",
    // This unused prefix gives the terminal refusal its own sandbox/classloader.
    instrumentedPackages = ["dev.serverlauncher.startuprefusal."]
)
class LauncherUnavailableRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun normalLaunchWithoutNativeComponentStaysBlockedInThisProcess() {
        val library = System.mapLibraryName("server_launcher_core")
        val path = System.getProperty("java.library.path").orEmpty().split(File.pathSeparator)
        assertFalse("Run this test without core JNI on java.library.path",
            path.any { File(it.ifEmpty { "." }, library).isFile })

        val app = RuntimeEnvironment.getApplication()
        val directory = app.noBackupFilesDir
        val before = directory.list().orEmpty().toSet()
        assertFalse("vault" in before)
        val owners = VaultLease.owners
        val initial = owners.state.value
        assertEquals(VaultOwners.Phase.Free, initial.phase)

        fun launch() = Robolectric.buildActivity(MainActivity::class.java,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(app, MainActivity::class.java))

        val unavailable = app.getString(R.string.startup_component_unavailable)
        fun assertBlocked(activity: MainActivity, expected: VaultOwners.Slot) {
            ui.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
            ui.onNodeWithText(unavailable).assertIsDisplayed()
            for (label in listOf(R.string.retry, R.string.guard_manual, R.string.guard_unlock, R.string.secret_reopen))
                ui.onNodeWithText(app.getString(label)).assertDoesNotExist()
            assertFalse(activity.isFinishing)
            assertTrue(activity.window.attributes.flags and FLAG_SECURE != 0)
            assertEquals(VaultOwners.Phase.Unavailable, owners.state.value.phase)
            assertEquals(expected, owners.state.value)
            assertFalse(owners.current(initial.id))
            assertEquals(before, directory.list().orEmpty().toSet())
        }

        val blocked = launch().use { owner ->
            owner.setup()
            ui.waitUntil(timeoutMillis = 5_000) {
                ui.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty()
            }
            val refused = owners.state.value
            assertBlocked(owner.get(), refused)
            ui.onNode(hasText(app.getString(R.string.screenshot_report_open)) and hasClickAction())
                .assertIsDisplayed().performClick()
            val intent = checkNotNull(shadowOf(owner.get()).nextStartedActivity)
            assertEquals(ScreenshotReportActivity::class.java.name, intent.component?.className)
            assertNull(intent.extras)
            assertNull(intent.data)
            owner.pause().stop()
            Robolectric.buildActivity(ScreenshotReportActivity::class.java, intent).use { report ->
                report.setup()
                ui.onNodeWithText(app.getString(R.string.screenshot_report_startup)).assertIsDisplayed()
                assertEquals(0, report.get().window.attributes.flags and FLAG_SECURE)
                assertTrue(owner.get().window.attributes.flags and FLAG_SECURE != 0)
            }
            assertEquals(refused, owners.state.value)
            owner.restart().start().resume().visible()
            assertBlocked(owner.get(), refused)

            val beforeRotation = owner.get()
            RuntimeEnvironment.setQualifiers("+w820dp-h390dp-land")
            owner.configurationChange().visible()
            assertNotSame(beforeRotation, owner.get())
            ui.waitUntil(timeoutMillis = 5_000) {
                ui.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty()
            }
            assertBlocked(owner.get(), refused)
            refused
        }

        // A new Activity in this process must not take a lease or try the component again.
        launch().use { owner ->
            owner.setup()
            assertBlocked(owner.get(), blocked)
        }
    }
}
