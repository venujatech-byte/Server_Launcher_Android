package dev.serverlauncher.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ArchiveReview
import uniffi.server_launcher_core.RestoreStatus
import uniffi.server_launcher_core.inspectArchive
import uniffi.server_launcher_core.inspectDeviceBackup

@Composable
fun Backups(onBack: () -> Unit, onRestored: () -> Unit, canRestore: Boolean) {
    val context = LocalContext.current.applicationContext
    val form = rememberVaultForm()
    val unlock = rememberUnlock()
    val allowed by rememberUpdatedState(canRestore)
    val afterRestore by rememberUpdatedState(onRestored)
    var revision by remember { mutableLongStateOf(0) }
    // The only saved screen state is the SAF choice; no password, approval or native object.
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var identities by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(VaultHistory()) }
    var review by remember { mutableStateOf<ArchiveReview?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var phrase by remember { mutableStateOf("") }

    fun reset(keepDocument: Boolean = false) {
        revision++
        form.clear()
        form.notice = 0
        if (!keepDocument) {
            selected = null
            exporting = false
        }
        identities = false
        review?.run { cancel(); close() }
        review = null
        confirming = false
        phrase = ""
    }
    fun back() {
        if (!form.busy) {
            if (selected != null || review != null) reset() else onBack()
        }
    }
    // Own the native token before crossing back to Main. Cancellation between
    // the two dispatchers must never leave a full candidate waiting for GC.
    suspend fun inspect(version: Long, load: suspend () -> ArchiveReview) {
        var proposed: ArchiveReview? = null
        try {
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                check(version == revision && allowed)
                proposed = load()
            }
            if (version == revision && allowed) {
                review = proposed
                proposed = null
                selected = null
                identities = false
            }
        } finally {
            proposed?.run { cancel(); close() }
        }
    }

    ProtectVaultScreen { reset(keepDocument = true) }
    LaunchedEffect(canRestore) { if (!canRestore && !exporting) reset(keepDocument = true) }
    LaunchedEffect(review) {
        val pending = review ?: return@LaunchedEffect
        delay(180_000L)
        if (pending === review && !form.busy) {
            reset()
            form.notice = R.string.archive_review_failed
        }
    }
    BackHandler { back() }
    LaunchedEffect(Unit) {
        form.run(R.string.archive_schedule_failed) { history = context.vaultHistory() }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null) { reset(); exporting = true; selected = it.toString() }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { reset(); selected = it.toString() }
    }
    fun pick(save: Boolean) {
        if (form.busy || (!save && !allowed)) return
        try {
            if (save) {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                create.launch("server-launcher-$date.slbackup")
            } else open.launch(arrayOf("*/*"))
        } catch (_: RuntimeException) { form.notice = R.string.archive_picker_failed }
    }

    fun processDocument() {
        val uri = selected ?: return
        val save = exporting
        val include = identities
        if (form.busy || (!save && !allowed)) return
        if (!form.validNewPassword(confirm = save)) return
        val version = revision
        unlock {
            if (version != revision || uri != selected || save != exporting || include != identities ||
                (!save && !allowed)) return@unlock
            form.run(if (save) R.string.archive_export_failed else R.string.archive_import_failed) {
                val current = { version == revision && (save || allowed) }
                val document = Uri.parse(uri)
                val source = if (save) null else context.readVaultDocument(document, current)
                if (!current()) return@run
                withVaultPassword(form.password.text) { bytes ->
                    form.clear()
                    if (source == null) {
                        context.exportVaultDocument(document, bytes, include, current)
                        if (version == revision) {
                            reset()
                            form.notice = R.string.archive_export_success
                        }
                    } else inspect(version) { inspectArchive(source, bytes, include) }
                }
            }
        }
    }

    fun inspectLocal(seconds: ULong) {
        if (form.busy || !allowed) return
        val version = revision
        unlock {
            if (allowed && version == revision) form.run(R.string.archive_import_failed) {
                inspect(version) { inspectDeviceBackup(seconds) }
            }
        }
    }
    fun commit() {
        val approved = review ?: return
        val typed = phrase
        if (form.busy || !allowed || !confirming || typed != "RESTORE") {
            form.notice = if (allowed) R.string.archive_type else R.string.archive_local_only
            return
        }
        unlock {
            if (review === approved && allowed && confirming && phrase == typed) {
                form.run(R.string.archive_review_failed) {
                    try {
                        withContext(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            check(allowed && review === approved && confirming && phrase == typed)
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

    val counts = remember(review) { review?.summary() }
    val title = when {
        confirming -> R.string.archive_confirm_title
        counts != null -> R.string.archive_review_title
        selected != null && exporting -> R.string.archive_create
        selected != null -> R.string.archive_restore
        else -> R.string.archive_title
    }
    ScreenScaffold(s(title), s(R.string.archive_crumb), ::back, actions = {
        when {
            form.busy -> VaultBusy(R.string.archive_busy)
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
        if (form.notice != 0) {
            val good = form.notice == R.string.archive_export_success
            InfoBanner(if (good) Tone.Good else Tone.Warn,
                s(if (good) R.string.archive_verified else R.string.archive_notice), s(form.notice))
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
                        onValue = { if (!form.busy) phrase = it.take(12) }) }
                }
            }
            selected != null -> {
                Card {
                    ListRow(R.drawable.ic_file_text, s(R.string.archive_selected), s(R.string.archive_selection_hint))
                    VaultPasswordField(s(R.string.archive_password), form.password, !form.busy)
                    if (exporting) VaultPasswordField(s(R.string.archive_confirm_password), form.repeated, !form.busy)
                }
                if (exporting) Text(s(R.string.archive_password_hint), Modifier.padding(12.dp), color = Muted, style = Body)
                Spacer(Modifier.height(12.dp))
                Card {
                    ToggleRow(R.drawable.ic_key, s(if (exporting) R.string.archive_identities_out else R.string.archive_identities_in),
                        s(R.string.archive_identity_warning), identities) { if (!form.busy) identities = it }
                }
                Spacer(Modifier.height(14.dp))
                InfoBanner(Tone.Info, s(R.string.archive_scope), s(R.string.archive_scope_hint))
            }
            else -> BackupRows(history, form.busy, canRestore, ::pick, { enabled ->
                form.run(R.string.archive_schedule_failed) {
                    context.setVaultCopies(enabled)
                    history = context.vaultHistory()
                }
            }, ::inspectLocal)
        }
    }
}
