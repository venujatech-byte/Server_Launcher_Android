package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.recoveryKeyShape
import dev.serverlauncher.data.rememberUnlock
import dev.serverlauncher.data.withVaultPassword
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ProtectionStatus
import uniffi.server_launcher_core.Workspaces
import uniffi.server_launcher_core.changeVaultPassphrase
import uniffi.server_launcher_core.unlockProtectedVault
import uniffi.server_launcher_core.workspaces

private enum class Login { Password, Recovery, Review }

/** Recovery can replace a password, never start a session. */
@Composable
fun VaultUnlock(onOpened: (Workspaces) -> Unit, ticket: Long) = key(ticket) {
    val form = rememberVaultForm()
    val activity = LocalActivity.current
    val opened by rememberUpdatedState(onOpened)
    val authorize = rememberUnlock()
    var step by remember { mutableStateOf(Login.Password) }

    fun reset() {
        form.clear()
        form.notice = 0
        step = Login.Password
    }
    fun back() {
        if (!form.busy) {
            if (step != Login.Password) reset() else activity?.finish()
        }
    }
    fun submit() {
        if (form.busy || !VaultLease.current(ticket)) return
        if (step == Login.Recovery) {
            if (!recoveryKeyShape(form.current.text)) form.notice = R.string.vault_code_hint
            else if (form.validNewPassword()) step = Login.Review
            return
        }
        val operation = step
        authorize {
            if (step != operation || !VaultLease.current(ticket)) return@authorize
            form.run(R.string.vault_login_failed) {
                withVaultPassword(form.current.text) { current ->
                    if (operation == Login.Password) {
                        val data = withContext(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            VaultLease.install(ticket) {
                                check(VaultLease.current(ticket))
                                unlockProtectedVault(current)
                                check(VaultLease.current(ticket))
                                workspaces()
                            }
                        }
                        if (data != null && VaultLease.current(ticket)) {
                            form.clear()
                            opened(data)
                        }
                    } else {
                        try {
                            val status = withVaultPassword(form.password.text) { next ->
                                withContext(Dispatchers.IO) {
                                    currentCoroutineContext().ensureActive()
                                    check(VaultLease.current(ticket))
                                    changeVaultPassphrase(current, next, recovering = true)
                                }
                            }
                            if (VaultLease.current(ticket)) {
                                form.notice = if (status == ProtectionStatus.UPDATED)
                                    R.string.vault_reset_done else R.string.vault_check
                            }
                        } finally {
                            step = Login.Password
                        }
                    }
                }
            }
        }
    }

    BackHandler { back() }
    ProtectVaultScreen(::reset)
    val title = when (step) {
        Login.Password -> R.string.vault_unlock_title
        Login.Recovery -> R.string.vault_access
        Login.Review -> R.string.vault_review
    }
    ScreenScaffold(s(title), s(R.string.vault_locked), ::back, actions = {
        when {
            form.busy -> VaultBusy()
            step == Login.Password -> BottomActions(s(R.string.vault_unlock), ::submit, icon = R.drawable.ic_lock)
            else -> BottomActions(s(if (step == Login.Review) R.string.vault_reset else R.string.vault_review),
                ::submit, s(R.string.cancel_run), ::back, danger = step == Login.Review)
        }
    }) {
        VaultNotice(form.notice)
        when (step) {
            Login.Password -> {
                Card {
                    ListRow(R.drawable.ic_shield, s(R.string.vault_private), s(R.string.vault_gate))
                    VaultPasswordField(s(R.string.vault_password), form.current, !form.busy)
                }
                Spacer(Modifier.height(14.dp))
                Card {
                    ListRow(R.drawable.ic_key, s(R.string.vault_forgot), s(R.string.vault_access_hint), onClick = {
                        if (!form.busy) { reset(); step = Login.Recovery }
                    })
                }
            }
            Login.Recovery -> {
                Card {
                    VaultPasswordField(s(R.string.vault_code), form.current, !form.busy)
                    PassphrasePair(form)
                }
                Text(s(R.string.archive_short), Modifier.padding(12.dp), color = Muted, style = Body)
                InfoBanner(Tone.Info, s(R.string.vault_code_hint), s(R.string.vault_no_bypass))
            }
            Login.Review -> {
                InfoBanner(Tone.Warn, s(R.string.vault_reset), s(R.string.vault_reset_detail))
                Spacer(Modifier.height(12.dp))
                KeyValueCard(s(R.string.vault_scope) to s(R.string.vault_phone),
                    s(R.string.vault_code) to s(R.string.vault_preserved),
                    s(R.string.archive_title) to s(R.string.vault_preserved))
            }
        }
    }
}
