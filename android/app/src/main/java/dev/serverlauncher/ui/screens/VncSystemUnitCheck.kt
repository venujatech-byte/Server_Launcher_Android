package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import uniffi.server_launcher_core.VncSystemUnits

@Composable
internal fun VncSystemUnitCheck(a: Actions, currentScope: () -> Boolean) {
    ManagerCard(s(R.string.manager_vnc_units_title)) {
        Text(s(R.string.manager_vnc_units_scope),style = Body,color = Muted)
        ForegroundStatusCheck(a,"tiger-vnc-system-units",s(R.string.manager_vnc_units_check),
            failed = R.string.manager_vnc_units_unknown,currentScope = currentScope) { session ->
            when (session.vncSystemUnits()) {
                VncSystemUnits.ACTIVE_OR_CHANGING -> R.string.manager_vnc_units_active
                VncSystemUnits.NONE_REPORTED -> R.string.manager_vnc_units_none
                VncSystemUnits.UNKNOWN -> R.string.manager_vnc_units_unknown
            }
        }
    }
}
