package dev.serverlauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.InfoBanner
import dev.serverlauncher.ui.kit.KeyValueCard
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.nav.Appearance
import dev.serverlauncher.ui.screens.SETTINGS_CAPTURE_ACTION
import dev.serverlauncher.ui.screens.SETTINGS_CAPTURE_NONCE
import dev.serverlauncher.ui.screens.SafeSettingsCapture
import dev.serverlauncher.ui.screens.SafeSettingsCaptureContent
import dev.serverlauncher.ui.screens.SafeSettingsCaptures
import dev.serverlauncher.ui.screens.diagnosticVersionRows
import dev.serverlauncher.ui.theme.Background
import dev.serverlauncher.ui.theme.LauncherTheme
import dev.serverlauncher.ui.theme.Tone

private const val STARTUP_UNAVAILABLE = "dev.serverlauncher.action.REPORT_STARTUP_UNAVAILABLE"

internal fun Context.openScreenshotReport(startupUnavailable: Boolean = false) {
    val request = Intent(this,ScreenshotReportActivity::class.java)
    if (startupUnavailable) request.action = STARTUP_UNAVAILABLE
    try {
        startActivity(request)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.opt_no_app, Toast.LENGTH_SHORT).show()
    }
}

/**
 * An opaque separate window, restricted to a public report or reviewed read-only Settings views.
 * Never display arbitrary intent data, workspace state, logs or vault contents here.
 */
class ScreenshotReportActivity : FragmentActivity() {
    private var settingsCapture: SafeSettingsCapture? = null
    private var captureFocused = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        val capture = if (intent?.action == SETTINGS_CAPTURE_ACTION) {
            val nonce = try { intent?.getStringExtra(SETTINGS_CAPTURE_NONCE) } catch (_: RuntimeException) { null }
            SafeSettingsCaptures.take(nonce) ?: run { finish(); return }
        } else null
        settingsCapture = capture
        if (capture != null) captureFocused = hasWindowFocus()
        val startupUnavailable = intent?.action == STARTUP_UNAVAILABLE
        setContent {
            LauncherTheme(capture?.appearance ?: Appearance()) {
                Box(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
                    val close = { finish() }
                    if (capture != null) SafeSettingsCaptureContent(capture,close)
                    else ScreenScaffold(s(R.string.screenshot_report_title),s(R.string.opt_device),close,actions = {
                        BottomActions(s(R.string.screenshot_report_close),close)
                    }) {
                        val data = diagnosticVersionRows()
                        val category = if (startupUnavailable) listOf(
                            s(R.string.screenshot_report_issue) to s(R.string.screenshot_report_startup)
                        ) else emptyList()
                        KeyValueCard(*(data + category).toTypedArray())
                        Spacer(Modifier.height(16.dp))
                        InfoBanner(Tone.Info,s(R.string.screenshot_report_hint),s(R.string.screenshot_report_detail))
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val capture = settingsCapture ?: return
        if (!capture.current() || !hasFocus && captureFocused) finish()
        if (hasFocus) captureFocused = true
    }

    override fun onPause() {
        super.onPause()
        if (settingsCapture != null) finish()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) finish()
    }
}
