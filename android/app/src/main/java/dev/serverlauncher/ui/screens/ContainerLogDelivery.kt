package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.displayedContainerLog
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Small
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

private class ContainerLogCopy(val text: String)

@Composable
internal fun ContainerLogDelivery(
    a: Actions, owner: Session?, id: String, shown: List<PanelRow>, save: (String) -> Unit, ownsVisit: () -> Boolean,
) {
    val entry = LocalLifecycleOwner.current
    val nav = LocalPickerNavigation.current
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val vault by VaultLease.owners.state.collectAsState()
    val current by rememberUpdatedState(a)
    val visit by rememberUpdatedState(ownsVisit)
    val ticket = vault.id
    val connection = a.connection
    val workspace = a.workspace
    var pending by remember(owner,connection,workspace,id,entry,ticket,vault.phase,a.covered,a.preview) {
        mutableStateOf<ContainerLogCopy?>(null)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { pending = null }
    fun owns() = owner != null && VaultLease.current(ticket) && !current.preview && !current.covered &&
        current.workspace == workspace && current.connection === connection && current.verifiedSession === owner &&
        view.isAttachedToWindow && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
        (nav == null || entry is NavBackStackEntry && nav.currentBackStackEntry === entry) && visit()

    val snapshot = pending
    if (snapshot != null) DockerLogCopyDialog(snapshot.text,close = { if (pending === snapshot) pending = null },
        owns = { pending === snapshot && owns() },title = R.string.engine_log_confirm_shown)
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({
            if (pending == null && shown.isNotEmpty() && window.isWindowFocused && view.hasWindowFocus() && owns())
                pending = ContainerLogCopy(displayedContainerLog(shown))
        },Modifier.weight(1f),enabled = shown.isNotEmpty() && window.isWindowFocused && owns()) {
            Text(s(R.string.engine_log_copy_shown),style = Small)
        }
        TextButton({ if (shown.isNotEmpty()) save(displayedContainerLog(shown)) },
            Modifier.weight(1f),enabled = shown.isNotEmpty()) {
            Text(s(R.string.engine_log_export),style = Small)
        }
    }
}
