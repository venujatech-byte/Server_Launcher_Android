package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Label
import dev.serverlauncher.ui.theme.Muted
import uniffi.server_launcher_core.VncSystemUnits

/** Package installation and a system-unit snapshot are not removal eligibility. */
@Composable
internal fun VncRemovalEvidence(a: Actions, installed: Boolean?, canCheckUnits: Boolean, currentScope: () -> Boolean) {
    ManagerCard(s(R.string.manager_vnc_removal_evidence)) {
        Text(s(R.string.manager_vnc_dpkg),style = Label)
        Text(s(when (installed) {
            true -> R.string.manager_vnc_dpkg_installed
            false -> R.string.manager_vnc_dpkg_unknown
            null -> R.string.not_checked
        }),style = Body,color = Muted)
        Text(s(R.string.manager_vnc_units_title),style = Label)
        Text(s(R.string.manager_vnc_units_scope),style = Body,color = Muted)
        if (canCheckUnits) ForegroundStatusCheck(a,"tiger-vnc-system-units",s(R.string.manager_vnc_units_check),
            failed = R.string.manager_vnc_units_unknown,currentScope = currentScope) { session ->
            when (session.vncSystemUnits()) {
                VncSystemUnits.ACTIVE_OR_CHANGING -> R.string.manager_vnc_units_active
                VncSystemUnits.NONE_REPORTED -> R.string.manager_vnc_units_none
                VncSystemUnits.UNKNOWN -> R.string.manager_vnc_units_unknown
            }
        } else Text(s(R.string.not_checked),style = Body,color = Muted)
        VncBootUnitCheck(a,canCheckUnits,currentScope)
        Text(s(R.string.manager_vnc_removal_unavailable),style = Body,color = Muted)
    }
}
