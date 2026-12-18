package dev.serverlauncher.ui.screens

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.TextExportType
import dev.serverlauncher.ui.kit.rememberScopedTextExport

/** The export accepts a typed observation only, never a command, account or result stream. */
internal fun VncStartReceipt.report(context: Context) = buildString {
    appendLine(context.getString(R.string.manager_vnc_report_title))
    appendLine(context.getString(R.string.manager_vnc_report_port,port))
    appendLine(context.getString(if (listenerVerified) R.string.manager_vnc_start_confirmed
        else R.string.manager_vnc_start_unconfirmed))
    appendLine(context.getString(R.string.manager_vnc_report_limits))
}

@Composable
internal fun rememberVncStartExport(): ((VncStartReceipt,() -> Boolean) -> Unit)? {
    val navigation = LocalPickerNavigation.current ?: return null
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return null
    val context = LocalContext.current
    var revision by remember(navigation,entry) { mutableLongStateOf(0L) }
    DisposableEffect(navigation,entry) {
        val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) revision++
        }
        navigation.addOnDestinationChangedListener(listener)
        onDispose { revision++; navigation.removeOnDestinationChangedListener(listener) }
    }
    val write = rememberScopedTextExport()
    return { receipt, owns ->
        val issued = revision
        val allowed = { revision == issued && navigation.currentBackStackEntry === entry && owns() }
        if (allowed()) write(TextExportType("text/plain","tiger-vnc-start-report.txt"),receipt.report(context),allowed)
    }
}
