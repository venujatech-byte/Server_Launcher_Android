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
fun Setup(a: Actions, installed: Boolean) {
    val pending = { a.go(Page.Placeholder) }
    ScreenScaffold(s(R.string.link_termux),s(R.string.android_crumb),a.back,
        trailing = { IconButton(pending) { Glyph(R.drawable.ic_ellipsis,description = s(R.string.more)) } },
        actions = { BottomActions(s(R.string.check_access),pending,s(R.string.not_now),a.back,icon = R.drawable.ic_refresh_cw) }) {
        Stepper(listOf(s(R.string.install),s(R.string.allow),s(R.string.verify_step)), if (installed) 1 else 0)
        Spacer(Modifier.height(18.dp))
        Card { ListRow(R.drawable.ic_terminal,s(R.string.integration),s(R.string.use_termux),Tone.Violet,large = true) }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.confirm_choices))
        Rows {
            ListRow(R.drawable.ic_check,s(R.string.install_termux),s(R.string.trusted),if (installed) Tone.Good else Tone.Quiet,pending) {
                Glyph(if (installed) R.drawable.ic_check else R.drawable.ic_external_link, if (installed) Green else Blue)
            }
            ListRow(R.drawable.ic_key,s(R.string.grant),s(R.string.only_app),onClick = pending) {
                Text(s(R.string.allow),style = Small,color = Blue)
            }
            ListRow(R.drawable.ic_sliders_horizontal,s(R.string.external_enable),s(R.string.review_setting),onClick = pending) {
                Text(s(R.string.open),style = Small,color = Blue)
            }
        }
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn,s(R.string.trusted_apps),s(R.string.trusted_detail))
    }
}
