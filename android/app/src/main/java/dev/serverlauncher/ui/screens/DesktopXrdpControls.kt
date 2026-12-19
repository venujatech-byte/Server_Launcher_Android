package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.DesktopListenerState
import uniffi.server_launcher_core.DesktopServiceStatus
import uniffi.server_launcher_core.DesktopUnitState
import uniffi.server_launcher_core.XrdpControl

// Summary exposes a display label, not distro identity. Use exact stock labels only to offer a review;
// the reviewed action independently checks Debian ID/version, packages, options and the current host state.
private val debianXrdp = setOf("Debian GNU/Linux 12 (bookworm)","Debian GNU/Linux 13 (trixie)")

internal fun xrdpControls(os: String?, report: DesktopServiceStatus?): List<XrdpControl> {
    if (os !in debianXrdp || report == null || report.port.toInt() != 3389) return emptyList()
    return when (report.service) {
        DesktopUnitState.INACTIVE -> if (report.listener == DesktopListenerState.NOT_OBSERVED)
            listOf(XrdpControl.START) else emptyList()
        DesktopUnitState.ACTIVE -> if (report.listener == DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED)
            listOf(XrdpControl.RESTART,XrdpControl.STOP) else listOf(XrdpControl.STOP)
        else -> emptyList()
    }
}

internal data class XrdpActionReceipt(val action: XrdpControl, val observed: Boolean)

private const val xrdpPreflight = "Reviewed xrdp preflight passed; requesting one service action.\n"

/** Exit zero alone does not confirm this state; the verified SSH peer must return the fixed postcheck. */
internal fun XrdpControl.observed(output: ExecutionOutput): Boolean {
    if (output.exitCode != 0L || output.issue != null || output.truncated) return false
    return output.stdout == when (this) {
        XrdpControl.START, XrdpControl.RESTART ->
            xrdpPreflight + "Active xrdp unit and IPv4 loopback listener observed. Desktop login was not tested.\n"
        XrdpControl.STOP ->
            xrdpPreflight + "xrdp unit confirmed inactive. No package, startup or data settings were changed.\n"
    }
}

internal fun XrdpControl.checkObservation(output: ExecutionOutput, unconfirmed: String): ExecutionOutput {
    if (output.exitCode != 0L || output.issue != null || observed(output)) return output
    return ExecutionOutput(exitCode = output.exitCode, truncated = output.truncated, issue = unconfirmed)
}

internal val XrdpControl.label: Int get() = when (this) {
    XrdpControl.START -> R.string.manager_xrdp_start
    XrdpControl.RESTART -> R.string.manager_xrdp_restart
    XrdpControl.STOP -> R.string.manager_xrdp_stop
}

internal val XrdpControl.notice: Int get() = when (this) {
    XrdpControl.START -> R.string.manager_xrdp_review_start
    XrdpControl.RESTART -> R.string.manager_xrdp_review_restart
    XrdpControl.STOP -> R.string.manager_xrdp_review_stop
}

@Composable
internal fun DesktopXrdpControls(os: String?, report: DesktopServiceStatus?, enabled: Boolean, review: (XrdpControl) -> Unit) {
    val choices = xrdpControls(os,report)
    val hint = when {
        report == null -> R.string.manager_xrdp_check_first
        os !in debianXrdp -> R.string.manager_xrdp_manual_only
        choices.isEmpty() -> R.string.manager_xrdp_no_action
        else -> R.string.manager_xrdp_preflight
    }
    Card(radius = 22) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s(R.string.manager_xrdp_controls),style = Section,color = Ink)
            Text(s(hint),style = Body,color = Muted)
            choices.forEach { action ->
                TextButton({ review(action) },enabled = enabled,modifier = Modifier.fillMaxWidth()) {
                    Text(s(action.label))
                }
            }
        }
    }
}
