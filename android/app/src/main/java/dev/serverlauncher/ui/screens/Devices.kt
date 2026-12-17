package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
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
    val local = a.deviceWorkspace
    val target = if (local) "Termux" else "$name / SSH"
    val tabs: @Composable () -> Unit = {
        SegmentedTabs(listOf("This phone", "Connected", "Files"), tab) { tab = it }
        Spacer(Modifier.height(16.dp))
    }
    if (tab == 1) {
        val notice = if (local) rememberDeviceTermuxNotice(a) else null
        key(a.connection?.session, a.integration?.linked) {
            ConnectedPhones(a, local, target, tabs, notice)
        }
    } else ScreenScaffold("Devices", "This phone / Android", a.back) {
        tabs()
        if (!a.preview) {
            if (tab == 0) Handset(a) else DeviceFiles(a)
        }
    }
}

private fun phoneRequest(a: Actions, local: Boolean, selected: ListedPhone?, probe: PhoneProbe,
                         blocked: (() -> Unit)?): WorkRequest {
    if (!local) return remoteRequest(a, ActivityKind.Device, R.string.device_read) {
        it.prepareDevice(selected?.serial.orEmpty(), DeviceAction.valueOf(probe.name))
    }
    val integration = requireNotNull(a.integration)
    val plan = localPhoneRequest(selected, probe)
    return WorkRequest(a.workspace, ActivityKind.Device, R.string.device_read, {
        it.integration === integration && integration.linked
    }) {
        PreparedWork(plan.review) {
            val reply = integration.executeReviewed(plan, 20_000L, blocked)
            ExecutionOutput(reply.stdout, reply.stderr, reply.exitCode?.toLong(), reply.truncated, reply.message)
        }
    }
}

private fun inventoryCurrent(captured: Long) = SystemClock.elapsedRealtime() - captured in 0L until 120_000L

// Opening a review must not reset the original two-minute ADB target lifetime.
internal fun WorkRequest.forInventory(captured: Long) = WorkRequest(workspace, kind, notice,
    { inventoryCurrent(captured) && matches(it) }, prepare)

@Composable
private fun ConnectedPhones(a: Actions, local: Boolean, target: String, tabs: @Composable () -> Unit,
                            notice: DeviceTermuxNotice?) {
    val available = !a.preview && if (local) a.integration?.linked == true
        else a.verifiedSession != null
    var devices by remember { mutableStateOf<List<ListedPhone>?>(null) }
    var selected by remember { mutableStateOf<ListedPhone?>(null) }
    var captured by remember { mutableLongStateOf(0L) }
    var values by remember { mutableStateOf(emptyMap<PhoneProbe, String>()) }
    var review by remember { mutableStateOf<Pair<PhoneProbe, WorkRequest>?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    if (devices != null) SecureWindow() // A status command must show the exact device serial at review.
    fun clear() { devices = null; selected = null; values = emptyMap(); issue = null }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { clear(); review = null }
    fun begin(probe: PhoneProbe) {
        if (review != null || !available || a.covered) return
        if (probe == PhoneProbe.DEVICES) clear()
        else if (selected == null || selected !in devices.orEmpty() || !inventoryCurrent(captured)) {
            clear()
            issue = "Refresh the online device list before reading status."
            return
        }
        issue = null
        val request = phoneRequest(a, local, selected, probe, notice?.capture())
        review = probe to if (probe == PhoneProbe.DEVICES) request else request.forInventory(captured)
    }
    review?.let { (probe, request) ->
        WorkReview(a, target, request) { result ->
            review = null
            notice?.finishReview()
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
            if (notice?.shown == true)
                WorkspaceNotice(s(R.string.link_termux), s(R.string.device_termux_opt_out), true)
            Rows {
                ListRow(R.drawable.ic_link, if (local) s(R.string.link_termux) else "Connect a verified SSH host",
                    "ADB must already be installed on the selected runtime.", Tone.Warn,
                    { a.go(if (local) Page.DeviceTermuxSetup else Page.Overview) })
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
