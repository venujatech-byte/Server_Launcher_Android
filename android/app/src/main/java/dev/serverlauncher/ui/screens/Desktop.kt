package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.data.ViewerRoute
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

private data class Viewer(val component: ComponentName, val uid: Int)

private fun ViewerRoute.intent() = Intent(Intent.ACTION_VIEW, Uri.parse(uri))

@Suppress("DEPRECATION") // The int overload also works before API 33.
private fun Context.viewers(route: ViewerRoute): List<Viewer> =
    packageManager.queryIntentActivities(route.intent(), PackageManager.MATCH_DEFAULT_ONLY)
        .mapNotNull { it.activityInfo }
        .filter { it.exported && it.enabled && it.applicationInfo.enabled &&
            it.packageName != packageName && (it.permission == null ||
                checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED) }
        .map { Viewer(ComponentName(it.packageName, it.name), it.applicationInfo.uid) }
        .distinctBy { it.component.packageName }
        .sortedBy { it.component.packageName }

private fun Context.openViewer(route: ViewerRoute, viewer: Viewer): Boolean = try {
    // An app could have disappeared or been replaced with another UID during the review.
    if (viewer !in viewers(route)) false else {
        startActivity(route.intent().setComponent(viewer.component))
        true
    }
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable
fun Desktop(a: Actions, name: String) {
    var protocol by remember(a.workspace) { mutableStateOf(ViewerProtocol.RDP) }
    ScreenScaffold(s(R.string.remote_viewer), name, a.back) {
        SegmentedTabs(listOf(s(R.string.rdp),s(R.string.vnc)), protocol.ordinal) {
            protocol = ViewerProtocol.entries[it]
        }
        DesktopForm(a, protocol, a.connection?.host?.config?.address.orEmpty())
    }
}

@Composable
internal fun DesktopForm(a: Actions, protocol: ViewerProtocol, initialAddress: String) = key(a.workspace, protocol, initialAddress) {
    val context = LocalContext.current
    var address by remember { mutableStateOf(initialAddress) }
    var port by remember { mutableStateOf(protocol.defaultPort.toString()) }
    var error by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<Pair<ViewerRoute,List<Viewer>>?>(null) }
    SectionHeader(s(R.string.viewer_endpoint))
    Rows {
        FieldRow(s(R.string.hostname), address, onValue = { address = it; error = 0 })
        FieldRow(s(R.string.port), port, last = true, onValue = { port = it; error = 0 })
    }
    Spacer(Modifier.height(16.dp))
    InfoBanner(Tone.Warn, s(R.string.viewer_security),
        s(if (protocol == ViewerProtocol.RDP) R.string.viewer_rdp_security else R.string.viewer_vnc_security))
    Text(s(R.string.viewer_privacy), Modifier.padding(12.dp), color = Muted, style = Body)
    if (error != 0) Text(s(error), Modifier.padding(12.dp), color = Red, style = Body)
    BottomActions(s(R.string.viewer_choose), {
        val route = ViewerRoute.from(protocol, address, port)
        if (a.preview) error = R.string.viewer_preview
        else if (route == null) error = R.string.viewer_invalid
        else {
            val apps = try { context.viewers(route) } catch (_: SecurityException) { emptyList() }
            if (apps.isEmpty()) error = R.string.viewer_missing
            else {
                error = 0
                review = route to apps
            }
        }
    }, icon = R.drawable.ic_external_link)
    review?.let { (route, apps) ->
        AlertDialog(onDismissRequest = { review = null },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(s(R.string.viewer_confirm, protocol.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(route.endpoint, style = Mono)
                    Text(s(R.string.viewer_disclose), Modifier.padding(vertical = 12.dp), style = Body)
                    for (app in apps) TextButton({
                        review = null
                        val launched = context.openViewer(route, app)
                        // The external app does not report whether the desktop authenticated.
                        ActivityLog.record(a.workspace, ActivityKind.Desktop,
                            if (launched) ActivityResultCode.Started else ActivityResultCode.Failed)
                        if (!launched) error = R.string.viewer_changed
                    }) { Text(app.component.packageName) }
                }
            },
            confirmButton = { TextButton({ review = null }) { Text(s(R.string.cancel_run)) } })
    }
}
