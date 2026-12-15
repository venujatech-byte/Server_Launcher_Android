package dev.serverlauncher.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun phoneStatus(context: Context) = buildList {
    val power = readPhoneMonitor(context, MonitorPage.Power).rows
    for (row in power) if (row.id != "voltage") add(row.title to row.subtitle)
    if (power.none { it.id == "power" }) add("Battery" to "Unavailable")
    val disk = readPhoneMonitor(context, MonitorPage.Storage).rows
    val free = disk.firstOrNull { it.id == "free" }?.subtitle
    val total = disk.firstOrNull { it.id == "total" }?.subtitle
    if (free != null && total != null) add("Storage free" to "$free of $total")
    add("Android API" to Build.VERSION.SDK_INT.toString())
    if (Build.VERSION.SECURITY_PATCH.isNotBlank()) add("Security update" to Build.VERSION.SECURITY_PATCH)
}

@Composable
internal fun Handset(a: Actions) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    if (a.covered || state != Lifecycle.State.RESUMED) return
    val context = LocalContext.current
    var readings by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var revision by remember { mutableIntStateOf(0) }
    var sensors by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) {
        failure = null
        try { readings = withContext(Dispatchers.IO) { phoneStatus(context) } }
        catch (e: CancellationException) { throw e }
        catch (_: RuntimeException) {
            readings = emptyList()
            failure = "Some system statistics are unavailable."
        }
    }
    fun open(intent: Intent) {
        if (lifecycle.currentState != Lifecycle.State.RESUMED) return
        try {
            context.startActivity(intent)
            ActivityLog.record(a.workspace, ActivityKind.Device, ActivityResultCode.Started)
        } catch (_: RuntimeException) { failure = "No application can open this action on this phone." }
    }
    Card {
        ListRow(R.drawable.ic_smartphone, Build.MODEL, "Android " + Build.VERSION.RELEASE,
            Tone.Good, large = true) { StatusChip("Local", Tone.Good) }
    }
    Spacer(Modifier.height(18.dp))
    failure?.let { WorkspaceNotice("Device information", it, true) }
    SectionHeader("Diagnosis", "Refresh") { revision++ }
    if (readings.isNotEmpty()) KeyValueCard(*readings.toTypedArray())
    Spacer(Modifier.height(18.dp))
    Rows {
        ListRow(R.drawable.ic_activity, "Hardware sensors", if (sensors) "Close sensor panel" else "View available sensors and run a brief check",
            onClick = { sensors = !sensors })
        if (sensors) PhoneSensors()
        ListRow(R.drawable.ic_database, "Storage", "Use Android storage settings",
            onClick = { open(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) })
        ListRow(R.drawable.ic_monitor, "Display", "Use Android display settings",
            onClick = { open(Intent(Settings.ACTION_DISPLAY_SETTINGS)) })
        ListRow(R.drawable.ic_layout_grid, "Apps", "Use Android app management",
            onClick = { open(Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)) })
        ListRow(R.drawable.ic_settings, "Notifications", "Server Launcher only",
            onClick = { open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) })
    }
    Spacer(Modifier.height(18.dp))
    SectionHeader("Calls and messages")
    Rows {
        ListRow(R.drawable.ic_smartphone, "Open dialer", "Enter a number and call in your phone app",
            onClick = { open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))) })
        ListRow(R.drawable.ic_file_text, "New message", "Choose a recipient and send in your messaging app",
            onClick = { open(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))) })
    }
    Spacer(Modifier.height(12.dp))
    InfoBanner(Tone.Info, "Private on this phone",
        "No call history, messages or notification content is read. These actions do not control a connected phone.")
}
