package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.theme.*

/** Open inside the existing protected viewer window; showing this screen never sends input. */
@Composable
internal fun ViewerKeys(
    account: String, port: UShort, enabled: Boolean, send: () -> Unit, cancel: () -> Unit,
    sendTerminal: () -> Unit, sendPaste: (() -> Unit)? = null,
) {
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.viewer_keys),style = Section,color = Ink)
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.viewer_keys_switch),style = Body,color = Ink)
        Text(s(R.string.viewer_keys_target),style = Small,color = Muted)
        BottomActions(s(R.string.viewer_keys_send),send,s(R.string.viewer_keys_cancel),cancel,enabled = enabled)
        Text(s(R.string.viewer_keys_terminal_hint),style = Small,color = Muted)
        TextButton(sendTerminal,enabled = enabled) { Text(s(R.string.viewer_keys_terminal)) }
        if (sendPaste != null) {
            Text(s(R.string.viewer_keys_paste_warning),style = Small,color = Muted)
            TextButton(sendPaste,enabled = enabled) { Text(s(R.string.viewer_keys_paste)) }
        }
    }
}
