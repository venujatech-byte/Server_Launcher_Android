package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.TextExportType
import dev.serverlauncher.ui.kit.rememberScopedTextExport
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.Session

internal class ProjectRecipeDraft(
    val port: UShort,
    val foreground: () -> Boolean,
    val save: (TextExportType,String) -> Unit,
)

internal class ProjectRecipeEntry(
    val open: (() -> Unit)?,
    val draft: ProjectRecipeDraft?,
    val close: () -> Unit,
)

/** Reuse the recipe generator without reinterpreting a saved project folder as a Docker write target. */
@Composable
internal fun projectDockerRecipe(a: Actions, server: SavedServer, session: Session?): ProjectRecipeEntry? {
    if (a.preview || a.deviceWorkspace || server.port == 0.toUShort()) return null
    val owner = a.connection ?: return null
    val config = owner.host.config?.copy() ?: return null
    val pin = owner.host.info?.fingerprint ?: return null
    val nav = LocalPickerNavigation.current ?: return null
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return null
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val workspace = a.workspace
    val current by rememberUpdatedState(a)
    val selected = remember(server) { server.copy() }
    return key(workspace,owner,config,pin,ticket,entry,selected,view) {
        fun sameRoute() = view.isAttachedToWindow && nav.currentBackStackEntry === entry &&
            VaultLease.current(ticket) && !current.preview && !current.covered &&
            current.workspace == workspace && current.connection === owner &&
            owner.host.config == config && owner.host.info?.fingerprint == pin &&
            current.servers.firstOrNull { it.port == selected.port } == selected
        fun foreground() = session != null && sameRoute() && current.verifiedSession === session &&
            entry.lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() && window.isWindowFocused

        // A normal system chooser can stop this Activity and retire SSH. Retain only the separately
        // approved generated file across that handoff, never the editor, a path, or a remote action.
        val write = rememberScopedTextExport()
        var permit by remember { mutableStateOf<Any?>(null) }
        var open by remember(session) { mutableStateOf(false) }
        DisposableEffect(Unit) { onDispose { permit = null } }
        val visit = permit
        val ready = session != null && sameRoute()
        fun inVisit() = visit != null && open && permit === visit && foreground()
        val draft = if (open && ready && visit != null) ProjectRecipeDraft(selected.port,::inVisit) { type,text ->
            val mark = owner.localDocumentVisit.mark
            if (mark != null && inVisit()) write(type,text) {
                permit === visit && sameRoute() && owner.localDocumentVisit.allows(mark) &&
                    (owner.session == null || current.verifiedSession === session)
            }
        } else null
        val start: (() -> Unit)? = if (ready) {
            {
                if (!open && foreground()) {
                    permit = Any()
                    open = true
                }
            }
        } else null
        ProjectRecipeEntry(start,draft) { open = false; permit = null }
    }
}
