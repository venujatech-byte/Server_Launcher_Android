package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.DesktopListenerState
import uniffi.server_launcher_core.DesktopServiceStatus
import uniffi.server_launcher_core.DesktopUnitState
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.XrdpControl

@Composable
internal fun ManagerCard(title: String, content: @Composable ColumnScope.() -> Unit) = Card(radius = 22) {
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title,style = Section,color = Ink)
        content()
    }
}

@Composable
private fun Fact(label: Int, value: String, tone: Tone = Tone.Quiet) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s(label),Modifier.weight(1f),style = Body,color = Muted)
        Text(value,Modifier.weight(1f),style = Body,color = tone.fg)
    }
}

private fun observed(value: Boolean?) = when (value) {
    true -> R.string.manager_found
    false -> R.string.manager_not_found
    null -> R.string.not_checked
}

private fun unit(value: DesktopUnitState?) = when (value) {
    DesktopUnitState.ACTIVE -> R.string.viewer_active
    DesktopUnitState.INACTIVE -> R.string.viewer_inactive
    DesktopUnitState.FAILED -> R.string.viewer_failed
    DesktopUnitState.MISSING -> R.string.manager_unit_missing
    DesktopUnitState.OTHER -> R.string.viewer_other
    DesktopUnitState.UNKNOWN -> R.string.manager_unknown
    null -> R.string.not_checked
}

private fun unitTone(value: DesktopUnitState?) = when (value) {
    DesktopUnitState.ACTIVE -> Tone.Good
    DesktopUnitState.FAILED -> Tone.Danger
    else -> Tone.Quiet
}

private fun listener(status: DesktopServiceStatus?): Int {
    if (status == null) return R.string.not_checked
    return when (status.listener) {
        DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED -> R.string.manager_xrdp_exact_loopback
        DesktopListenerState.LOOPBACK_OBSERVED -> if (status.port.toInt() == 3389)
            R.string.manager_xrdp_other_loopback else R.string.manager_loopback
        DesktopListenerState.NON_LOOPBACK_OBSERVED -> R.string.manager_non_loopback
        DesktopListenerState.NOT_OBSERVED -> R.string.manager_no_listener
        DesktopListenerState.UNKNOWN -> R.string.manager_unknown
    }
}

@Composable
internal fun DesktopManagerStatus(
    target: DesktopServiceTarget, status: DesktopServiceStatus?, os: String?, connected: Boolean,
    handshake: DesktopHandshake, setup: () -> Unit, manual: () -> Unit,
) {
    val headline = if (status == null) R.string.not_checked
        else if (!target.rdp) R.string.manager_observed
        else when (status.service) {
            DesktopUnitState.ACTIVE -> R.string.manager_service_active
            DesktopUnitState.INACTIVE -> R.string.manager_service_inactive
            DesktopUnitState.FAILED -> R.string.manager_service_failed
            else -> R.string.manager_observed
        }
    val pkg = desktopPackageEvidence(target.rdp,status != null,status?.vncDpkgInstalledRecord)
    val packageLabel = when (pkg) {
        DesktopPackageEvidence.NotChecked -> R.string.not_checked
        DesktopPackageEvidence.Unknown -> R.string.manager_unknown
        DesktopPackageEvidence.InstalledDpkg -> R.string.manager_vnc_dpkg_installed
    }
    val unitState = status?.service.takeIf { target.rdp }
    val serviceLabel = if (!target.rdp && status != null) R.string.manager_vnc_state_unknown else unit(unitState)
    val handshakeLabel = when (handshake) {
        DesktopHandshake.NotTested -> R.string.manager_summary_not_tested
        DesktopHandshake.Checking -> R.string.manager_summary_checking
        DesktopHandshake.Matched -> R.string.manager_summary_matched
        DesktopHandshake.Unavailable -> R.string.manager_summary_unavailable
    }
    Card(radius = 22) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
            val inline = maxWidth >= 264.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp),verticalAlignment = Alignment.CenterVertically) {
                    Badge(R.drawable.ic_monitor,Tone.Info,36)
                    Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s(headline),style = Section,color = Ink)
                        Text(os ?: s(R.string.manager_os_unknown),style = Body,color = Muted)
                    }
                }
                StatusChip(s(if (connected) R.string.manager_ssh_verified else R.string.manager_no_session),
                    if (connected) Tone.Good else Tone.Quiet)
                val packageTone = if (pkg == DesktopPackageEvidence.InstalledDpkg) Tone.Good else Tone.Quiet
                val handshakeTone = when (handshake) {
                    DesktopHandshake.Matched -> Tone.Good
                    DesktopHandshake.Unavailable -> Tone.Warn
                    else -> Tone.Quiet
                }
                if (inline) Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryFact(R.string.manager_summary_package,packageLabel,packageTone,Modifier.weight(1f))
                    SummaryFact(R.string.manager_summary_service,serviceLabel,unitTone(unitState),Modifier.weight(1f))
                    SummaryFact(R.string.manager_summary_handshake,handshakeLabel,handshakeTone,Modifier.weight(1f))
                } else {
                    Fact(R.string.manager_summary_package,s(packageLabel),packageTone)
                    Fact(R.string.manager_summary_service,s(serviceLabel),unitTone(unitState))
                    Fact(R.string.manager_summary_handshake,s(handshakeLabel),handshakeTone)
                }
            }
        }
    }
    DesktopPrerequisites(target,status,includePackage = false)
    ManagerCard(s(R.string.manager_setup_method)) {
        BottomActions(s(R.string.manager_setup),setup,s(R.string.manager_manual_steps),manual)
    }
    ManagerCard(s(R.string.manager_next)) {
        Text(s(R.string.manager_readonly_hint),style = Body,color = Muted)
    }
}

@Composable
private fun SummaryFact(label: Int, value: Int, tone: Tone, modifier: Modifier) {
    Column(modifier,verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(s(label),style = Small,color = Muted)
        Text(s(value),style = Body,color = tone.fg)
    }
}

@Composable
private fun DesktopPrerequisites(
    target: DesktopServiceTarget, status: DesktopServiceStatus?, includePackage: Boolean = true,
) =
    ManagerCard(s(R.string.manager_prerequisites)) {
        Fact(R.string.manager_xfce_entry,s(observed(status?.xfce?.entryVisible)))
        Fact(R.string.manager_xfce_launcher,s(observed(status?.xfce?.launcherExecutable)))
        Fact(if (target.rdp) R.string.manager_xrdp else R.string.manager_tigervnc,
            s(observed(status?.serverExecutable)))
        if (!target.rdp && includePackage) Fact(R.string.manager_vnc_dpkg,s(when (status?.vncDpkgInstalledRecord) {
            true -> R.string.manager_vnc_dpkg_installed
            false -> R.string.manager_vnc_dpkg_unknown
            null -> R.string.not_checked
        }))
        Fact(R.string.manager_session_tool,s(observed(status?.sessionToolExecutable)))
        if (target.rdp) Fact(R.string.manager_xrdp_session_unit,s(unit(status?.sessionService)),
            unitTone(status?.sessionService))
        Fact(R.string.manager_listener,s(listener(status)),
            if (status?.listener == DesktopListenerState.NON_LOOPBACK_OBSERVED) Tone.Warn else Tone.Quiet)
    }

@Composable
internal fun DesktopManagerHost(
    config: HostConfig, pin: String?, status: DesktopServiceStatus?, os: String?, uptime: Long?, connected: Boolean,
) {
    ManagerCard(s(R.string.manager_overview)) {
        Text(os ?: s(R.string.manager_os_unknown),style = Label,color = Ink)
        Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono,color = Ink)
        if (!pin.isNullOrEmpty()) Text(pin,style = Mono,color = Muted)
        Fact(R.string.uptime,uptime?.let { formatRemoteUptime(it) } ?: s(R.string.not_checked))
    }
    ManagerCard(s(R.string.manager_display_session)) {
        Fact(R.string.manager_xfce_entry,s(observed(status?.xfce?.entryVisible)))
        Fact(R.string.manager_xfce_launcher,s(observed(status?.xfce?.launcherExecutable)))
        Fact(R.string.manager_listener,s(listener(status)))
        Text(s(R.string.manager_host_limits),style = Body,color = Muted)
    }
    ManagerCard(s(R.string.manager_access)) {
        Text(s(if (connected) R.string.manager_private else R.string.manager_no_session),style = Body,color = Muted)
    }
}

@Composable
internal fun DesktopManagerSetup(target: DesktopServiceTarget, status: DesktopServiceStatus?, os: String?, manual: () -> Unit) {
    ManagerCard(os ?: s(R.string.manager_setup)) {
        Text(s(if (target.rdp) R.string.manager_provisioning else R.string.manager_vnc_provisioning),
            style = Body,color = Muted)
        TextButton(manual) { Text(s(R.string.manager_manual_steps)) }
    }
    DesktopPrerequisites(target,status)
    ManagerCard(s(R.string.manager_port,target.port.toInt())) {
        Text(s(R.string.manager_private_hint),style = Body,color = Muted)
        Text(s(if (target.rdp) R.string.manager_setup_rdp_limit else R.string.manager_setup_vnc_limit),
            style = Body,color = Muted)
    }
}

@Composable
internal fun DesktopManagerManual(target: DesktopServiceTarget) {
    var open by remember { mutableIntStateOf(0) }
    ManagerCard(s(R.string.manager_before)) {
        Text(s(if (target.rdp) R.string.manager_manual_xrdp else R.string.manager_manual_vnc),style = Body,color = Muted)
    }
    ManagerCard(s(R.string.manager_manual_steps)) {
        val steps = listOf(
            R.string.manager_manual_install to if (target.rdp) R.string.manager_manual_install_rdp else R.string.manager_manual_install_vnc,
            R.string.manager_manual_start to if (target.rdp) R.string.manager_manual_start_rdp else R.string.manager_manual_start_vnc,
            R.string.manager_manual_verify to R.string.manager_manual_verify_hint,
            R.string.manager_manual_remove to R.string.manager_manual_remove_hint,
        )
        for ((title,hint) in steps) {
            TextButton({ open = if (open == title) 0 else title },modifier = Modifier.fillMaxWidth()) {
                Text(s(title),Modifier.weight(1f))
                Glyph(if (open == title) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right)
            }
            if (open == title) Text(s(hint),style = Body,color = Muted)
        }
    }
    ManagerCard(s(R.string.manager_before_removing)) {
        Text(s(R.string.manager_remove_warning),style = Body,color = Orange)
    }
}

@Composable
private fun ManagerHistoryHeader(visit: Int) {
    Column {
        SectionHeader(s(R.string.manager_recent_changes))
        Text(s(visit),Modifier.padding(start = 4.dp),style = Body,color = Muted)
    }
}

@Composable
private fun EmptyManagerHistory() = Card(radius = 22) {
    Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Badge(R.drawable.ic_monitor,Tone.Info,48)
        Text(s(R.string.manager_no_changes),style = Section,color = Ink)
        Text(s(R.string.manager_no_changes_hint),style = Body,color = Muted)
    }
}

@Composable
private fun ManagerHistoryReceipt(title: String, observed: Boolean, details: @Composable ColumnScope.() -> Unit) =
    Card(radius = 22) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
            val outcome = s(if (observed) R.string.manager_history_observed else R.string.manager_history_unconfirmed)
            val tone = if (observed) Tone.Good else Tone.Warn
            val inline = maxWidth >= 260.dp * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (inline) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(title,Modifier.weight(1f),style = Section,color = Ink)
                        StatusChip(outcome,tone)
                    }
                } else {
                    Text(title,style = Section,color = Ink)
                    StatusChip(outcome,tone)
                }
                details()
            }
        }
    }

@Composable
internal fun DesktopXrdpHistory(receipt: XrdpActionReceipt?) {
    ManagerHistoryHeader(R.string.manager_xrdp_history_this_visit)
    if (receipt == null) EmptyManagerHistory()
    else ManagerHistoryReceipt(s(receipt.action.label),receipt.observed) {
        val observation = when {
            !receipt.observed -> R.string.manager_xrdp_history_unconfirmed
            receipt.action == XrdpControl.STOP -> R.string.manager_xrdp_history_inactive
            else -> R.string.manager_xrdp_history_active
        }
        Text(s(observation),style = Body,color = Muted)
    }
}

@Composable
internal fun DesktopManagerHistory(start: VncStartReceipt?, enabled: Boolean, export: (() -> Unit)?) {
    ManagerHistoryHeader(R.string.manager_vnc_start_this_visit)
    if (start == null) EmptyManagerHistory()
    else ManagerHistoryReceipt(s(R.string.manager_start_vnc),start.listenerVerified) {
        Text(s(R.string.manager_port,start.port),style = Body,color = Muted)
        Text(s(if (start.listenerVerified) R.string.manager_vnc_start_confirmed else R.string.manager_vnc_start_unconfirmed),
            style = Body,color = Muted)
        if (export != null) {
            TextButton(export,enabled = enabled) { Text(s(R.string.manager_vnc_export)) }
            Text(s(R.string.manager_vnc_export_hint),style = Body,color = Muted)
        }
    }
}
