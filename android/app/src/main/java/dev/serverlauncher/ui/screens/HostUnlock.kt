package dev.serverlauncher.ui.screens

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.isActive

/** Device approval can arrive at Activity.onResume just before this navigation entry resumes. */
@Composable
internal fun rememberHostUnlock(a: Actions): (() -> Unit) -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var stops by remember(lifecycle) { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stops++ }
    return { action ->
        a.unlock {
            val approved = stops
            fun deliver() {
                if (!scope.isActive || approved != stops) return
                if (lifecycle.currentState == Lifecycle.State.RESUMED) action()
                else Toast.makeText(context,R.string.unlock_needed,Toast.LENGTH_SHORT).show()
            }
            // Post once after the current lifecycle dispatch, never await a future visit.
            if (lifecycle.currentState == Lifecycle.State.STARTED) Handler(Looper.getMainLooper()).post(::deliver)
            else deliver()
        }
    }
}
