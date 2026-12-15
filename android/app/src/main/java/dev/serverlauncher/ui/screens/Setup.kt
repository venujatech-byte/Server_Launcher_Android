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
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import dev.serverlauncher.data.PERMISSION
import kotlinx.coroutines.launch
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Setup(a: Actions, previewInstalled: Boolean, onLinked: () -> Unit = { a.go(Page.Termux) }) {
    val pending = { a.go(Page.Placeholder) }
    val app = a.integration
    val installed = app?.installed ?: previewInstalled
    val allowed = app?.allowed == true
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        app?.refresh()
        failed = !it
    }
    val install: () -> Unit = {
        if (app == null) pending() else try {
            context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://f-droid.org/packages/com.termux/")))
        } catch (_: android.content.ActivityNotFoundException) { failed = true }
    }
    val verify: () -> Unit = {
        if (app == null) pending() else if (!busy) {
            busy = true
            failed = false
            scope.launch {
                try {
                    failed = !app.verify()
                    if (!failed) onLinked()
                } finally { busy = false }
            }
        }
    }
    ScreenScaffold(s(R.string.link_termux),s(R.string.android_crumb),a.back,
        trailing = { IconButton(pending) { Glyph(R.drawable.ic_ellipsis,description = s(R.string.more)) } },
        actions = { BottomActions(s(if (busy) R.string.checking else R.string.check_access),verify,s(R.string.not_now),a.back,icon = R.drawable.ic_refresh_cw) }) {
        Stepper(listOf(s(R.string.install),s(R.string.allow),s(R.string.verify_step)), if (allowed) 2 else if (installed) 1 else 0)
        Spacer(Modifier.height(18.dp))
        Card { ListRow(R.drawable.ic_terminal,s(R.string.integration),s(R.string.use_termux),Tone.Violet,large = true) }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.confirm_choices))
        Rows {
            ListRow(R.drawable.ic_check,s(R.string.install_termux),s(R.string.trusted),if (installed) Tone.Good else Tone.Quiet,install) {
                Glyph(if (installed) R.drawable.ic_check else R.drawable.ic_external_link, if (installed) Green else Blue)
            }
            ListRow(R.drawable.ic_key,s(R.string.grant),s(R.string.only_app),onClick = {
                if (app == null) pending() else if (!installed) install() else permission.launch(PERMISSION)
            }) {
                if (allowed) Glyph(R.drawable.ic_check,Green) else Text(s(R.string.allow),style = Small,color = Blue)
            }
            ListRow(R.drawable.ic_sliders_horizontal,s(R.string.external_enable),s(R.string.review_setting),onClick = { app?.open() ?: pending() }) {
                Text(s(R.string.open),style = Small,color = Blue)
            }
        }
        Spacer(Modifier.height(18.dp))
        if (app != null) {
            Text(s(R.string.setting_help),style = Body,color = Muted)
            Text(s(R.string.verify_info),style = Body,color = Muted)
            if (failed) Text(s(R.string.check_failed),style = Body,color = Red)
            Spacer(Modifier.height(12.dp))
        }
        InfoBanner(Tone.Warn,s(R.string.trusted_apps),s(R.string.trusted_detail))
    }
}
