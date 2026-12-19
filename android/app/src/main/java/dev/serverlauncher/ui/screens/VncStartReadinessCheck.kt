package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import uniffi.server_launcher_core.VncStartReadiness

/** Checks only the selected display. It neither approves Start nor performs a viewer login. */
@Composable
internal fun VncStartReadinessCheck(a: Actions, port: UShort, canCheck: Boolean, currentScope: () -> Boolean) {
    val display = (port.toInt() - 5900).takeIf { it in 1..99 }
    ManagerCard(s(R.string.manager_vnc_check_title)) {
        if (display == null) Text(s(R.string.manager_vnc_check_display_zero),style = Body,color = Muted)
        else {
            Text(s(R.string.manager_vnc_selected,display,port.toInt()),style = Body,color = Muted)
            if (canCheck) ForegroundStatusCheck(a,"vnc-start-readiness" to display,s(R.string.manager_vnc_check),
                failed = R.string.manager_vnc_check_unknown,currentScope = currentScope) { session ->
                when (session.vncStartReadiness(display.toUByte())) {
                    VncStartReadiness.OBSERVED -> R.string.manager_vnc_check_observed
                    VncStartReadiness.ACCOUNT -> R.string.manager_vnc_check_account
                    VncStartReadiness.UNSUPPORTED_HOST -> R.string.manager_vnc_check_unsupported
                    VncStartReadiness.PASSWORD_METADATA -> R.string.manager_vnc_check_password
                    VncStartReadiness.PACKAGED_TOOLS -> R.string.manager_vnc_check_tools
                    VncStartReadiness.MANDATORY_POLICY -> R.string.manager_vnc_check_policy
                    VncStartReadiness.DISPLAY_AVAILABILITY -> R.string.manager_vnc_check_display
                    VncStartReadiness.UNKNOWN -> R.string.manager_vnc_check_unknown
                }
            } else Text(s(R.string.not_checked),style = Body,color = Muted)
        }
    }
}
