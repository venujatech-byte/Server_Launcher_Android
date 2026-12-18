package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import uniffi.server_launcher_core.Session

private const val MAX_TABS = 3

internal class SshTerminalTab(val id: Int,val run: SshTerminalRun) {
    val scroll = LazyListState()
}

/** A dialog owns all channels. Only its selected exact tab can write new input. */
internal class SshTerminalDeck(scope: CoroutineScope, session: Session, private val foreground: () -> Boolean) {
    private val tabs = mutableStateListOf<SshTerminalTab>()
    private var selected by mutableIntStateOf(0)
    private var next = 1
    private var closed = false
    var sessionView by mutableStateOf<Any?>(null)
        private set
    val entries: List<SshTerminalTab> get() = tabs
    val active get() = tabs.firstOrNull { it.id == selected }
    val hasRoom get() = tabs.size < MAX_TABS
    private val make: (Int) -> SshTerminalRun = { id ->
        SshTerminalRun(scope,session,selected = { selected == id && sessionView == null }) { !closed && foreground() }
    }

    init { draft() }

    private fun draft() {
        val id = next++
        tabs.add(SshTerminalTab(id,make(id)))
        selected = id
    }

    fun add() { if (!closed && sessionView == null && hasRoom && foreground()) draft() }

    fun select(tab: SshTerminalTab) {
        if (!closed && sessionView == null && foreground() && tabs.any { it === tab }) selected = tab.id
    }

    fun showSessions() { if (!closed && foreground() && sessionView == null) sessionView = Any() }
    private fun ownsVisit(visit: Any) = !closed && sessionView === visit && foreground()

    fun hideSessions(visit: Any) { if (ownsVisit(visit)) sessionView = null }

    fun viewSession(visit: Any, tab: SshTerminalTab) {
        if (!ownsVisit(visit) || tabs.none { it === tab } ||
            (tab.run.phase != TerminalPhase.Open && tab.run.phase != TerminalPhase.Ended)) return
        selected = tab.id
        sessionView = null
    }

    fun endSession(visit: Any, tab: SshTerminalTab) {
        if (ownsVisit(visit) && tabs.any { it === tab }) tab.run.end()
    }

    /** The caller explicitly closed this tab. Never create a replacement automatically. */
    fun remove(tab: SshTerminalTab) {
        if (closed || sessionView != null || !foreground()) return
        val index = tabs.indexOf(tab)
        if (index < 0) return
        tab.run.retire()
        tabs.removeAt(index)
        if (selected == tab.id) selected = tabs.getOrNull(index.coerceAtMost(tabs.lastIndex))?.id ?: 0
    }

    fun retire() {
        if (closed) return
        closed = true
        sessionView = null
        val retiring = tabs.toList()
        tabs.clear()
        selected = 0
        retiring.forEach { it.run.retire() }
    }
}

@Composable
internal fun SshTerminalToolbar(
    title: String, focused: Boolean, room: Boolean, showClear: Boolean, canClear: Boolean,
    sessions: () -> Unit, add: () -> Unit, clear: () -> Unit, close: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),verticalAlignment = Alignment.CenterVertically) {
        IconButton(close) { Glyph(R.drawable.ic_arrow_left,Ink,description = s(R.string.terminal_close)) }
        Column(Modifier.weight(1f)) {
            Text(title,Modifier.semantics { heading() },style = Section,color = Ink,maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(s(R.string.terminal_remote_title),style = Small,color = Muted,maxLines = 1)
        }
        IconButton(sessions,enabled = focused) {
            Glyph(R.drawable.ic_list_tree,if (focused) Ink else Dim,description = s(R.string.terminal_sessions))
        }
        if (showClear) IconButton(clear,enabled = focused && canClear) {
            Glyph(R.drawable.ic_eraser,if (focused && canClear) Ink else Dim,
                description = s(R.string.terminal_clear_output))
        }
        IconButton(add,enabled = focused && room) {
            Glyph(R.drawable.ic_plus,if (focused && room) Ink else Dim,
                description = s(R.string.terminal_add_tab))
        }
    }
}

@Composable
internal fun SshTerminalTabStrip(
    deck: SshTerminalDeck, focused: Boolean,
    choose: (SshTerminalTab) -> Unit, close: (SshTerminalTab) -> Unit,
) {
    Row(Modifier.fillMaxWidth().selectableGroup().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        deck.entries.forEach { tab -> key(tab.id) {
            val selected = deck.active === tab
            val bring = remember { BringIntoViewRequester() }
            LaunchedEffect(selected) { if (selected) bring.bringIntoView() }
            Row(Modifier.bringIntoViewRequester(bring)
                .background(if (selected) Selected else SurfaceColor,RoundedCornerShape(8.dp)),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.heightIn(min = 48.dp)
                    .selectable(selected,enabled = focused,role = Role.Tab,onClick = { choose(tab) })
                    .padding(horizontal = 8.dp)) {
                    Text(s(R.string.terminal_tab_number,tab.id),Modifier.align(Alignment.Center),style = Small,
                        color = if (selected) Blue else Muted,maxLines = 1,overflow = TextOverflow.Ellipsis)
                }
                IconButton({ close(tab) },enabled = focused) {
                    Glyph(R.drawable.ic_x,if (focused) Ink else Dim,16,
                        s(R.string.terminal_close_tab,tab.id))
                }
            }
        } }
    }
}
