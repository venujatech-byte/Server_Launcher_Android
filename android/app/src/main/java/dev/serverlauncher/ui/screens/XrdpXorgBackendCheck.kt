package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import uniffi.server_launcher_core.XrdpXorgBackend

/** Read package and file metadata only, independent of the listener and handshake. */
@Composable
internal fun XrdpXorgBackendCheck(a: Actions, canCheck: Boolean, currentScope: () -> Boolean) {
    ManagerCard(s(R.string.manager_xrdp_xorg_title)) {
        Text(s(R.string.manager_xrdp_xorg_scope),style = Body,color = Muted)
        if (canCheck) ForegroundStatusCheck(a,"xrdp-xorg-backend",s(R.string.manager_xrdp_xorg_check),
            failed = R.string.manager_xrdp_xorg_unknown,currentScope = currentScope) { session ->
            when (session.xrdpXorgBackend()) {
                XrdpXorgBackend.OBSERVED -> R.string.manager_xrdp_xorg_observed
                XrdpXorgBackend.PACKAGE_NOT_VERIFIED -> R.string.manager_xrdp_xorg_package
                XrdpXorgBackend.MODULES_NOT_VERIFIED -> R.string.manager_xrdp_xorg_modules
                XrdpXorgBackend.XORG_NOT_VERIFIED -> R.string.manager_xrdp_xorg_binary
                XrdpXorgBackend.MANUAL -> R.string.manager_xrdp_xorg_manual
                XrdpXorgBackend.UNKNOWN -> R.string.manager_xrdp_xorg_unknown
            }
        } else Text(s(R.string.not_checked),style = Body,color = Muted)
    }
}
