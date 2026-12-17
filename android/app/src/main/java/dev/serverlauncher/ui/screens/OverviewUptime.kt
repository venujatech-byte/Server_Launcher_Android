package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.delay

/** Display-only interpolation. Never refreshes the SSH summary. */
@Composable
internal fun overviewUptime(a: Actions, fallback: String): String {
    if (a.preview || a.covered) return fallback
    val connection = a.connection ?: return fallback
    val owner = a.verifiedSession ?: return fallback
    val sample = connection.uptimeSample(owner) ?: return fallback
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(a)
    var seconds by remember(connection, owner, sample, lifecycle) { mutableStateOf<Long?>(null) }
    LaunchedEffect(connection, owner, sample, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (!current.preview && !current.covered && current.connection === connection &&
                    current.verifiedSession === owner && connection.uptimeSample(owner) === sample) {
                    val reading = sample.reading(SystemClock.elapsedRealtime())
                    seconds = reading.seconds
                    delay(reading.nextUpdateInMs ?: break)
                }
            } finally {
                seconds = null
            }
        }
    }
    return seconds?.let { formatRemoteUptime(it) } ?: fallback
}

@Composable
internal fun formatRemoteUptime(seconds: Long): String = when {
    seconds >= 86_400L -> s(R.string.uptime_days, seconds / 86_400L, seconds / 3_600L % 24L)
    seconds >= 3_600L -> s(R.string.uptime_hours, seconds / 3_600L, seconds / 60L % 60L)
    seconds >= 60L -> s(R.string.uptime_minutes, seconds / 60L)
    else -> s(R.string.uptime_less_minute)
}
