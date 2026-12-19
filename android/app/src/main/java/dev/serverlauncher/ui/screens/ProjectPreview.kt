package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.SavedServer

/** No WebView, browser delegation, local listener or persisted request history. */
@Composable
internal fun ProjectPreview(a: Actions, subtitle: String, server: SavedServer, close: () -> Unit) {
    SecureWindow()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    if (a.covered || a.preview) return
    val session = a.verifiedSession ?: return
    val selected = remember(server) { server.copy() }
    val latest by rememberUpdatedState(a)
    val ticket = VaultLease.owners.state.collectAsState().value.id
    if (!VaultLease.current(ticket)) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember(a.workspace,session,selected,ticket) { Any() }
    val focused = reviewWindowFocus(view) {}
    var round by remember(view) { mutableIntStateOf(0) }
    val reviewRound = round
    val request = remember(view,reviewRound) {
        remoteRequest(a, ActivityKind.Http, R.string.project_http_notice) { it.prepareProjectPreview(selected) }
    }
    var result by remember(view) { mutableStateOf<ProjectSnapshot?>(null) }
    val response = result
    fun canRefresh() = !latest.covered && !latest.preview && latest.workspace == a.workspace &&
        latest.verifiedSession === session && VaultLease.current(ticket) &&
        latest.servers.firstOrNull { it.port == selected.port } == selected &&
        lifecycle.currentState == Lifecycle.State.RESUMED && focused()
    if (response != null) ProjectPreviewResult(subtitle,selected,response,close,canRefresh(),refresh = {
        if (result === response && canRefresh()) {
            // A new review is not a request. Discard the old body and require another Run once.
            result = null
            round++
        }
    })
    else WorkReview(a, subtitle, request, requireWindowFocus = true) { output ->
        if (round == reviewRound) {
            if (output == null) close() else result = output.projectPreview()
        }
    }
}

@Composable
private fun ProjectPreviewResult(subtitle: String, server: SavedServer, response: ProjectSnapshot, close: () -> Unit,
                                 canRefresh: Boolean, refresh: () -> Unit) {
    BackHandler(onBack = close)
    var query by remember(response) { mutableStateOf("") }
    var readStatic by remember(response) { mutableStateOf(false) }
    val reading = remember(response) { response.staticReading() }
    val filter = query.trim()
    val filtered = if (readStatic) null else filteredText(response.body,filter)
    val chunks = remember(filtered) { outputChunks(filtered.orEmpty()) }
    val status = response.status
    val statusText = if (status == null) s(R.string.project_http_unconfirmed)
        else s(R.string.project_http_status,status)
    val tone = when {
        status == null -> Tone.Warn
        status in 200..299 -> Tone.Good
        status in 300..399 -> Tone.Warn
        status in 400..599 -> Tone.Danger
        else -> Tone.Info
    }
    ScreenScaffold(s(R.string.private_preview),subtitle,close,scroll = false,actions = {
        BottomActions(s(R.string.project_http_review_refresh),refresh,s(R.string.back),close,
            icon = R.drawable.ic_refresh_cw,enabled = canRefresh)
    }) {
        if (reading != null) {
            SegmentedTabs(listOf(s(R.string.project_http_raw),s(R.string.project_http_reading)),if (readStatic) 1 else 0) {
                readStatic = it == 1
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card {
                    ListRow(R.drawable.ic_globe,readableOutput(server.name),
                        s(R.string.project_http_loopback,server.port.toInt()),Tone.Good,wrapTitle = true) {
                        StatusChip(s(R.string.project_http_loopback_badge),Tone.Info)
                    }
                }
            }
            item {
                Card {
                    Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(s(R.string.project_http_snapshot),style = Section,color = Ink)
                        StatusChip(statusText,tone)
                        val issue = response.issue
                        if (issue != null) Text(s(issue.message),style = Body,color = Muted)
                        else if (response.body.isEmpty()) Text(s(R.string.project_http_empty),style = Body,color = Muted)
                    }
                }
            }
            item {
                InfoBanner(Tone.Info,s(R.string.project_http_scope_title),s(R.string.project_http_scope_detail),R.drawable.ic_lock)
            }
            if (readStatic && reading != null) {
                item { Text(s(R.string.project_http_reading_scope),style = Body,color = Muted) }
                for (block in reading) item { ProjectReadingBlock(block) }
            } else if (response.body.isNotEmpty()) {
                stickyHeader {
                    Column(Modifier.fillMaxWidth().background(Background).padding(vertical = 6.dp)) {
                        OutputSearch(query,s(R.string.execution_search)) { query = it }
                        if (filter.isNotEmpty()) {
                            val message = when {
                                filtered == null -> R.string.execution_filtering
                                chunks.isEmpty() -> R.string.execution_no_matches
                                else -> R.string.execution_filtered
                            }
                            Text(s(message),Modifier.padding(top = 6.dp),style = Body,color = Muted)
                        }
                    }
                }
                item { SectionHeader(s(R.string.project_http_body)) }
                outputBlocks(chunks)
            }
        }
    }
}

@Composable
private fun ProjectReadingBlock(block: ReadingBlock) {
    // Native Text only. There are no markup, URI, image, link, script or WebView consumers.
    val text = readableOutput(block.text)
    when (block.style) {
        ReadingStyle.Title, ReadingStyle.Heading -> Text(text,style = Section,color = Ink)
        ReadingStyle.Paragraph -> Text(text,style = Body,color = Ink)
        ReadingStyle.ListItem -> Text("• " + text,style = Body,color = Ink)
        ReadingStyle.Code -> Card {
            Text(text,Modifier.fillMaxWidth().padding(12.dp),style = Mono,color = Ink)
        }
    }
}

private val ProjectPreviewIssue.message: Int
    get() = when (this) {
        ProjectPreviewIssue.Unconfirmed -> R.string.execution_unknown_detail
        ProjectPreviewIssue.Limit -> R.string.project_http_limit
        ProjectPreviewIssue.Timeout -> R.string.project_http_timeout
        ProjectPreviewIssue.HostTools -> R.string.project_http_tools
        ProjectPreviewIssue.Transfer -> R.string.project_http_transfer
        ProjectPreviewIssue.NotText -> R.string.project_http_not_text
        ProjectPreviewIssue.MissingStatus -> R.string.project_http_missing_status
        ProjectPreviewIssue.Redirect -> R.string.project_http_redirect
    }
