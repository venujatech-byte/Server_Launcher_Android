package dev.serverlauncher.ui.kit

import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.WeakHashMap

// Effects run on the UI thread. Navigation can briefly compose two screens in the same window.
private val owners = WeakHashMap<Window, Int>()

@Composable
internal fun SecureWindow() {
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
                    window.clearFlags(FLAG_SECURE)
                } else owners[window] = remaining
            }
        }
    }
}
