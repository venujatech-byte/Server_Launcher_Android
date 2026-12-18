package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LocalManagedSshPending
import dev.serverlauncher.ui.nav.LocalManagedSshRetry
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
fun Applications(a: Actions, name: String): Unit = key(a.workspace) {
    val local = a.deviceWorkspace
    val integration = a.integration
    val session = a.verifiedSession
    var proot by remember { mutableStateOf(false) }
    var manager by remember(integration?.selectedProfile) { mutableStateOf("apt") }
    val distro = if (proot) integration?.selectedProfile else null
    val target = when {
        !local -> "$name / SSH"
        proot -> distro?.let { "PRoot / $it" } ?: "PRoot / Choose a profile"
        else -> "Termux"
    }
    val available = if (local) integration?.linked == true && (!proot || distro != null)
        else session != null
    if (!available || a.preview) {
        ScreenScaffold("Apps", target, a.back) {
            val link = if (local) {
                if (integration?.linked == true) Page.Proot else Page.Setup
            } else Page.Overview
            val managed = !local && !a.preview && (LocalManagedSshPending.current || LocalManagedSshRetry.current)
            if (!managed) Rows {
                ListRow(R.drawable.ic_link, if (local) "Choose a local runtime" else "Connect a verified SSH host",
                    "Packages are read only after you approve the request.", Tone.Warn, { a.go(link) })
            }
            if (local && proot) ListRow(R.drawable.ic_terminal, "Use Termux", "Leave PRoot mode",
                onClick = { proot = false })
        }
    } else key(session, proot, manager, distro) {
        PackageBrowser(a, target, local, distro, manager) {
            if (local) {
                SegmentedTabs(listOf("Termux", "PRoot"), if (proot) 1 else 0) {
                    manager = "apt"
                    proot = it == 1
                }
                if (proot) {
                    ListRow(R.drawable.ic_box, distro.orEmpty(), "Choose another profile", Tone.Violet,
                        { a.go(Page.Proot) }, wrapTitle = true)
                    SegmentedTabs(packageManagers, packageManagers.indexOf(manager)) { manager = packageManagers[it] }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun PackageBrowser(a: Actions, target: String, local: Boolean, distro: String?, manager: String,
                           selector: @Composable () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var installed by remember { mutableStateOf<List<AppPackage>?>(null) }
    var catalog by remember { mutableStateOf<List<AppPackage>?>(null) }
    var filter by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var lastQuery by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<AppPackage?>(null) }
    var review by remember { mutableStateOf<AppReview?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    var recent by remember { mutableStateOf(emptyList<Pair<String, ExecutionOutput>>()) }
    var issue by remember { mutableStateOf<String?>(null) }

    fun begin(operation: AppOperation) {
        if (review != null || a.covered) return
        val item = selected
        val value = when (operation) {
            AppOperation.LIST -> ""
            AppOperation.SEARCH -> query.trim()
            else -> item?.takeIf { it.valid() }?.name ?: return
        }
        if (operation == AppOperation.SEARCH && !packageQuery.matches(value)) {
            issue = "Search by name using 1–48 letters, digits, hyphens or underscores."
            return
        }
        issue = null
        try { review = packageReview(a, operation, item?.manager ?: manager, value, local, distro) }
        catch (e: IllegalArgumentException) { issue = e.message ?: "Review package settings." }
    }
    review?.let { ticket ->
        WorkReview(a, target, ticket.request) { result ->
            review = null
            if (result != null) {
                val rows = ticket.entries
                when {
                    ticket.listing && rows != null && result.outcome == ActivityResultCode.Success -> {
                        if (ticket.operation == AppOperation.LIST) installed = rows
                        else { catalog = rows; lastQuery = ticket.value }
                    }
                    else -> {
                        output = result
                        if (ticket.operation.changes) {
                            val label = ticket.operation.title + " · " + ticket.value
                            recent = (listOf(label to result) + recent).take(5)
                            if (ticket.operation != AppOperation.DOWNLOAD) {
                                selected = null
                                installed = null
                                catalog = null
                            }
                        }
                    }
                }
            }
        }
        return
    }
    output?.let { result -> ExecutionResult(target, result) { output = null }; return }
    selected?.let { entry ->
        val back = { selected = null }
        BackHandler(onBack = back)
        ScreenScaffold("Package details", target, back) {
            issue?.let { WorkspaceNotice("Package unavailable", it, true) }
            Card { ListRow(R.drawable.ic_box, entry.name, entry.manager, Tone.Violet, large = true) }
            Spacer(Modifier.height(16.dp))
            KeyValueCard("Version" to entry.version.ifBlank { "See details" },
                "Architecture" to entry.arch.ifBlank { "See details" },
                "Source" to if (tab == 0) "Installed" else "Catalog")
            Spacer(Modifier.height(18.dp))
            SectionHeader("Manage")
            val actions = if (tab == 0) listOf(AppOperation.DETAILS, AppOperation.CHECK, AppOperation.UPGRADE,
                AppOperation.DOWNLOAD, AppOperation.REMOVE)
            else listOf(AppOperation.DETAILS, AppOperation.DOWNLOAD, AppOperation.INSTALL)
            Rows {
                actions.forEach { op ->
                    ListRow(R.drawable.ic_box, op.title, if (op.changes) "Review package action" else "Read package metadata",
                        if (op == AppOperation.REMOVE) Tone.Danger else Tone.Info, { begin(op) })
                }
            }
            Spacer(Modifier.height(14.dp))
            InfoBanner(Tone.Warn, "Review dependencies", "Only the current user’s permissions apply. Packages can run installation scripts. No administrator access is requested.")
        }
        return
    }
    ScreenScaffold("Apps", target, a.back, scroll = false,
        actions = {
            when (tab) {
                0 -> BottomActions("Read installed packages", { begin(AppOperation.LIST) }, icon = R.drawable.ic_refresh_cw)
                1 -> BottomActions("Search catalog", { begin(AppOperation.SEARCH) }, icon = R.drawable.ic_search)
            }
        }) {
        val visible = remember(tab, installed, catalog, query, filter, lastQuery) {
            if (tab == 0) installed?.let { rows -> if (filter.isEmpty()) rows else rows.filter { it.name.contains(filter, true) } }
            else catalog?.takeIf { query.trim() == lastQuery }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // On small displays the PRoot controls alone can fill the viewport.
            item {
                Column {
                    selector()
                    SegmentedTabs(listOf("Installed", "Catalog", "Downloads"), tab) { tab = it; issue = null }
                    Spacer(Modifier.height(12.dp))
                    if (tab != 2) {
                        ProjectSearch(if (tab == 0) filter else query,
                            if (tab == 0) "Filter installed packages" else "Package name") {
                            if (tab == 0) filter = it.take(100) else query = it.take(48)
                            issue = null
                        }
                    }
                }
            }
            issue?.let { item { WorkspaceNotice("Check input", it, true) } }
            if (tab == 2) {
                item { WorkspaceNotice("Recent operations", "This session only. A download is not proof of installation. Open an operation to see its output.") }
                if (recent.isEmpty()) item { Text("No operations yet.", style = Body, color = Muted) }
                items(recent) { (label, result) ->
                    Card { ListRow(R.drawable.ic_scroll_text, label, result.outcome.name, onClick = { output = result }) }
                }
            } else {
                if (visible == null) item {
                    WorkspaceNotice(if (tab == 0) "Host software" else "Configured repositories",
                        if (tab == 0) "Read packages from the selected runtime. Android apps are not included."
                        else "Search by name. Repository indexes may be stale. No package is installed by a search.")
                }
                if (visible != null) {
                    item { Text(if (visible.isEmpty()) "No results." else "Packages: ${visible.size}",
                        style = Body, color = Muted) }
                    items(visible) { item ->
                        Card {
                            ListRow(R.drawable.ic_box, item.name, listOf(item.manager, item.version, item.arch)
                                .filter(String::isNotBlank).joinToString(" · "), onClick = { selected = item })
                        }
                    }
                }
            }
        }
    }
}
