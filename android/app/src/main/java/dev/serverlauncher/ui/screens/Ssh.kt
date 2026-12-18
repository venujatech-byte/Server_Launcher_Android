package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import uniffi.server_launcher_core.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

internal enum class SshLogin { Key, Password, Tailscale }

@Composable
internal fun SshMethod(method: SshLogin, adding: Boolean, port: Int?, select: (SshLogin) -> Unit) {
    SectionHeader(s(R.string.ssh_authentication))
    val options = listOfNotNull(s(R.string.ssh_key), s(R.string.password),
        if (adding && (port == 22 || method == SshLogin.Tailscale)) s(R.string.tail_method) else null)
    SegmentedTabs(options, method.ordinal) { select(SshLogin.entries[it]) }
    val hint = when {
        method == SshLogin.Tailscale -> R.string.tail_add
        method == SshLogin.Password -> R.string.ssh_password_hint
        !adding && port == 22 -> R.string.tail_hint
        else -> return
    }
    Text(s(hint), Modifier.padding(top = 10.dp), style = Body, color = Muted)
}

@Composable
internal fun Ssh(a: Actions, host: Host?, config: HostConfig, method: SshLogin, update: (HostConfig) -> Unit) {
    val password = method == SshLogin.Password
    val intervals = listOf(0,15,30,60,120)
    val index = intervals.indexOf(config.keepalive.toInt())
    val scoped = host?.takeIf {
        val target = it.config
        a.preview || it.id == a.workspace && target != null && target == a.connection?.host?.config &&
            target.unlock == config.unlock
    }
    val saved = scoped?.takeIf {
        val target = it.config
        a.preview || target?.strict == true && target.passwordAuth == password &&
            (!password || hasVerifiedRoute(true,target.address,it.info?.fingerprint))
    }
    Rows {
        if (method != SshLogin.Tailscale && (!password || saved != null && saved.identity?.hasPassword != true))
            IdentityField(a,saved,password)
        if (!a.preview) scoped?.takeIf { it.identity?.hasPassword == true }?.let { ForgetSshPassword(a,it) }
        FieldRow(s(R.string.keepalive),if (index == 0) s(R.string.off) else s(R.string.seconds,intervals[index]),
            last = true,onClick = { update(config.copy(keepalive = intervals[(index + 1) % intervals.size].toUShort())) }) { Glyph(R.drawable.ic_chevron_down,Blue) }
    }
    Spacer(Modifier.height(18.dp))
    Rows {
        ListRow(R.drawable.ic_shield,s(R.string.check_key),s(R.string.reject_key),Tone.Good) {
            Glyph(R.drawable.ic_lock,Green)
        }
        ToggleRow(R.drawable.ic_lock,s(R.string.require_unlock),s(R.string.before_loading),config.unlock) { update(config.copy(unlock = it)) }
    }
    if (!a.preview && method != SshLogin.Tailscale && saved != null) SudoPasswordEditor(a,saved)
    if (!a.preview && host != null) HostAutoSettings(a,host)
    if (method != SshLogin.Tailscale) {
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Good,s(if (password) R.string.verify_before else R.string.keep_private),s(R.string.trusted_channel))
    }
}

@Composable
private fun IdentityField(a: Actions, host: Host?, password: Boolean) {
    val context = LocalContext.current
    val identity = host?.identity
    val publicKey = identity?.publicKey
    var show by remember(host?.config) { mutableStateOf(false) }
    val pick = rememberIdentityPicker(a,host)
    val label = when {
        password && identity?.hasPassword == true -> s(R.string.password_saved)
        password -> s(R.string.import_password)
        !password && host != null && (publicKey != null || a.preview) -> s(R.string.key_label,host.name)
        host == null -> s(R.string.save_first)
        else -> s(R.string.choose_identity)
    }
    FieldRow(s(if (password) R.string.ssh_saved_optional else R.string.identity),label,onClick = {
        if (a.preview) a.go(Page.Placeholder) else if (host != null) show = true
    }) { Glyph(R.drawable.ic_key,Blue) }
    if (show && host != null) AlertDialog(onDismissRequest = { show = false },
        properties = identityDialog,
        title = { Text(s(R.string.identity)) },
        text = {
            Column {
                if (!password && publicKey != null) {
                    Text(identity?.fingerprint.orEmpty(),style = Mono)
                    TextButton({
                        if (context.copySensitive(context.getString(R.string.copy_key), publicKey)) show = false
                        else android.widget.Toast.makeText(context, "Clipboard unavailable.", android.widget.Toast.LENGTH_SHORT).show()
                    }) { Text(s(R.string.copy_key)) }
                } else if (password && identity?.hasPassword == true) Text(s(R.string.password_saved))
                else {
                    if (!password) TextButton({
                        show = false
                        a.identity { generateKey(host.id) }
                    }) { Text(s(R.string.create_key)) }
                    TextButton({ show = false; pick(if (password) IdentityFile.Password else IdentityFile.Key) }) {
                        Text(s(if (password) R.string.import_password else R.string.import_key))
                    }
                    if (!password) TextButton({ show = false; pick(IdentityFile.EncryptedKey) }) {
                        Text(s(R.string.encrypted_key))
                    }
                    Text(s(if (password) R.string.ssh_password_file_hint else R.string.import_notice),style = Body)
                }
            }
        },
        confirmButton = { TextButton({ show = false }) { Text(s(R.string.cancel_run)) } })
}

@Composable
private fun ForgetSshPassword(a: Actions, host: Host) {
    val config = host.config ?: return
    val pin = host.info?.fingerprint?.takeIf(String::isNotEmpty)
    var review by remember(config,pin) { mutableStateOf(false) }
    val latest by rememberUpdatedState(a)
    fun current() = !latest.preview && !latest.covered && latest.workspace == config.id &&
        latest.connection?.host?.config == config && latest.connection?.host?.identity?.hasPassword == true &&
        latest.connection?.host?.info?.fingerprint?.takeIf(String::isNotEmpty) == pin
    FieldRow(s(R.string.password_saved),s(R.string.ssh_password_forget),onClick = {
        if (current()) review = true
    }) { Glyph(R.drawable.ic_lock,Blue) }
    if (review && current()) AlertDialog(onDismissRequest = { review = false },properties = identityDialog,
        title = { Text(s(R.string.ssh_password_forget)) },
        text = { Text(accountEndpoint(config.address,config.port.toInt(),config.user) + "\n\n" +
            s(R.string.ssh_password_forget_notice),Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton({
                review = false
                if (current()) a.identity { setSshPassword(config,pin,null) }
            }) { Text(s(R.string.ssh_password_forget_confirm)) }
        },
        dismissButton = { TextButton({ review = false }) { Text(s(R.string.cancel_run)) } })
}
