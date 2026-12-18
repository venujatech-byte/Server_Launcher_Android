package dev.serverlauncher.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.ManagerReadiness

@Composable
internal fun ServiceManagerCheck(a: Actions, user: Boolean, currentScope: () -> Boolean = { true }) {
    ForegroundStatusCheck(a,user,s(R.string.service_manager_check),currentScope = currentScope) { owner ->
        readinessLabel(owner.systemdReadiness(user))
    }
}

private fun readinessLabel(state: ManagerReadiness): Int = when (state) {
    ManagerReadiness.CLI_MISSING -> R.string.service_manager_missing
    ManagerReadiness.UNAVAILABLE -> R.string.service_manager_unavailable
    ManagerReadiness.RUNNING -> R.string.service_manager_running
    ManagerReadiness.DEGRADED -> R.string.service_manager_degraded
    ManagerReadiness.OTHER_STATE -> R.string.service_manager_other
}
