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
fun Proot(a: Actions, project: String?) = Runtime(a, proot = true) {
    Card {
        ListRow(R.drawable.ic_box, s(R.string.debian_title),s(R.string.proot_sub),Tone.Violet,large = true) {
            if (project != null) StatusChip(s(R.string.installed),Tone.Violet)
        }
    }
    Spacer(Modifier.height(18.dp))
    KeyValueCard(s(R.string.arch) to android.os.Build.SUPPORTED_ABIS.first().substringBefore("-").uppercase(),
        s(R.string.account) to s(R.string.project_user),
        s(R.string.workspace) to (project?.let { "/home/dev/" + it.lowercase() } ?: "–"),
        s(R.string.network) to s(R.string.android_host))
    Spacer(Modifier.height(18.dp))
    InfoBanner(Tone.Warn,s(R.string.user_space),s(R.string.proot_warn),R.drawable.ic_info)
    Spacer(Modifier.height(18.dp))
    Rows { ListRow(R.drawable.ic_server,s(R.string.select_linux),s(R.string.manage_ssh),onClick = a.panel) }
}
