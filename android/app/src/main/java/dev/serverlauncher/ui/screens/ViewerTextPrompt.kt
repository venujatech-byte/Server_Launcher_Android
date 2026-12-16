package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.validViewerText
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.theme.*

/** Shares the viewer’s protected dialog, never saved in a state bundle or sent by the IME. */
@Composable
internal fun ViewerTextPrompt(run: ViewerRun, account: String, dismiss: () -> Unit) {
    val draft = remember(run) { TextFieldState() }
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val label = s(R.string.viewer_text_input)
    val valid = validViewerText(draft.text)
    fun discard() { draft.forgetSecret(); dismiss() }
    DisposableEffect(draft) { onDispose { draft.forgetSecret() } }
    LaunchedEffect(window.isWindowFocused) { if (!window.isWindowFocused) discard() }

    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.vnc_path,account,run.port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.viewer_text_warn),style = Body,color = Orange)
        Rows {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp,vertical = 8.dp)) {
                Text(label,color = Dim,style = Small)
                BasicSecureTextField(
                    draft, Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(top = 10.dp)
                        .semantics { contentDescription = label },
                    inputTransformation = InputTransformation.maxLength(256),
                    textObfuscationMode = TextObfuscationMode.Visible,
                    textStyle = type(16).copy(color = Ink),cursorBrush = SolidColor(Accent),
                )
            }
        }
        Text(s(R.string.viewer_text_limit),style = Body,
            color = if (draft.text.isNotEmpty() && !valid) Orange else Muted)
        BottomActions(s(R.string.viewer_text_send),{
            if (window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED)
                run.text(draft.text)
            discard()
        },s(R.string.viewer_text_cancel),::discard,enabled = valid && !run.inputBusy)
    }
}
