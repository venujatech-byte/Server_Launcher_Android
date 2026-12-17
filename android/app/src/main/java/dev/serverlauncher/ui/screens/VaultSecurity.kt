package dev.serverlauncher.ui.screens

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.protectionEnabled
import dev.serverlauncher.data.recoveryKeyShape
import dev.serverlauncher.data.rememberUnlock
import dev.serverlauncher.data.withVaultPassword
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.*

private enum class VaultStep { Options, Enroll, Change, Rotate, Save, Confirm }

@Composable
fun VaultSecurity(onBack: () -> Unit, onRelock: () -> Unit, canChange: Boolean) {
    val context = LocalContext.current
    val window = LocalActivity.current?.window
    val allowed by rememberUpdatedState(canChange)
    val relock by rememberUpdatedState(onRelock)
    val authorize = rememberUnlock()
    val form = rememberVaultForm()
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var step by remember { mutableStateOf(VaultStep.Options) }
    var review by remember { mutableStateOf<RecoveryReview?>(null) }
    var display by remember { mutableStateOf<ByteArray?>(null) }
    var revision by remember { mutableLongStateOf(0) }

    fun discard() {
        revision++
        display?.fill(0)
        display = null
        review?.run { cancel(); close() }
        review = null
        form.clear()
        step = VaultStep.Options
    }
    fun back() {
        if (!form.busy) {
            form.notice = 0
            if (step == VaultStep.Options) onBack() else discard()
        }
    }
    fun go(to: VaultStep) {
        if (!form.busy && allowed) {
            form.notice = 0
            step = to
        }
    }
    suspend fun commit(operation: () -> ProtectionStatus) {
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            check(allowed)
            val status = operation()
            // The write may have crossed its commit point while the activity
            // was closing. Never leave the previous workspace on screen.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                try {
                    val text = if (status == ProtectionStatus.UPDATED)
                        R.string.vault_relock else R.string.vault_check
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                } finally {
                    relock()
                }
            }
        }
    }
    fun submit() {
        if (!allowed || form.busy || enabled == null) return
        val action = step
        val version = revision
        if (action == VaultStep.Save) {
            if (display == null) {
                val secure = window != null && window.attributes.flags and FLAG_SECURE != 0
                if (secure) {
                    try {
                        display = checkNotNull(review).reveal()
                        return
                    } catch (_: Exception) { /* No second reveal. */ }
                }
                discard()
                form.notice = R.string.vault_review_failed
            } else {
                display?.fill(0)
                display = null
                step = VaultStep.Confirm
            }
            return
        }
        if ((action == VaultStep.Enroll || action == VaultStep.Change) && !form.validNewPassword()) return
        if (action == VaultStep.Confirm && !recoveryKeyShape(form.current.text)) {
            form.notice = R.string.vault_code_hint
            return
        }
        authorize {
            if (!allowed || step != action || version != revision) return@authorize
            form.run(if (action == VaultStep.Confirm) R.string.vault_review_failed else R.string.vault_failed) {
                when (action) {
                    VaultStep.Enroll, VaultStep.Rotate -> {
                        val replace = action == VaultStep.Rotate
                        val input = if (replace) form.current else form.password
                        var proposal: RecoveryReview? = null
                        try {
                            withVaultPassword(input.text) { bytes ->
                                withContext(Dispatchers.IO) {
                                    currentCoroutineContext().ensureActive()
                                    proposal = prepareVaultProtection(bytes, replace)
                                }
                            }
                            if (allowed && version == revision && step == action) {
                                // Keep this review window secure until it closes; its last frame may contain the key.
                                if (reviewCaptureEnabled) checkNotNull(window).addFlags(FLAG_SECURE)
                                review = checkNotNull(proposal)
                                proposal = null
                                step = VaultStep.Save
                            }
                        } finally {
                            proposal?.run { cancel(); close() }
                        }
                    }
                    VaultStep.Change -> withVaultPassword(form.current.text) { current ->
                        withVaultPassword(form.password.text) { next ->
                            commit { changeVaultPassphrase(current, next, recovering = false) }
                        }
                    }
                    VaultStep.Confirm -> {
                        val token = checkNotNull(review)
                        try {
                            withVaultPassword(form.current.text) { code ->
                                commit { token.confirm(code) }
                            }
                        } finally {
                            discard()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    BackHandler { back() }
    ProtectVaultScreen(::discard)
    LaunchedEffect(Unit) {
        form.run(R.string.vault_failed) { enabled = protectionEnabled(context) }
    }
    LaunchedEffect(canChange) { if (!canChange) discard() }
    LaunchedEffect(review) {
        val token = review ?: return@LaunchedEffect
        delay(180_000L)
        if (review === token && !form.busy) {
            discard()
            form.notice = R.string.vault_review_failed
        }
    }

    val title = when (step) {
        VaultStep.Options -> R.string.vault_title
        VaultStep.Enroll -> R.string.vault_enable
        VaultStep.Change -> R.string.vault_change
        VaultStep.Rotate -> R.string.vault_rotate
        VaultStep.Save -> R.string.vault_code
        VaultStep.Confirm -> R.string.vault_confirm
    }
    val action = when (step) {
        VaultStep.Options, VaultStep.Enroll -> R.string.vault_next
        VaultStep.Rotate -> R.string.vault_verify
        VaultStep.Change -> R.string.vault_save
        VaultStep.Save -> if (display == null) R.string.vault_reveal else R.string.vault_saved
        VaultStep.Confirm -> if (enabled == true) R.string.vault_replace else R.string.vault_enable
    }
    ScreenScaffold(s(title), s(R.string.archive_crumb), ::back, actions = {
        if (form.busy) VaultBusy()
        else if (canChange && step != VaultStep.Options) {
            BottomActions(s(action), ::submit, s(R.string.cancel_run), ::back,
                danger = step == VaultStep.Confirm && enabled == true)
        }
    }) {
        VaultNotice(form.notice)
        if (reviewCaptureEnabled && window != null && window.attributes.flags and FLAG_SECURE != 0) {
            InfoBanner(Tone.Info, s(R.string.ui_review_recovery_title), s(R.string.ui_review_reopen_screenshots))
            Spacer(Modifier.height(14.dp))
        }
        if (!canChange) {
            InfoBanner(Tone.Warn, s(R.string.archive_local_only), s(R.string.vault_local))
            Spacer(Modifier.height(12.dp))
        }
        if (step != VaultStep.Options && step != VaultStep.Change) {
            Stepper(listOf(s(R.string.vault_step_password), s(R.string.vault_step_code),
                s(R.string.vault_step_confirm)), when (step) {
                    VaultStep.Save -> 1
                    VaultStep.Confirm -> 2
                    else -> 0
                })
            Spacer(Modifier.height(12.dp))
        }
        when (step) {
            VaultStep.Options -> {
                when (enabled) {
                    true -> {
                        InfoBanner(Tone.Good, s(R.string.vault_on), s(R.string.vault_gate))
                        Spacer(Modifier.height(14.dp))
                        if (canChange) Card {
                            ListRow(R.drawable.ic_lock, s(R.string.vault_change), s(R.string.vault_change_hint),
                                onClick = { go(VaultStep.Change) })
                            ListRow(R.drawable.ic_key, s(R.string.vault_rotate), s(R.string.vault_rotate_hint),
                                onClick = { go(VaultStep.Rotate) })
                        }
                    }
                    false -> {
                        InfoBanner(Tone.Info, s(R.string.vault_existing), s(R.string.vault_existing_detail))
                        Spacer(Modifier.height(14.dp))
                        InfoBanner(Tone.Warn, s(R.string.vault_before), s(R.string.vault_warning))
                        if (canChange) {
                            Spacer(Modifier.height(14.dp))
                            Card {
                                ListRow(R.drawable.ic_shield, s(R.string.vault_enable), s(R.string.vault_enable_hint),
                                    onClick = { go(VaultStep.Enroll) })
                            }
                        }
                    }
                    null -> Unit
                }
                Text(s(R.string.vault_loss), Modifier.padding(12.dp), color = Muted, style = Body)
            }
            VaultStep.Enroll, VaultStep.Change -> {
                Card {
                    if (step == VaultStep.Change) VaultPasswordField(s(R.string.vault_current), form.current, !form.busy)
                    PassphrasePair(form)
                }
                Text(s(R.string.archive_short), Modifier.padding(12.dp), color = Muted, style = Body)
                InfoBanner(Tone.Warn, s(R.string.vault_before), s(if (step == VaultStep.Enroll)
                    R.string.vault_warning else R.string.vault_password_only))
            }
            VaultStep.Rotate -> {
                Card { VaultPasswordField(s(R.string.vault_current), form.current, !form.busy) }
                Spacer(Modifier.height(14.dp))
                InfoBanner(Tone.Warn, s(R.string.vault_keep), s(R.string.vault_replace_detail))
            }
            VaultStep.Save -> {
                Card {
                    ListRow(R.drawable.ic_key, s(R.string.vault_once), s(R.string.vault_gate))
                    display?.let { RecoveryGlyphs(it) }
                }
                Text(s(R.string.vault_once_hint), Modifier.padding(12.dp), color = Muted, style = Body)
                InfoBanner(Tone.Warn, s(R.string.vault_offline), s(R.string.vault_offline_hint))
            }
            VaultStep.Confirm -> {
                Card { VaultPasswordField(s(R.string.vault_reenter), form.current, !form.busy) }
                Spacer(Modifier.height(14.dp))
                InfoBanner(Tone.Info, s(R.string.vault_code_hint), s(if (enabled == true)
                    R.string.vault_replace_detail else R.string.vault_confirm_detail))
            }
        }
    }
}
