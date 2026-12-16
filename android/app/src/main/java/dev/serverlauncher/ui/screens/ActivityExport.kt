package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityEvent
import dev.serverlauncher.data.ActivityFormat
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.report
import dev.serverlauncher.ui.kit.TextExportType
import dev.serverlauncher.ui.kit.rememberScopedTextExport
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.SurfaceColor

internal data class ActivityExport(val count: Int, val write: (ActivityFormat) -> Unit)

@Composable
internal fun rememberActivityExport(a: Actions): (List<ActivityEvent>) -> ActivityExport? {
    val workspace = a.workspace
    val current by rememberUpdatedState(a)
    val navigation = LocalPickerNavigation.current
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry
    var revision by remember(navigation,entry,workspace) { mutableLongStateOf(0L) }
    if (navigation != null && entry != null) DisposableEffect(navigation,entry,workspace) {
        val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) revision++
        }
        navigation.addOnDestinationChangedListener(listener)
        onDispose { revision++; navigation.removeOnDestinationChangedListener(listener) }
    }
    val pick = rememberScopedTextExport()
    return { events ->
        val issued = revision
        val allowed = {
            val state = ActivityLog.state.value
            revision == issued && entry != null && navigation?.currentBackStackEntry === entry &&
                current.workspace == workspace && !current.preview && !current.covered &&
                state.workspace == workspace && !state.failed
        }
        if (events.isEmpty() || !allowed()) null else ActivityExport(events.size) { format ->
            if (allowed()) pick(TextExportType(format.mime,"server-launcher-activity.${format.extension}"),
                events.report(format),allowed)
        }
    }
}

@Composable
internal fun ActivityExportFormats(count: Int, cancel: () -> Unit, choose: (ActivityFormat) -> Unit) {
    AlertDialog(onDismissRequest = cancel,containerColor = SurfaceColor,
        title = { Text(s(R.string.activity_export)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(s(R.string.activity_export_note,count))
                TextButton({ choose(ActivityFormat.Text) }) { Text(s(R.string.activity_export_text)) }
                TextButton({ choose(ActivityFormat.Csv) }) { Text(s(R.string.activity_export_csv)) }
                TextButton({ choose(ActivityFormat.Json) }) { Text(s(R.string.activity_export_json)) }
            }
        },
        confirmButton = { TextButton(cancel) { Text(s(R.string.cancel_run)) } })
}
