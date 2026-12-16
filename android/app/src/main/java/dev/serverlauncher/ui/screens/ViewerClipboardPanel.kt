package dev.serverlauncher.ui.screens

import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.plainClip
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
internal fun ClipboardOptIn(enabled: Boolean, change: (Boolean) -> Unit) {
    ToggleRow(R.drawable.ic_copy,s(R.string.clip_allow),s(R.string.clip_scope),enabled,change)
}

@Composable
internal fun rememberViewerClipboard(run: ViewerRun, frame: ViewerFrame): ViewerClipboard? {
    if (!run.clipboardApproved) return null
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var clip by remember(run,frame,window,lifecycle) { mutableStateOf<ViewerClipboard?>(null) }
    DisposableEffect(run,frame,window,lifecycle) {
        val owned = run.clipboard(frame) {
            window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED
        }
        clip = owned
        onDispose { run.detach(owned) }
    }
    return clip
}

/** Inline in the protected dialog. No OS clipboard access occurs during composition. */
@Composable
internal fun ViewerClipboardPanel(clip: ViewerClipboard, account: String, port: UShort) {
    val context = LocalContext.current
    val label = s(R.string.clip_label)
    val item = clip.preview
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.clip_notice),style = Body,color = Orange)
        if (item == null) {
            Text(s(if (clip.latin1) R.string.clip_vnc else R.string.clip_rdp),style = Body,color = Muted)
            if (clip.message != 0) Text(s(clip.message),style = Body,color = Orange)
            TextButton({
                clip.read {
                    val manager = context.getSystemService(ClipboardManager::class.java)
                    if (plainClip(manager?.primaryClipDescription)) manager?.primaryClip else null
                }
            }) { Text(s(R.string.clip_read)) }
            TextButton(clip::request) { Text(s(if (clip.latin1) R.string.clip_request else R.string.clip_rdp_request)) }
            TextButton(clip::discard) { Text(s(R.string.back)) }
        } else {
            Text(s(if (item.remote) R.string.clip_incoming else R.string.clip_outgoing),style = Section,color = Ink)
            Text(s(R.string.clip_expiry),style = Body,color = Muted)
            Rows { Text(item.bytes.decodeToString(),Modifier.padding(12.dp),style = Mono,color = Ink) }
            val action = when {
                item.remote -> R.string.clip_copy
                clip.latin1 -> R.string.clip_send
                else -> R.string.clip_rdp_offer
            }
            BottomActions(s(action),{
                clip.confirm(item) { text -> context.copySensitive(label,text) }
            },s(R.string.viewer_text_cancel),clip::discard)
        }
    }
}
