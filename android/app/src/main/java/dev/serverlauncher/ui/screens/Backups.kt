package dev.serverlauncher.ui.screens

import android.net.Uri
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ArchiveReview
import uniffi.server_launcher_core.ArchiveSummary
import uniffi.server_launcher_core.RestoreStatus
import uniffi.server_launcher_core.inspectDeviceBackup

@OptIn(ExperimentalFoundationApi::class)
internal fun TextFieldState.forgetSecret() {
    clearText()
    undoState.clearHistory()
}

@Composable
internal fun VaultPasswordField(label: String, state: TextFieldState, enabled: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text(label, color = Dim, style = Small)
        BasicSecureTextField(
            state, Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(top = 10.dp)
                .semantics { contentDescription = label },
            enabled = enabled,
            inputTransformation = InputTransformation.maxLength(512),
            textObfuscationMode = TextObfuscationMode.Hidden,
            textStyle = type(16).copy(color = Ink),
            cursorBrush = SolidColor(Accent)
        )
    }
}

private fun stamp(seconds: ULong) =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds.toLong() * 1000))

@Composable
private fun ArchiveCounts(summary: ArchiveSummary) {
    InfoBanner(Tone.Good, s(R.string.archive_safe),
        if (summary.createdSeconds == 0uL) s(R.string.archive_safety) else stamp(summary.createdSeconds))
    Spacer(Modifier.height(14.dp))
    KeyValueCard(
        s(R.string.hosts) to summary.hosts.toString(),
        s(R.string.archive_count_projects) to summary.projects.toString(),
        s(R.string.archive_count_notes) to summary.notebooks.toString(),
        s(R.string.archive_count_credentials) to summary.credentials.toString(),
        s(R.string.archive_excluded) to summary.omittedCredentials.toString()
    )
    Spacer(Modifier.height(14.dp))
    InfoBanner(Tone.Warn, s(R.string.archive_warning), s(R.string.archive_warning_hint), R.drawable.ic_triangle_alert)
}

@Composable
fun Backups(onBack: () -> Unit, onRestored: () -> Unit, canRestore: Boolean) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val unlock = rememberUnlock()
    val allowed by rememberUpdatedState(canRestore)
    val afterRestore by rememberUpdatedState(onRestored)
    val window = LocalActivity.current?.window
    // The only saved screen state is the SAF choice; no password, approval or native object.
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val password = remember { TextFieldState() }
    val repeated = remember { TextFieldState() }
    var identities by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(VaultHistory()) }
    var review by remember { mutableStateOf<ArchiveReview?>(null) }
    var summary by remember { mutableStateOf<ArchiveSummary?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var phrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableIntStateOf(0) }

    fun clearSecret() {
        password.forgetSecret()
        repeated.forgetSecret()
    }
    fun reset() {
        clearSecret()
        selected = null
        exporting = false
        identities = false
        review = null
        summary = null
        confirming = false
        phrase = ""
        notice = 0
    }
    fun back() {
        if (!busy) {
            if (selected != null || review != null) reset() else onBack()
        }
    }
    fun work(failure: Int, operation: suspend () -> Unit) {
        if (busy || !scope.isActive) return
        notice = 0
        busy = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = failure
            } finally {
                busy = false
            }
        }
    }
    fun accept(candidate: ArchiveReview) {
        summary = candidate.summary()
        review = candidate
        selected = null
        identities = false
    }

    DisposableEffect(window) {
        val secureHere = window != null && (window.attributes.flags and FLAG_SECURE) == 0
        if (secureHere) window?.addFlags(FLAG_SECURE)
        onDispose {
            clearSecret()
            if (secureHere) window?.clearFlags(FLAG_SECURE)
        }
    }
    DisposableEffect(review) {
        val token = review
        onDispose { token?.cancel(); token?.close() }
    }
    BackHandler { back() }
    LaunchedEffect(Unit) {
        work(R.string.archive_schedule_failed) { history = context.vaultHistory() }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null) { reset(); exporting = true; selected = it.toString() }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { reset(); selected = it.toString() }
    }
    fun pick(save: Boolean) {
        if (busy || (!save && !allowed)) return
        try {
            if (save) {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                create.launch("server-launcher-$date.slbackup")
            } else open.launch(arrayOf("*/*"))
        } catch (_: RuntimeException) { notice = R.string.archive_picker_failed }
    }

    fun processDocument() {
        val uri = selected ?: return
        val save = exporting
        val include = identities
        if (busy || (!save && !allowed)) return
        if (password.text.length < 12) {
            notice = R.string.archive_short
            return
        }
        if (save && !password.text.contentEquals(repeated.text)) {
            notice = R.string.archive_mismatch
            return
        }
        unlock {
            if (uri == selected && save == exporting && include == identities && (save || allowed)) {
                work(if (save) R.string.archive_export_failed else R.string.archive_import_failed) {
                    try {
                        withVaultPassword(password.text) { bytes ->
                            clearSecret()
                            if (save) {
                                context.exportVaultDocument(Uri.parse(uri), bytes, include)
                                reset()
                                notice = R.string.archive_export_success
                            } else accept(context.reviewVaultDocument(Uri.parse(uri), bytes, include))
                        }
                    } catch (_: IllegalArgumentException) {
                        notice = R.string.archive_short
                    }
                }
            }
        }
    }
    fun commit() {
        val approved = review ?: return
        val typed = phrase
        if (busy || !allowed || !confirming || typed != "RESTORE") {
            notice = if (allowed) R.string.archive_type else R.string.archive_local_only
            return
        }
        unlock {
            if (review === approved && allowed && confirming && phrase == typed) {
                work(R.string.archive_review_failed) {
                    try {
                        withContext(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            val result = approved.confirm(typed)
                            // Even if the caller leaves during I/O, a completed swap must retire the UI.
                            withContext(NonCancellable + Dispatchers.Main.immediate) {
                                val text = when (result) {
                                    RestoreStatus.RESTORED -> R.string.archive_finished
                                    RestoreStatus.ROLLED_BACK -> R.string.archive_rolled_back
                                    RestoreStatus.CHECK_REQUIRED -> R.string.archive_inspect
                                }
                                try {
                                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                                } finally {
                                    afterRestore()
                                }
                            }
                        }
                    } finally { reset() }
                }
            }
        }
    }

    val counts = summary
    val title = when {
        confirming -> R.string.archive_confirm_title
        counts != null -> R.string.archive_review_title
        selected != null && exporting -> R.string.archive_create
        selected != null -> R.string.archive_restore
        else -> R.string.archive_title
    }
    ScreenScaffold(s(title), s(R.string.archive_crumb), ::back, actions = {
        when {
            busy -> {
                Text(s(R.string.archive_busy), color = Muted, style = Body, modifier = Modifier.padding(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
            }
            counts != null && canRestore -> BottomActions(
                s(if (confirming) R.string.archive_execute else R.string.archive_continue),
                { if (confirming) commit() else confirming = true },
                s(R.string.cancel_run), ::back, danger = confirming
            )
            selected != null && (exporting || canRestore) -> BottomActions(
                s(if (exporting) R.string.archive_export_action else R.string.archive_open_action),
                ::processDocument, s(R.string.cancel_run), ::back
            )
        }
    }) {
        if (notice != 0) {
            val good = notice == R.string.archive_export_success
            InfoBanner(if (good) Tone.Good else Tone.Warn,
                s(if (good) R.string.archive_verified else R.string.archive_notice), s(notice))
            Spacer(Modifier.height(14.dp))
        }
        if (!canRestore && !exporting) {
            InfoBanner(Tone.Warn, s(R.string.archive_local_only), s(R.string.archive_local_only_hint))
            Spacer(Modifier.height(14.dp))
        }
        if (!exporting && (selected != null || counts != null)) {
            Stepper(listOf(s(R.string.archive_step_open), s(R.string.archive_step_review),
                s(R.string.archive_step_restore)), if (confirming) 2 else if (counts != null) 1 else 0)
            Spacer(Modifier.height(12.dp))
        }
        when {
            counts != null -> {
                ArchiveCounts(counts)
                if (confirming) {
                    Spacer(Modifier.height(14.dp))
                    Card { FieldRow(s(R.string.archive_type), phrase, true,
                        onValue = { if (!busy) phrase = it.take(12) }) }
                }
            }
            selected != null -> {
                Card {
                    ListRow(R.drawable.ic_file_text, s(R.string.archive_selected), s(R.string.archive_selection_hint))
                    VaultPasswordField(s(R.string.archive_password), password, !busy)
                    if (exporting) VaultPasswordField(s(R.string.archive_confirm_password), repeated, !busy)
                }
                if (exporting) Text(s(R.string.archive_password_hint), Modifier.padding(12.dp), color = Muted, style = Body)
                Spacer(Modifier.height(12.dp))
                Card {
                    ToggleRow(R.drawable.ic_key, s(if (exporting) R.string.archive_identities_out else R.string.archive_identities_in),
                        s(R.string.archive_identity_warning), identities) { if (!busy) identities = it }
                }
                Spacer(Modifier.height(14.dp))
                InfoBanner(Tone.Info, s(R.string.archive_scope), s(R.string.archive_scope_hint))
            }
            else -> {
                Rows {
                    ListRow(R.drawable.ic_database, s(R.string.archive_create), s(R.string.archive_create_hint),
                        onClick = { pick(true) })
                    ListRow(R.drawable.ic_folder, s(R.string.archive_restore), s(R.string.archive_restore_hint),
                        tone = if (canRestore) Tone.Violet else Tone.Quiet,
                        onClick = if (canRestore) ({ pick(false) }) else null)
                }
                Spacer(Modifier.height(14.dp))
                Card {
                    ToggleRow(R.drawable.ic_refresh_cw, s(R.string.archive_auto), s(R.string.archive_auto_hint), history.automatic) {
                        work(R.string.archive_schedule_failed) {
                            context.setVaultCopies(it)
                            history = context.vaultHistory()
                        }
                    }
                    Text(s(R.string.archive_auto_note), Modifier.padding(16.dp, 4.dp, 16.dp, 14.dp), color = Muted, style = Body)
                }
                if (history.failed) Text(s(R.string.archive_schedule_failed), Modifier.padding(12.dp), color = Orange, style = Body)
                Spacer(Modifier.height(20.dp))
                SectionHeader(s(R.string.archive_history))
                if (history.copies.isEmpty() && !busy)
                    Text(s(R.string.archive_history_empty), color = Dim, style = Body)
                else Rows {
                    for (copy in history.copies) {
                        val safety = copy.createdSeconds == 0uL
                        val inspect: (() -> Unit)? = if (!copy.verified || !canRestore) null else ({
                            if (!busy && allowed) unlock {
                                if (allowed) work(R.string.archive_import_failed) {
                                    accept(withContext(Dispatchers.IO) { inspectDeviceBackup(copy.createdSeconds) })
                                }
                            }
                        })
                        ListRow(if (safety) R.drawable.ic_shield else R.drawable.ic_database,
                            if (safety) s(R.string.archive_safety) else stamp(copy.createdSeconds),
                            s(if (safety) R.string.archive_safety_hint else R.string.archive_managed),
                            if (copy.verified) Tone.Good else Tone.Warn, inspect) {
                            StatusChip(s(if (copy.verified) R.string.archive_verified else R.string.archive_unverified),
                                if (copy.verified) Tone.Good else Tone.Warn, false)
                        }
                    }
                }
            }
        }
    }
}
