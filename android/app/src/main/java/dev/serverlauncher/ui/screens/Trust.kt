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
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Trust(a: Actions, host: Host, info: Remote) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ScreenScaffold(s(R.string.verify_host),s(R.string.identity_crumb),a.back,
        actions = { BottomActions(s(R.string.trust_save),{ a.go(Page.Placeholder) },s(R.string.cancel_run),a.back,icon = R.drawable.ic_check) }) {
        Card {
            ListRow(R.drawable.ic_shield,s(R.string.first_connection),s(R.string.address,info.address,info.port),
                Tone.Warn,large = true) { StatusChip(s(R.string.review),Tone.Warn) }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.fingerprint))
        MonoBlock(s(R.string.ed_sample),info.fingerprint.chunked(26)) {
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(null,info.fingerprint))
        }
        Spacer(Modifier.height(18.dp))
        KeyValueCard(s(R.string.hostname) to host.name,s(R.string.account) to info.user,
            s(R.string.key_status) to s(R.string.not_trusted),highlight = Tone.Warn)
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn,s(R.string.verify_before),s(R.string.compare),R.drawable.ic_triangle_alert)
    }
}
