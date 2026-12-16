package dev.serverlauncher.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.EngineReadiness

@Composable
internal fun DockerReadiness(a: Actions) {
    ForegroundStatusCheck(a,"docker-readiness",s(R.string.engine_check_requirements),R.string.engine_check_unavailable) { owner ->
        when (owner.dockerReadiness()) {
            EngineReadiness.CLI_MISSING -> R.string.engine_require_cli
            EngineReadiness.STANDARD_WRITABLE -> R.string.engine_standard_writable
            EngineReadiness.STANDARD_RESTRICTED -> R.string.engine_standard_restricted
            EngineReadiness.ROOTLESS_VISIBLE -> R.string.engine_rootless_visible
            EngineReadiness.NO_SOCKET_VISIBLE -> R.string.engine_socket_not_visible
        }
    }
}
