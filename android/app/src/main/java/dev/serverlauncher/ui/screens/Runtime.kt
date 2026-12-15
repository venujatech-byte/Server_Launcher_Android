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
fun Runtime(a: Actions, project: String = "–", proot: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) {
    val pending = { a.go(Page.Placeholder) }
    val app = a.integration
    val recheck = { a.go(if (app == null) Page.Placeholder else Page.Setup) }
    ScreenScaffold(s(if (proot) R.string.linux_space else R.string.runtime_title),
        s(if (proot) R.string.termux_crumb else R.string.android_crumb), a.back,
        trailing = { IconButton(pending) { Glyph(R.drawable.ic_ellipsis, description = s(R.string.more)) } },
        actions = {
            if (proot) BottomActions(s(R.string.linux_shell), pending, icon = R.drawable.ic_terminal)
            else BottomActions(s(R.string.open_termux), { app?.open() ?: pending() }, s(R.string.disconnect), {
                if (app == null) pending() else { app.disconnect(); a.go(Page.Android) }
            }, icon = R.drawable.ic_external_link, secondaryIcon = R.drawable.ic_link)
        }) {
        SegmentedTabs(listOf(s(R.string.android), s(R.string.termux), s(R.string.proot)), if (proot) 2 else 1) {
            a.go(listOf(Page.Android,Page.Termux,Page.Proot)[it])
        }
        Spacer(Modifier.height(18.dp))
        if (proot) content() else {
            Card {
                ListRow(R.drawable.ic_terminal, s(R.string.termux), s(R.string.separate), Tone.Violet, large = true) {
                    StatusChip(s(R.string.ready), Tone.Violet)
                }
            }
            Spacer(Modifier.height(18.dp))
            SectionHeader(s(R.string.connection))
            Rows {
                ListRow(R.drawable.ic_shield, s(R.string.run_commands), s(R.string.permission), Tone.Good, recheck) {
                    Glyph(R.drawable.ic_check, Green)
                }
                ListRow(R.drawable.ic_circle_check, s(R.string.external), s(if (app == null) R.string.enabled else R.string.last_verified), Tone.Good, recheck) {
                    Glyph(R.drawable.ic_check, Green)
                }
                ListRow(R.drawable.ic_folder, s(R.string.workdir), project, onClick = pending)
            }
            Spacer(Modifier.height(18.dp))
            InfoBanner(Tone.Info, s(R.string.review_each), s(R.string.review_detail))
        }
    }
}
