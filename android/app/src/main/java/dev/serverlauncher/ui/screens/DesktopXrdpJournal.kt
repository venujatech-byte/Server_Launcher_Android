package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.kit.SegmentedTabs
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.XrdpJournalSnapshot
import uniffi.server_launcher_core.XrdpJournalState
import uniffi.server_launcher_core.XrdpJournalUnit

private class XrdpJournalSelection(val unit: XrdpJournalUnit)

/** View the exact system unit on the already verified SSH route. Never follow or export. */
@Composable
internal fun DesktopXrdpJournal(
    a: Actions, owner: Session, account: String, currentScope: () -> Boolean, back: () -> Unit,
) {
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(a)
    val scoped by rememberUpdatedState(currentScope)
    var selected by remember(owner) { mutableStateOf(XrdpJournalSelection(XrdpJournalUnit.XRDP)) }
    val selection = selected
    val unit = selection.unit
    fun owns() = selected === selection && current.verifiedSession === owner && !current.covered &&
        view.isAttachedToWindow && view.hasWindowFocus() && window.isWindowFocused &&
        lifecycle.currentState == Lifecycle.State.RESUMED && scoped()
    BackHandler(onBack = back)
    key(owner,selection,view,lifecycle) {
        val scope = rememberCoroutineScope()
        val feed = remember { JournalFollow() }
        var pending by remember { mutableStateOf<Job?>(null) }
        var snapshot by remember { mutableStateOf<XrdpJournalSnapshot?>(null) }
        var query by remember { mutableStateOf("") }
        val accountScope = s(R.string.manager_xrdp_journal_account,account)
        fun read() {
            if (pending != null || !owns()) return
            snapshot = null
            query = ""
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!owns()) return@launch
                    val output = try {
                        owner.xrdpJournal(unit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: RemoteException.Permission) {
                        XrdpJournalSnapshot(XrdpJournalState.ACCESS_LIMITED,"")
                    } catch (_: Exception) {
                        XrdpJournalSnapshot(XrdpJournalState.UNAVAILABLE,"")
                    }
                    if (isActive && owns() && pending === coroutineContext[Job]) snapshot = output
                } finally {
                    if (pending === coroutineContext[Job]) pending = null
                }
            }
            pending = job
            job.start()
        }

        ScreenScaffold(s(R.string.manager_xrdp_journal_title),accountScope,back,scroll = false,
            actions = {
                BottomActions(s(if (pending != null) R.string.service_loading else R.string.manager_xrdp_journal_read),
                    ::read,enabled = pending == null && owns(),icon = R.drawable.ic_refresh_cw)
            }) {
            SegmentedTabs(listOf("xrdp.service","xrdp-sesman.service"),unit.ordinal) { index ->
                val next = XrdpJournalUnit.entries.getOrElse(index) { unit }
                if (next != unit && owns()) selected = XrdpJournalSelection(next)
            }
            Spacer(Modifier.height(8.dp))
            Text(s(R.string.manager_xrdp_journal_scope),style = Small,color = Muted)
            Spacer(Modifier.height(10.dp))
            val output = snapshot.takeIf { owns() }
            if (output?.state == XrdpJournalState.ENTRIES) {
                val filter = query.trim()
                val matching = filteredText(output.content,filter)
                SystemdJournal(a,RemoteRead(output.content),feed,matching,filter.isNotEmpty(),query,
                    { query = it },Modifier.weight(1f),snapshotOnly = true)
            } else {
                val label = when (output?.state) {
                    XrdpJournalState.EMPTY -> R.string.manager_xrdp_journal_empty
                    XrdpJournalState.ACCESS_LIMITED -> R.string.manager_xrdp_journal_limited
                    XrdpJournalState.UNAVAILABLE -> R.string.manager_xrdp_journal_unavailable
                    else -> if (pending != null) R.string.service_loading else R.string.manager_xrdp_journal_not_read
                }
                Text(s(label),style = Body,color = if (output == null) Muted else Ink)
            }
        }
    }
}
