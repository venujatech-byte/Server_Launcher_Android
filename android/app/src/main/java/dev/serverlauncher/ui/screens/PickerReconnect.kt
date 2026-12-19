package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LocalManagedSshPending
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.*

/** SSH retired when SAF took over. Ask only for the original authentication method. */
@Composable
internal fun FrameReconnect(
    a: Actions,
    password: suspend (HostConfig,String,ByteArray) -> Session = ::connectWithPassword,
    tailscale: suspend (HostConfig,String,TailscaleCheck) -> Session = ::connectTailscale,
) = VerifiedReconnect(a, R.string.vnc_need_ssh, password, tailscale)

/** Continue this route's existing authentication only, after an explicit tap. */
@Composable
internal fun VerifiedReconnect(
    a: Actions, setupLabel: Int,
    password: suspend (HostConfig,String,ByteArray) -> Session = ::connectWithPassword,
    tailscale: suspend (HostConfig,String,TailscaleCheck) -> Session = ::connectTailscale,
) {
    val owner = a.connection ?: return
    val route = FileScope.current(a)
    if (a.preview || a.covered || a.deviceWorkspace || a.verifiedSession != null || LocalManagedSshPending.current) return
    if (!route.permits(FileChoice.FramePng) || owner.error == R.string.trust_needed) {
        TextButton({ a.go(Page.Overview) }) { Text(s(setupLabel)) }
        return
    }
    key(owner,route) {
        when (route.login) {
            SshReauth.Tailscale -> TailscaleSsh(a,owner,tailscale)
            SshReauth.PasswordOnce -> {
                val prompt = rememberSshPassword(a,true,authenticate = password)
                TextButton(prompt,enabled = !owner.busy) { Text(s(R.string.ssh_enter_password)) }
            }
            SshReauth.Saved -> {
                val latest by rememberUpdatedState(a)
                val active = LocalLifecycleOwner.current
                val nav = LocalPickerNavigation.current
                val entry = active as? NavBackStackEntry
                val ticket = remember(owner,route) { VaultLease.owners.state.value.id }
                val scope = rememberCoroutineScope()
                val unlock = rememberHostUnlock(a)
                fun canConnect() = active.lifecycle.currentState == Lifecycle.State.RESUMED &&
                    (nav == null || entry != null && nav.currentBackStackEntry === entry) &&
                    VaultLease.current(ticket) && !latest.covered && !latest.preview &&
                    latest.connection === owner && FileScope.current(latest) == route &&
                    !owner.busy && latest.verifiedSession == null && owner.error != R.string.trust_needed
                val connect: () -> Unit = { scope.launch {
                    if (canConnect()) owner.load(unlocked = route.unlock == true)
                } }
                TextButton({
                    if (canConnect()) {
                        if (route.unlock == true) unlock(connect) else connect()
                    }
                },enabled = !owner.busy) {
                    Text(s(R.string.png_connect))
                }
            }
        }
        if (owner.busy) Text(s(R.string.connecting),style = Body,color = Muted)
        else if (owner.error != 0) Text(s(owner.error),style = Body,color = Red)
    }
}
