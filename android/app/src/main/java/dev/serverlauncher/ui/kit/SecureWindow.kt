package dev.serverlauncher.ui.kit

import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.SecureFlagPolicy
import dev.serverlauncher.BuildConfig
import java.util.WeakHashMap

// Installing this exact, separately labeled package is the review opt-in.
internal val reviewCaptureEnabled =
    BuildConfig.DEV_SCREENSHOTS && BuildConfig.BUILD_TYPE == "development" &&
        BuildConfig.APPLICATION_ID == "dev.serverlauncher.screenshotdev"

internal val protectedDialogPolicy =
    if (reviewCaptureEnabled) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn

// Effects run on the UI thread. Navigation can briefly compose two screens in the same window.
private val owners = WeakHashMap<Window, Int>()
private val recoveryWindows = WeakHashMap<Window, Boolean>()

// A departing recovery screen may still be the last rendered frame.
internal fun Window.latchRecoveryCapture() {
    addFlags(FLAG_SECURE)
    recoveryWindows[this] = true
}

internal val Window.recoveryCaptureLatched get() = recoveryWindows[this] == true

@Composable
internal fun SecureWindow() {
    if (reviewCaptureEnabled) return
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val count = owners[window] ?: 0
        val inherited = count == 0 && window.attributes.flags and FLAG_SECURE != 0
        if (!inherited) {
            if (count == 0) window.addFlags(FLAG_SECURE)
            owners[window] = count + 1
        }
        onDispose {
            if (!inherited) {
                val remaining = checkNotNull(owners[window]) - 1
                if (remaining == 0) {
                    owners.remove(window)
                    if (!window.recoveryCaptureLatched) window.clearFlags(FLAG_SECURE)
                } else owners[window] = remaining
            }
        }
    }
}
