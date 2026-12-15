package dev.serverlauncher.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun Security(a: Actions) {
    val options = a.preferences
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun update(enabled: Boolean = options.appLock, hidden: Boolean = options.hidePreviews,
               minutes: Int = options.idleMinutes) {
        if (busy || a.preview) return
        a.unlock {
            scope.launch {
                busy = true
                try {
                    val saved = withContext(Dispatchers.IO) { options.protection(enabled, hidden, minutes) }
                    if (saved) ActivityLog.record(a.workspace, ActivityKind.Security)
                    else Toast.makeText(context, R.string.save_error, Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }
    ScreenScaffold(s(R.string.opt_security), s(R.string.settings), a.back, actions = {
        if (options.appLock) BottomActions(s(R.string.guard_lock), a.lock, enabled = !busy, icon = R.drawable.ic_lock)
    }) {
        if (!a.preview) InfoBanner(Tone.Good, s(R.string.guard_stored), s(R.string.guard_vault))
        SectionHeader(s(R.string.guard_app_lock))
        Rows {
            ToggleRow(R.drawable.ic_lock, s(R.string.guard_app_lock), s(R.string.require_unlock), options.appLock) {
                update(enabled = it)
            }
            if (!options.appLock) ToggleRow(R.drawable.ic_shield, s(R.string.guard_hide),
                s(R.string.guard_hide_detail), options.hidePreviews) { update(hidden = it) }
        }
        Text(s(R.string.guard_app_detail), Modifier.padding(12.dp), style = Body, color = Muted)
        if (options.appLock) {
            val times = listOf(1, 5, 15)
            SectionHeader(s(R.string.guard_idle))
            SegmentedTabs(times.map { s(R.string.guard_minutes, it) }, times.indexOf(options.idleMinutes)) {
                update(minutes = times[it])
            }
            Spacer(Modifier.height(14.dp))
            InfoBanner(Tone.Warn, s(R.string.guard_hide), s(R.string.guard_warning))
        }
    }
}
