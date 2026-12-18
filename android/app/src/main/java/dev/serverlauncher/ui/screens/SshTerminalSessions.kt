package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.theme.*

/** This is another view of the current deck, not a persistent or cross-workspace session list. */
@Composable
internal fun SshTerminalSessions(deck: SshTerminalDeck, visit: Any, focused: Boolean, account: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton({ deck.hideSessions(visit) },enabled = focused) {
            Glyph(R.drawable.ic_arrow_left,Ink,description = s(R.string.terminal_sessions_back))
        }
        Text(s(R.string.terminal_sessions),style = Section,color = Ink)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(account,style = Mono,color = Ink)
        Text(s(R.string.terminal_sessions_hint),style = Body,color = Muted)
        for (active in listOf(true,false)) {
            SectionHeader(s(if (active) R.string.terminal_sessions_active else R.string.terminal_sessions_finished))
            val phase = if (active) TerminalPhase.Open else TerminalPhase.Ended
            val rows = deck.entries.filter { it.run.phase == phase }
            if (rows.isEmpty()) Text(s(if (active) R.string.terminal_sessions_no_active
                else R.string.terminal_sessions_no_finished),style = Body,color = Muted)
            for (tab in rows) Rows {
                Column(Modifier.fillMaxWidth().testTag("ssh-session-${tab.id}").padding(horizontal = 10.dp)) {
                    Text(s(R.string.terminal_tab_number,tab.id),style = Label,color = Ink)
                    Row {
                        TextButton({ deck.viewSession(visit,tab) },enabled = focused) {
                            Text(s(if (active) R.string.terminal_sessions_view else R.string.terminal_sessions_output))
                        }
                        if (active) TextButton({ deck.endSession(visit,tab) },enabled = focused) {
                            Text(s(R.string.terminal_sessions_end))
                        }
                    }
                }
            }
        }
    }
}
