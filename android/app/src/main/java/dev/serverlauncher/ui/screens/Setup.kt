package dev.serverlauncher.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.PERMISSION
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun Setup(a: Actions, previewInstalled: Boolean, onLinked: () -> Unit = { a.go(Page.Termux) }) {
    val pending = a.back
    val app = a.integration
    val installed = app?.installed ?: previewInstalled
    val allowed = app?.allowed == true
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val covered by rememberUpdatedState(a.covered)
    var probe by remember { mutableStateOf<Job?>(null) }
    val busy = probe != null
    val leave = { probe?.cancel(); a.back() }
    BackHandler(enabled = busy, onBack = leave)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { probe?.cancel() }
    LaunchedEffect(a.covered) { if (a.covered) probe?.cancel() }
    var failure by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        app?.refresh()
        failure = if (it && app?.allowed == true) null else context.getString(R.string.termux_permission_help)
    }
    fun open(intent: Intent) {
        if (app == null) pending()
        else try { context.startActivity(intent) }
        catch (_: RuntimeException) { failure = context.getString(R.string.termux_settings_missing) }
    }
    val install = { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/"))) }
    val settings = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))) }
    val grant: () -> Unit = {
        if (app == null) pending() else if (!installed) install() else if (allowed) settings()
        else try { permission.launch(PERMISSION) }
        catch (_: RuntimeException) { failure = context.getString(R.string.termux_permission_help) }
    }
    val verify: () -> Unit = {
        if (app == null) pending() else if (probe == null && !covered) {
            app.refresh()
            when {
                !app.installed -> failure = context.getString(R.string.termux_not_found)
                !app.allowed -> failure = context.getString(R.string.termux_permission_help)
                else -> {
                    failure = null
                    probe = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val verified = app.verify { !covered && lifecycle.currentState == Lifecycle.State.RESUMED }
                            ActivityLog.record(a.workspace, ActivityKind.Runtime,
                                if (verified) ActivityResultCode.Success else ActivityResultCode.Failed)
                            if (verified) onLinked() else failure = app.linkError
                        } finally { probe = null }
                    }
                    probe?.start()
                }
            }
        }
    }
    ScreenScaffold(s(R.string.link_termux), s(R.string.android_crumb), leave,
        trailing = { IconButton(settings) { Glyph(R.drawable.ic_settings, description = s(R.string.termux_settings)) } },
        actions = { BottomActions(s(if (busy) R.string.checking else R.string.check_access), verify,
            s(R.string.not_now), leave, icon = R.drawable.ic_refresh_cw, enabled = !busy && !covered) }) {
        Stepper(listOf(s(R.string.install), s(R.string.allow), s(R.string.verify_step)),
            if (allowed) 2 else if (installed) 1 else 0)
        Spacer(Modifier.height(18.dp))
        Card { ListRow(R.drawable.ic_terminal, s(R.string.integration), s(R.string.use_termux), Tone.Violet, large = true) }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.confirm_choices))
        Rows {
            ListRow(R.drawable.ic_check, s(R.string.install_termux), s(R.string.trusted),
                if (installed) Tone.Good else Tone.Quiet, install) {
                Glyph(if (installed) R.drawable.ic_check else R.drawable.ic_external_link, if (installed) Green else Blue)
            }
            ListRow(R.drawable.ic_key, s(R.string.grant), s(R.string.only_app), onClick = grant) {
                if (allowed) Glyph(R.drawable.ic_check, Green) else Text(s(R.string.allow), style = Small, color = Blue)
            }
            ListRow(R.drawable.ic_sliders_horizontal, s(R.string.external_enable), s(R.string.review_setting),
                onClick = { if (app == null) pending() else if (installed) app.open() else install() }) {
                Text(s(R.string.open), style = Small, color = Blue)
            }
        }
        Spacer(Modifier.height(18.dp))
        if (app != null) {
            Text(s(R.string.setting_help), style = Body, color = Muted)
            Spacer(Modifier.height(8.dp))
            Text(s(R.string.verify_info), style = Body, color = Muted)
            failure?.let { message ->
                Spacer(Modifier.height(10.dp))
                Text(message, style = Body, color = Red)
                if (installed && !allowed) TextButton(settings) { Text(s(R.string.termux_settings), color = Blue) }
            }
            Spacer(Modifier.height(12.dp))
        }
        InfoBanner(Tone.Warn, s(R.string.trusted_apps), s(R.string.trusted_detail))
    }
}
