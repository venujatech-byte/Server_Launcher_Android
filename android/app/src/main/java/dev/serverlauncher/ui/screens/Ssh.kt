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
import uniffi.server_launcher_core.HostConfig
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Ssh(a: Actions, host: Host?, config: HostConfig, update: (HostConfig) -> Unit) {
    val password = config.passwordAuth
    val strict = config.strict
    val intervals = listOf(0,15,30,60,120)
    val index = intervals.indexOf(config.keepalive.toInt())
    SectionHeader(s(R.string.authentication))
    Rows {
        FieldRow(s(R.string.method),s(if (password) R.string.password else R.string.ssh_key),
            onClick = { update(config.copy(passwordAuth = !password)) }) { Glyph(R.drawable.ic_chevron_down,Blue) }
        FieldRow(s(R.string.identity),if (password || host == null || host.config != null) "–" else s(R.string.key_label,host.name),
            onClick = { a.go(Page.Placeholder) }) { Glyph(R.drawable.ic_key,Blue) }
        FieldRow(s(R.string.keepalive),if (index == 0) s(R.string.off) else s(R.string.seconds,intervals[index]),
            last = true,onClick = { update(config.copy(keepalive = intervals[(index + 1) % intervals.size].toUShort())) }) { Glyph(R.drawable.ic_chevron_down,Blue) }
    }
    Spacer(Modifier.height(18.dp))
    Rows {
        ToggleRow(R.drawable.ic_shield,s(R.string.check_key),s(R.string.reject_key),strict) { update(config.copy(strict = it)) }
        ToggleRow(R.drawable.ic_lock,s(R.string.require_unlock),s(R.string.before_loading),config.unlock) { update(config.copy(unlock = it)) }
    }
    Spacer(Modifier.height(18.dp))
    if (strict) InfoBanner(Tone.Good,s(R.string.keep_private),s(R.string.trusted_channel))
    else InfoBanner(Tone.Danger,s(R.string.unchecked),s(R.string.trusted_channel))
}
