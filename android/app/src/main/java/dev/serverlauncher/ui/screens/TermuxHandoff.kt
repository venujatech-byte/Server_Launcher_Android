package dev.serverlauncher.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.data.Termux
import dev.serverlauncher.ui.theme.SurfaceColor

/** The reviewed service submission is done; this dialog can only open the existing Termux app. */
@Composable
internal fun TermuxHandoff(app: Termux, enabled: Boolean, close: () -> Unit) {
    val (open, dismiss) = reviewActions(app, enabled, close) {
        close()
        app.open()
    }
    AlertDialog(onDismissRequest = dismiss,
        containerColor = SurfaceColor,
        title = { Text(s(R.string.termux_request_sent)) },
        text = { Text(s(R.string.termux_open_for_output)) },
        dismissButton = { TextButton(dismiss) { Text(s(R.string.not_now)) } },
        confirmButton = { TextButton(open, enabled = enabled) { Text(s(R.string.open_termux)) } })
}
