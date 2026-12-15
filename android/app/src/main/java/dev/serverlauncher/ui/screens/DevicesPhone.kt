package dev.serverlauncher.ui.screens

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

private class PhoneStatus(val charge: String, val disk: String)

private fun phoneStatus(context: Context): PhoneStatus {
    val charge = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    val disk = StatFs(context.filesDir.absolutePath)
    val free = Formatter.formatShortFileSize(context, disk.availableBytes)
    val total = Formatter.formatShortFileSize(context, disk.totalBytes)
    return PhoneStatus(charge?.let { "$it%" } ?: "Unavailable", "$free of $total")
}

@Composable
internal fun Handset(a: Actions) {
    val context = LocalContext.current
    var state by remember { mutableStateOf<PhoneStatus?>(null) }
    var sensors by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun refresh() {
        failure = null
        try { state = phoneStatus(context) }
        catch (_: RuntimeException) { failure = "Some system statistics are unavailable." }
    }
    fun open(intent: Intent) {
        try {
            context.startActivity(intent)
            ActivityLog.record(a.workspace, ActivityKind.Device, ActivityResultCode.Started)
        } catch (_: RuntimeException) { failure = "No application can open this action on this phone." }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    Card {
        ListRow(R.drawable.ic_smartphone, Build.MODEL, "Android " + Build.VERSION.RELEASE,
            Tone.Good, large = true) { StatusChip("Local", Tone.Good) }
    }
    Spacer(Modifier.height(18.dp))
    failure?.let { WorkspaceNotice("Device information", it, true) }
    SectionHeader("Diagnosis", "Refresh", ::refresh)
    KeyValueCard("Battery" to (state?.charge ?: "—"), "Storage free" to (state?.disk ?: "—"),
        "Android API" to Build.VERSION.SDK_INT.toString())
    Spacer(Modifier.height(18.dp))
    Rows {
        ListRow(R.drawable.ic_activity, "Hardware sensors", "View capabilities, not sensor readings",
            onClick = { sensors = !sensors })
        if (sensors) {
            val names = remember(context) {
                try {
                    context.getSystemService(SensorManager::class.java)?.getSensorList(Sensor.TYPE_ALL)
                        .orEmpty().asSequence().map { it.name }.distinct().take(64).sorted().joinToString("\n")
                } catch (_: RuntimeException) { "" }
            }
            Text(names.ifEmpty { "No sensors reported." }, Modifier.padding(16.dp), style = Body, color = Muted)
        }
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
