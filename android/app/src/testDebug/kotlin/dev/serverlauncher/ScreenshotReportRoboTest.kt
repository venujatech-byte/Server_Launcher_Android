package dev.serverlauncher

import android.content.ComponentName
import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.serverlauncher.ui.screens.appVersion
import dev.serverlauncher.ui.screens.SETTINGS_CAPTURE_ACTION
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
class ScreenshotReportRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun safeSettingsActionWithoutAForegroundGrantCloses() {
        val context = RuntimeEnvironment.getApplication()
        val intent = Intent(context,ScreenshotReportActivity::class.java).setAction(SETTINGS_CAPTURE_ACTION)
        val capture = Robolectric.buildActivity(ScreenshotReportActivity::class.java,intent).setup()
        try { assertTrue(capture.get().isFinishing) }
        finally { capture.pause().stop().destroy() }
    }

    @Test fun reportIsPrivateToTheAppIgnoresExtrasAndClosesWhenBackgrounded() {
        val context = RuntimeEnvironment.getApplication()
        val name = ComponentName(context,ScreenshotReportActivity::class.java)
        @Suppress("DEPRECATION")
        val registration = context.packageManager.getActivityInfo(name,0)
        assertFalse(registration.exported)
        val ignored = "do-not-render.fixture.invalid"
        val intent = Intent().setComponent(name).putExtra("workspace-details",ignored)
        val report = Robolectric.buildActivity(ScreenshotReportActivity::class.java,intent).setup().visible()
        val activity = report.get()
        try {
            ui.onNodeWithText(activity.getString(R.string.screenshot_report_title)).assertIsDisplayed()
            ui.onNodeWithText(activity.appVersion()).assertIsDisplayed()
            ui.onNodeWithText(ignored,substring = true).assertDoesNotExist()
            ui.onNodeWithText(activity.getString(R.string.screenshot_report_startup)).assertDoesNotExist()
            assertEquals(0,activity.window.attributes.flags and FLAG_SECURE)
        } finally {
            report.pause().stop()
            assertTrue(activity.isFinishing)
            report.destroy()
        }
    }
}
