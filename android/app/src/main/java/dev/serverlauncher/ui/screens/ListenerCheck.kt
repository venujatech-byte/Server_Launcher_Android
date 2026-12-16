package dev.serverlauncher.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.data.ViewerListener
import dev.serverlauncher.data.viewerListener
import dev.serverlauncher.ui.nav.Actions

/** A host inventory read, never a connection to the selected port. */
@Composable
internal fun ListenerCheck(a: Actions, port: UShort) {
    ForegroundStatusCheck(a,port,s(R.string.viewer_check_listener,port.toInt()),R.string.viewer_listener_unavailable) { owner ->
        when (viewerListener(owner.listeners(),port)) {
            ViewerListener.None -> R.string.viewer_listener_none
            ViewerListener.Loopback -> R.string.viewer_listener_loopback
            ViewerListener.Wildcard -> R.string.viewer_listener_wildcard
            ViewerListener.Other -> R.string.viewer_listener_other
        }
    }
}
