package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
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
import dev.serverlauncher.data.phoneLocalAddress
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

internal val viewerDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

private fun Context.copyEndpoint(route: ViewerRoute): Boolean = try {
    val clip = ClipData.newPlainText("Desktop",route.endpoint)
    clip.description.extras = PersistableBundle().apply {
        // Advisory Android 13+ preview suppression. It does not prevent other apps reading the clip.
        putBoolean("android.content.extra.IS_SENSITIVE",true)
    }
    val clipboard = getSystemService(ClipboardManager::class.java)
    if (clipboard == null) false else { clipboard.setPrimaryClip(clip); true }
} catch (_: SecurityException) {
    false
}

@Composable
internal fun ViewerHandoff(a: Actions, protocol: ViewerProtocol, address: String, route: ViewerRoute?, copyOnly: Boolean) =
    key(route,copyOnly) {
    val context = LocalContext.current
    val phoneOnly = remember(address,a.connection) { a.connection != null && phoneLocalAddress(address) }
    var error by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<List<Viewer>?>(null) }
    var checked by remember { mutableStateOf<List<Viewer>?>(null) }
    var confirmCopy by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    fun inspect(open: Boolean) {
        if (a.preview) { error = R.string.viewer_preview; return }
        if (route == null) { error = R.string.viewer_invalid; return }
        val apps = try { context.viewers(route) } catch (_: SecurityException) { emptyList() }
        error = if (apps.isEmpty()) R.string.viewer_missing else 0
        checked = apps
        if (open && apps.isNotEmpty()) review = apps
    }
    val copy: () -> Unit = {
        if (a.preview) error = R.string.viewer_preview
        else if (route == null) error = R.string.viewer_invalid
        else confirmCopy = true
    }
    Spacer(Modifier.height(12.dp))
    InfoBanner(Tone.Warn,s(R.string.viewer_security),
        s(if (protocol == ViewerProtocol.RDP) R.string.viewer_rdp_security else R.string.viewer_vnc_security))
    Text(s(if (copyOnly) R.string.viewer_copy_only else R.string.viewer_privacy),Modifier.padding(12.dp),color = Muted,style = Body)
    if (error != 0) Text(s(error),Modifier.padding(12.dp),color = Red,style = Body)
    if (copied) Text(s(R.string.viewer_copied),Modifier.padding(8.dp),color = Green,style = Body)
    if (phoneOnly) Text(s(R.string.viewer_loopback),style = Body,color = Orange)
    if (copyOnly || phoneOnly) BottomActions(s(R.string.viewer_copy),copy,icon = R.drawable.ic_copy)
    else BottomActions(s(R.string.viewer_choose),{ inspect(true) },s(R.string.viewer_copy),copy,
        icon = R.drawable.ic_external_link,secondaryIcon = R.drawable.ic_copy)
    SectionHeader(s(R.string.viewer_diagnostics),s(R.string.viewer_check)) { inspect(false) }
    Text(s(R.string.viewer_local_check),style = Body,color = Muted)
    checked?.takeIf { it.isNotEmpty() }?.let { apps ->
        for (app in apps) Text(app.component.packageName,Modifier.padding(vertical = 4.dp),style = Mono,color = Ink)
    }
    DesktopServices(a,protocol,address)
    if (route != null && confirmCopy) AlertDialog(onDismissRequest = { confirmCopy = false },properties = viewerDialog,
        title = { Text(s(R.string.viewer_copy)) },
        text = { Text(route.endpoint + "\n\n" + s(R.string.viewer_clip_warning)) },
        dismissButton = { TextButton({ confirmCopy = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({
            confirmCopy = false
            copied = context.copyEndpoint(route)
            if (!copied) error = R.string.viewer_copy_failed
        }) { Text(s(R.string.copy)) } })
    val choices = review
    if (route != null && choices != null && !phoneOnly) {
        var encrypted by remember { mutableStateOf(protocol != ViewerProtocol.VNC) }
        AlertDialog(onDismissRequest = { review = null },properties = viewerDialog,containerColor = SurfaceColor,
            title = { Text(s(R.string.viewer_confirm,protocol.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(route.endpoint,style = Mono)
                    Text(s(R.string.viewer_disclose),Modifier.padding(vertical = 12.dp),style = Body)
                    if (protocol == ViewerProtocol.VNC) ToggleRow(R.drawable.ic_shield,
                        s(R.string.viewer_vnc_confirm),s(R.string.viewer_vnc_hint),encrypted) { encrypted = it }
                    for (app in choices) TextButton({
                        review = null
                        val launched = context.openViewer(route,app)
                        // A successful handoff does not establish authentication or a working desktop.
                        ActivityLog.record(a.workspace,ActivityKind.Desktop,
                            if (launched) ActivityResultCode.Started else ActivityResultCode.Failed)
                        if (!launched) error = R.string.viewer_changed
                    },enabled = encrypted) { Text(app.component.packageName) }
                }
            },
            confirmButton = { TextButton({ review = null }) { Text(s(R.string.cancel_run)) } })
    }
}
