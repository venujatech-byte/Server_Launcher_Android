package dev.serverlauncher.ui.screens

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.DeviceAction

@Composable
fun Devices(a: Actions, name: String): Unit = key(a.workspace) {
    var tab by rememberSaveable(a.workspace) { mutableIntStateOf(0) }
    val local = a.workspace == "phone" || a.workspace == "termux"
    val target = if (local) "Termux" else "$name / SSH"
    val tabs: @Composable () -> Unit = {
        SegmentedTabs(listOf("This phone", "Connected", "Files"), tab) { tab = it }
        Spacer(Modifier.height(16.dp))
    }
    if (tab == 1) key(a.connection?.session, a.integration?.linked) {
        ConnectedPhones(a, local, target, tabs)
    } else ScreenScaffold("Devices", "This phone / Android", a.back) {
        tabs()
        if (!a.preview) {
            if (tab == 0) Handset(a) else DeviceFiles(a)
        }
    }
}

private class PhoneStatus(val charge: String, val disk: String, val sensors: List<String>)

private fun phoneStatus(context: Context): PhoneStatus {
    val charge = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    val disk = StatFs(context.filesDir.absolutePath)
    val free = Formatter.formatShortFileSize(context, disk.availableBytes)
    val total = Formatter.formatShortFileSize(context, disk.totalBytes)
    val sensors = context.getSystemService(SensorManager::class.java)?.getSensorList(Sensor.TYPE_ALL)
        .orEmpty().map { it.name }.distinct().sorted().take(64)
    return PhoneStatus(charge?.let { "$it%" } ?: "Unavailable", "$free of $total", sensors)
}

@Composable
private fun Handset(a: Actions) {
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
        if (sensors) Text(state?.sensors.orEmpty().joinToString("\n").ifEmpty { "No sensors reported." },
            Modifier.padding(16.dp), style = Body, color = Muted)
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

private fun phoneRequest(a: Actions, local: Boolean, selected: ListedPhone?, probe: PhoneProbe): WorkRequest {
    if (!local) return remoteRequest(a, ActivityKind.Device, R.string.device_read) {
        it.prepareDevice(selected?.serial.orEmpty(), DeviceAction.valueOf(probe.name))
    }
    val integration = requireNotNull(a.integration)
    val plan = localPhoneRequest(selected, probe)
    return WorkRequest(a.workspace, ActivityKind.Device, R.string.device_read, {
        it.integration === integration && integration.linked
    }) {
        PreparedWork(plan.review) {
            val reply = integration.executeReviewed(plan, 20_000L)
            ExecutionOutput(reply.stdout, reply.stderr, reply.exitCode?.toLong(), reply.truncated, reply.message)
        }
    }
}

@Composable
private fun ConnectedPhones(a: Actions, local: Boolean, target: String, tabs: @Composable () -> Unit) {
    val available = !a.preview && if (local) a.integration?.linked == true
        else a.connection?.session != null && a.connection.host.config?.strict == true
    var devices by remember { mutableStateOf<List<ListedPhone>?>(null) }
    var selected by remember { mutableStateOf<ListedPhone?>(null) }
    var captured by remember { mutableLongStateOf(0L) }
    var values by remember { mutableStateOf(emptyMap<PhoneProbe, String>()) }
    var review by remember { mutableStateOf<Pair<PhoneProbe, WorkRequest>?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    fun clear() { devices = null; selected = null; values = emptyMap(); issue = null }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { clear(); review = null }
    fun begin(probe: PhoneProbe) {
        if (review != null || !available || a.covered) return
        if (probe == PhoneProbe.DEVICES) clear()
        else if (selected == null || selected !in devices.orEmpty() ||
            SystemClock.elapsedRealtime() - captured !in 0L..120_000L) {
            clear()
            issue = "Refresh the online device list before reading status."
            return
        }
        issue = null
        review = probe to phoneRequest(a, local, selected, probe)
    }
    review?.let { (probe, request) ->
        WorkReview(a, target, request) { result ->
            review = null
            if (result != null) {
                if (result.outcome != ActivityResultCode.Success) {
                    clear()
                    issue = "Could not read status. Check that ADB is installed and the device is already authorized."
                } else if (probe == PhoneProbe.DEVICES) {
                    devices = ListedPhone.online(result.stdout)
                    captured = SystemClock.elapsedRealtime()
                    if (devices == null) issue = "Unrecognized ADB response. No device was selected."
                } else {
                    val read = phoneReading(probe, result.stdout)
                    if (read == null) issue = "This status field is unavailable on the selected device."
                    else values = values + (probe to read)
                }
            }
        }
        return
    }
    val phone = selected
    val back: () -> Unit = if (phone == null) a.back else ({ selected = null; values = emptyMap(); issue = null })
    BackHandler(enabled = phone != null, onBack = back)
    ScreenScaffold(phone?.label ?: "Devices", "$target / ADB", back,
        actions = {
            if (available && phone == null)
                BottomActions("Review connected devices", { begin(PhoneProbe.DEVICES) }, icon = R.drawable.ic_refresh_cw)
        }) {
        if (phone == null) tabs()
        issue?.let { WorkspaceNotice("Status unavailable", it, true) }
        if (!available) {
            Rows {
                ListRow(R.drawable.ic_link, if (local) "Link Termux" else "Connect a verified SSH host",
                    "ADB must already be installed on the selected runtime.", Tone.Warn,
                    { a.go(if (local) Page.Setup else Page.Overview) })
            }
        } else if (phone == null) {
            WorkspaceNotice("ADB bridge on $target", "List only already connected devices. ADB may start its own local service. No pairing or network discovery is requested.")
            devices?.let { rows ->
                SectionHeader("Authorized devices")
                if (rows.isEmpty()) Text("No online authorized devices reported.", style = Body, color = Muted)
                else Rows {
                    rows.forEach { row ->
                        ListRow(R.drawable.ic_smartphone, row.label, row.shortId, Tone.Good,
                            { selected = row; values = emptyMap() }) { StatusChip("Online", Tone.Good) }
                    }
                }
            }
        } else {
            Card {
                ListRow(R.drawable.ic_smartphone, phone.label, phone.shortId + " / " + target, Tone.Good, large = true)
            }
            Spacer(Modifier.height(18.dp))
            SectionHeader("Read a status field")
            Rows {
                PhoneProbe.entries.drop(1).forEach { probe ->
                    ListRow(R.drawable.ic_activity, probe.label, values[probe] ?: "Review before reading",
                        onClick = { begin(probe) })
                }
            }
            Spacer(Modifier.height(18.dp))
            InfoBanner(Tone.Info, "Status only", "This screen does not access private files, messages, notifications, calls or remote input.")
        }
    }
}
