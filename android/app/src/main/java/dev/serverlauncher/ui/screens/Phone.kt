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
fun Phone(a: Actions, linked: Boolean, runtime: Boolean) {
    ScreenScaffold(s(if (runtime) R.string.runtime_title else R.string.phone), s(R.string.android_crumb), a.back,
        trailing = { IconButton({ a.go(Page.Setup) }) { Glyph(R.drawable.ic_settings, description = s(R.string.link_termux)) } },
        actions = { BottomActions(s(R.string.switch_workspace), a.panel, icon = R.drawable.ic_arrow_right_left) }) {
        if (runtime) {
            SegmentedTabs(listOf(s(R.string.android),s(R.string.termux),s(R.string.proot)),0) {
                if (it != 0) a.go(if (!linked) Page.Setup else if (it == 1) Page.Termux else Page.Proot)
            }
            Spacer(Modifier.height(18.dp))
        }
        Card {
            ListRow(R.drawable.ic_smartphone, s(R.string.android_space), s(R.string.no_root), large = true) {
                StatusChip(s(R.string.local), Tone.Info)
            }
        }
        Spacer(Modifier.height(18.dp))
        if (a.deviceWorkspace || a.preview) Shortcuts(a, local = true)
        else Card {
            ListRow(R.drawable.ic_smartphone, s(R.string.switch_workspace), "Choose This phone to use its tools",
                onClick = a.panel) { Glyph(R.drawable.ic_arrow_right_left, Blue) }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.runtime))
        Rows {
            if (a.workspace == "phone" && !a.preview && !a.covered) {
                LocalCommandConsoleRow(a)
                BasicShellRow()
            }
            ListRow(R.drawable.ic_terminal, s(R.string.termux), s(R.string.optional), Tone.Good,
                { a.go(if (linked) Page.Termux else Page.Setup) }) {
                if (linked) StatusChip(s(R.string.linked), Tone.Good) else Glyph(R.drawable.ic_chevron_right)
            }
            ListRow(R.drawable.ic_box, a.integration?.selectedProfile ?: s(if (a.preview) R.string.debian else R.string.proot), s(R.string.user_space), Tone.Violet,
                { a.go(if (linked) Page.Proot else Page.Setup) }, wrapTitle = a.integration?.selectedProfile != null)
        }
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Info,s(R.string.host_tools),s(R.string.host_tools_body),R.drawable.ic_server)
    }
}
