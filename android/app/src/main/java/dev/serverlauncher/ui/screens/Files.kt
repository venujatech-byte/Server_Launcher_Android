package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.DocumentTransfer
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
fun Files(a: Actions, name: String) = key(a.workspace, a.connection) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val state = remember { FileWorkspace(a, scope, resolver) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(state, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.onStop()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); state.cancel() }
    }

    val choose = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        val folder = state.uploadFolder
        state.uploadFolder = null
        if (uris.isNotEmpty() && folder != null) state.reviewUpload(folder, uris)
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        val selected = state.receive
        state.receive = null
        if (uri != null && selected != null) state.copy(DocumentTransfer.Download(selected.folder, selected.entry, uri))
    }
    fun picker(action: () -> Unit) {
        if (a.preview || state.busy) return
        try { action(); return }
        catch (_: ActivityNotFoundException) { state.error = R.string.file_pick_failed }
        catch (_: SecurityException) { state.error = R.string.file_provider_error }
        state.receive = null
        state.uploadFolder = null
    }
    val upload: () -> Unit = {
        state.directory?.let { folder ->
            picker {
                state.uploadFolder = folder.path
                choose.launch(arrayOf("*/*"))
            }
        }
    }
    val download: (ReviewedFile) -> Unit = { selected ->
        picker { state.receive = selected; save.launch(selected.entry.name) }
    }
    state.review?.let { UploadReview(state, state.endpoint ?: name, it) }
    state.preview?.let { SftpTextPreview(state.endpoint ?: name,it) { state.preview = null } }
    val host = a.connection?.host
    val config = host?.config
    val subtitle = state.endpoint?.let { s(R.string.file_workspace,it) } ?: name
    ScreenScaffold(s(R.string.files), subtitle, a.back, scroll = false) {
        SegmentedTabs(listOf(s(R.string.file_remote),s(R.string.phone),s(R.string.file_transfers)),state.tab) {
            state.tab = it
        }
        Spacer(Modifier.height(14.dp))
        if (state.error != 0) Text(s(state.error),Modifier.padding(8.dp),style = Body,color = Red)
        if (state.notice != 0) Text(s(state.notice),Modifier.padding(8.dp),style = Body,color = Muted)
        if (state.busy && (state.tab != 2 || state.transfer == null)) {
            SectionHeader(s(R.string.file_busy),s(R.string.cancel_run),state::cancel)
        }
        when (state.tab) {
            0 -> when {
                config == null || a.preview -> BottomActions(s(R.string.select_linux),a.panel,icon = R.drawable.ic_server)
                !hasVerifiedRoute(config.strict, config.address, host.info?.fingerprint) -> {
                    InfoBanner(Tone.Warn,s(R.string.trust_needed),s(R.string.file_verify))
                    Spacer(Modifier.height(16.dp))
                    BottomActions(s(R.string.verify_host),{ a.go(Page.Overview) })
                }
                (if (config.passwordAuth) host.identity?.hasPassword != true else host.identity?.publicKey == null) ->
                    BottomActions(s(R.string.missing_identity),{ a.go(Page.Ssh) })
                else -> RemoteFiles(state,config.directory,upload,download)
            }
            1 -> PhoneFiles(state,a.preview,upload)
            else -> Transfers(state)
        }
    }
}
