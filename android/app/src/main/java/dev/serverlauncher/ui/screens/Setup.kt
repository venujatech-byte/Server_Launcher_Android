package dev.serverlauncher.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.PERMISSION
import dev.serverlauncher.data.TERMUX_PACKAGE
import dev.serverlauncher.data.TermuxBinding
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class SetupFailure(val reason: String, val service: TermuxBinding?, val allowed: Boolean)

@Composable
fun Setup(a: Actions, previewInstalled: Boolean, initialFailure: String? = null,
          onLinked: () -> Unit = { a.go(Page.Termux) }) {
    val pending = a.back
    val app = a.integration
    val installed = app?.installed ?: previewInstalled
    val state = app?.serviceState
    val allowed = app?.allowed == true
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val covered by rememberUpdatedState(a.covered)
    val steps = remember { BringIntoViewRequester() }
    val stepsFocus = remember { FocusRequester() }
    var probe by remember { mutableStateOf<Job?>(null) }
    val busy = probe != null
    val leave = { probe?.cancel(); a.back() }
    BackHandler(enabled = busy, onBack = leave)
    // Bind each visible message to the state it actually describes, including a failed start
    // that revealed a permission or package change. A later change must clear that message.
    var issue by remember(app) { mutableStateOf(initialFailure?.let { SetupFailure(it,state,allowed) }) }
    fun showFailure(reason: String?) {
        issue = reason?.let { SetupFailure(it,app?.serviceState,app?.allowed == true) }
    }
    val failure = issue?.takeIf { it.service == state && it.allowed == allowed }?.reason
    LaunchedEffect(state,allowed) {
        if (issue?.let { it.service != state || it.allowed != allowed } == true) issue = null
    }
    fun interruptCheck() {
        if (probe != null) showFailure(context.getString(R.string.termux_probe_interrupted))
        probe?.cancel()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { interruptCheck() }
    LaunchedEffect(a.covered) { if (a.covered) interruptCheck() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        app?.refresh()
        showFailure(if (it && app?.allowed == true) null else context.getString(R.string.termux_permission_help))
    }
    fun open(intent: Intent) {
        if (app == null) pending()
        else try { context.startActivity(intent) }
        catch (_: RuntimeException) { showFailure(context.getString(R.string.termux_settings_missing)) }
    }
    fun details(id: String) = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$id")))
    val settings = { details(context.packageName) }
    val firstStep: () -> Unit = {
        when (state) {
            null -> pending()
            TermuxBinding.Disabled -> details(TERMUX_PACKAGE)
            TermuxBinding.Secondary -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-packages/wiki/Termux-execution-environment")))
            TermuxBinding.Unsupported -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-app#installation")))
            TermuxBinding.Missing -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")))
            is TermuxBinding.Ready -> app?.open()
        }
    }
    val grant: () -> Unit = {
        app?.refresh()
        when {
            app == null -> pending()
            !app.installed -> showFailure(context.getString(R.string.termux_not_found))
            app.allowed -> settings()
            else -> try { permission.launch(PERMISSION) }
            catch (_: RuntimeException) { showFailure(context.getString(R.string.termux_permission_help)) }
        }
    }
    val primary = when {
        app == null -> R.string.check_access
        state == TermuxBinding.Missing -> R.string.install_termux
        state == TermuxBinding.Disabled -> R.string.termux_enable
        state == TermuxBinding.Secondary -> R.string.termux_profiles_help
        state == TermuxBinding.Unsupported -> R.string.termux_builds
        !allowed -> R.string.grant
        else -> R.string.check_access
    }
    val verify: () -> Unit = {
        if (app == null) pending() else if (probe == null && !covered) {
            app.refresh()
            when {
                !app.installed -> showFailure(context.getString(R.string.termux_not_found))
                !app.allowed -> showFailure(context.getString(R.string.termux_permission_help))
                else -> {
                    showFailure(null)
                    probe = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val verified = app.verify { !covered && lifecycle.currentState == Lifecycle.State.RESUMED }
                            ActivityLog.record(a.workspace, ActivityKind.Runtime,
                                if (verified) ActivityResultCode.Success else ActivityResultCode.Failed)
                            if (verified) onLinked()
                            else showFailure(app.linkError ?: context.getString(R.string.termux_probe_interrupted))
                        } finally { probe = null }
                    }
                    probe?.start()
                }
            }
        }
    }
    ScreenScaffold(s(R.string.link_termux), s(R.string.android_crumb), leave,
        trailing = { IconButton(settings) { Glyph(R.drawable.ic_settings, description = s(R.string.termux_settings)) } },
        actions = { BottomActions(s(if (busy) R.string.checking else primary),
            when { !installed -> firstStep; !allowed -> grant; else -> verify },
            s(R.string.not_now), leave, icon = if (allowed) R.drawable.ic_refresh_cw else null,
            enabled = !busy && !covered) }) {
        Stepper(listOf(s(R.string.install), s(R.string.allow), s(R.string.verify_step)),
            if (allowed) 2 else if (installed) 1 else 0)
        Spacer(Modifier.height(18.dp))
        failure?.let { message ->
            Spacer(Modifier.height(10.dp))
            val reveal = remember { BringIntoViewRequester() }
            Text(message, Modifier.bringIntoViewRequester(reveal).semantics { liveRegion = LiveRegionMode.Polite },
                style = Body, color = Red)
            LaunchedEffect(message) {
                withFrameNanos { } // Let a newly inserted error acquire layout coordinates.
                reveal.bringIntoView()
            }
            if (installed && !allowed) TextButton(settings) { Text(s(R.string.termux_settings), color = Blue) }
        }
        if (!installed && app != null) {
            val problem = when (state) {
                TermuxBinding.Disabled -> R.string.termux_disabled
                TermuxBinding.Secondary -> R.string.termux_profile_wrong
                TermuxBinding.Unsupported -> R.string.termux_unsupported
                else -> R.string.termux_not_found
            }
            InfoBanner(Tone.Warn, s(R.string.termux), s(problem))
        } else {
            SectionHeader(s(R.string.confirm_choices))
            val version = (state as? TermuxBinding.Ready)?.version
            val openLabel = if (version == null) s(R.string.open_termux) else s(R.string.open_termux_version, version)
            Rows {
                ListRow(R.drawable.ic_terminal, openLabel, s(R.string.termux_first_run),
                    Tone.Good, if (busy) null else firstStep)
                ListRow(R.drawable.ic_key, s(R.string.grant), s(R.string.only_app), onClick = if (busy) null else grant) {
                    if (allowed) Glyph(R.drawable.ic_check, Green) else Text(s(R.string.allow), style = Small, color = Blue)
                }
                ListRow(R.drawable.ic_sliders_horizontal, s(R.string.termux_show_setup_steps), s(R.string.review_setting),
                    onClick = if (app == null || busy || covered) null else ({
                        scope.launch {
                            steps.bringIntoView()
                            if (!covered && app.installed && lifecycle.currentState == Lifecycle.State.RESUMED)
                                stepsFocus.requestFocus()
                        }
                        Unit
                    })) { Glyph(R.drawable.ic_chevron_down, Blue) }
            }
            if (app != null) {
                Spacer(Modifier.height(12.dp))
                Column(Modifier.bringIntoViewRequester(steps)) {
                    Text(s(R.string.setting_help), Modifier.focusRequester(stepsFocus).focusable(),
                        style = Body, color = Muted)
                    SettingLine(s(R.string.termux_primary_editor))
                }
                SettingLine(s(R.string.termux_alternate_editor))
                Text(s(R.string.termux_edit_setting), style = Body, color = Muted)
                SettingLine(s(R.string.termux_setting_value))
                Text(s(R.string.termux_save_setting), style = Body, color = Muted)
                SettingLine(s(R.string.termux_apply_setting))
                Spacer(Modifier.height(8.dp))
                Text(s(R.string.verify_info), style = Body, color = Muted)
            }
        }
        Spacer(Modifier.height(12.dp))
        InfoBanner(Tone.Warn, s(R.string.trusted_apps), s(R.string.trusted_detail))
    }
}

// Keep Select all scoped to one command or value, never both editor alternatives.
@Composable
private fun SettingLine(text: String) {
    SelectionContainer { Text(text, Modifier.padding(vertical = 6.dp), style = Mono, color = Ink) }
}
