package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.ui.kit.protectedDialogPolicy
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.importIdentity
import uniffi.server_launcher_core.importSshPassword

internal val identityDialog = DialogProperties(securePolicy = protectedDialogPolicy)
private class Selection(val choice: FileChoice.Identity, val uri: Uri)
private class PasswordDocumentUnavailable : Exception()

/** No document bytes are opened on picker return. Confirm the saved account first. */
@Composable
internal fun rememberIdentityPicker(a: Actions, host: Host?): (IdentityFile) -> Unit {
    val target = FileScope.current(a).let { if (host == null) it.copy(id = null) else it }
    val current by rememberUpdatedState(target)
    val latest by rememberUpdatedState(a)
    val unlock = rememberHostUnlock(a)
    val lifetime = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resolver = LocalContext.current.contentResolver
    var review by remember(target) { mutableStateOf<Selection?>(null) }
    var failure by remember(target) { mutableIntStateOf(0) }
    var importing by remember(target) { mutableStateOf(false) }
    var importWork by remember(target) { mutableStateOf<Job?>(null) }
    val pick = rememberScopedPicker(a,target,importing,{ error ->
        failure = when (error) {
            R.string.file_pick_failed -> R.string.identity_picker_unavailable
            R.string.file_provider_error -> R.string.identity_picker_denied
            else -> R.string.identity_pick_expired
        }
    }) { choice,documents ->
        if (choice is FileChoice.Identity && target.permits(choice)) review = Selection(choice,documents.single())
        else failure = R.string.identity_pick_expired
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { importWork?.cancel() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { review = null }
    if (importing) Text(s(R.string.file_busy),style = Body,color = Muted)
    else if (failure != 0) Text(s(failure),style = Body,color = Red)
    val selected = review
    val config = host?.config
    if (selected != null && config != null) {
        val method = selected.choice.method
        val next = method == IdentityFile.EncryptedKey
        val title = when (method) {
            IdentityFile.EncryptedKey -> R.string.passphrase_file
            IdentityFile.Passphrase -> R.string.encrypted_key
            IdentityFile.Key -> R.string.import_key
            IdentityFile.Password -> R.string.import_password
        }
        fun importPassword() {
            val owner = a.connection
            val approved = config.copy()
            val pin = target.pin
            fun eligible() = owner != null && pin != null && lifetime.isActive &&
                !latest.preview && !latest.covered && current == target && latest.connection === owner &&
                owner.host.config == approved && owner.host.info?.fingerprint == pin
            val start = start@{
                if (importing) return@start
                if (!eligible() || lifecycle.currentState != Lifecycle.State.RESUMED) {
                    failure = R.string.identity_pick_expired
                    return@start
                }
                val write = latest.writeCredential
                if (write == null) {
                    failure = R.string.ssh_vault_save_failed
                    return@start
                }
                importing = true
                importWork = lifetime.launch {
                    try {
                        val job = currentCoroutineContext()
                        val saved = write {
                            job.ensureActive()
                            check(eligible())
                            val document = try { resolver.openFileDescriptor(selected.uri,"r") }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { throw PasswordDocumentUnavailable() }
                            document?.use {
                                job.ensureActive()
                                check(eligible())
                                importSshPassword(approved,checkNotNull(pin),it.fd)
                            } ?: throw PasswordDocumentUnavailable()
                        }
                        if (!saved && eligible()) failure = R.string.identity_password_import_failed
                    } catch (e: CancellationException) { throw e }
                    catch (_: PasswordDocumentUnavailable) {
                        if (eligible()) failure = R.string.identity_password_unreadable
                    } catch (_: Exception) {
                        if (eligible()) failure = R.string.identity_password_import_failed
                    } finally { importing = false }
                }
            }
            if (approved.unlock) unlock(start) else start()
        }
        val confirm = confirm@{
            if (review !== selected) return@confirm
            review = null
            if (a.preview || a.covered || current != target || lifecycle.currentState != Lifecycle.State.RESUMED) {
                failure = R.string.identity_pick_expired
            } else if (next) {
                pick(FileChoice.Identity(IdentityFile.Passphrase,selected.uri))
            } else if (method == IdentityFile.Password) importPassword()
            else a.identity {
                // Recheck after the optional device unlock and any slow document-provider call.
                check(lifetime.isActive && current == target)
                val key = selected.choice.encryptedKey
                checkNotNull(resolver.openFileDescriptor(key ?: selected.uri,"r")).use { file ->
                    key?.let { checkNotNull(resolver.openFileDescriptor(selected.uri,"r")) }.use { pass ->
                        check(lifetime.isActive && current == target)
                        importIdentity(config.id,file.fd,false,pass?.fd)
                    }
                }
            }
        }
        AlertDialog(onDismissRequest = { review = null },properties = identityDialog,containerColor = SurfaceColor,
            title = { Text(s(title)) },
            text = {
                val account = accountEndpoint(config.address,config.port.toInt(),config.user)
                Text(if (method == IdentityFile.Password) account + "\n" + target.pin + "\n\n" + s(R.string.ssh_password_file_hint)
                    else account + "\n\n" + s(R.string.import_notice),Modifier.verticalScroll(rememberScrollState()))
            },
            dismissButton = { TextButton({ review = null }) { Text(s(R.string.cancel_run)) } },
            confirmButton = { TextButton(confirm) { Text(s(if (next) R.string.open else R.string.identity_import)) } })
    }
    return { method ->
        if (!importing) { failure = 0; pick(FileChoice.Identity(method)) }
    }
}
