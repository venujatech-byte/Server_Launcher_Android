package dev.serverlauncher.ui.screens

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.copySensitive
import dev.serverlauncher.ui.nav.Actions

internal class CommandCopy(val enabled: Boolean,val write: (String) -> Unit)

/** The sensitive clip flag hides previews; only this live editor may actually publish. */
@Composable
internal fun commandCopy(a: Actions, notebook: String, id: String, editable: () -> Boolean): CommandCopy {
    val context = LocalContext.current
    val view = LocalView.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val owner = LocalLifecycleOwner.current
    val lifecycle = owner.lifecycle
    val stage by lifecycle.currentStateAsState()
    val entry = owner as? NavBackStackEntry
    val navigation = LocalPickerNavigation.current
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val latest by rememberUpdatedState(a)
    val canEdit by rememberUpdatedState(editable)
    val workspace = a.workspace
    val connection = a.connection
    val route = FileScope.current(a)
    val session = a.verifiedSession
    val local = a.integration
    val editor = remember(workspace,notebook,id,view,owner,navigation) { Any() }
    val currentEditor by rememberUpdatedState(editor)
    var visit by remember(editor) { mutableStateOf(Any()) }
    val expected = visit
    val focused = reviewWindowFocus(editor) { visit = Any() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visit = Any() }
    DisposableEffect(editor,navigation,entry) {
        val listener = NavController.OnDestinationChangedListener { nav,_,_ ->
            if (nav.currentBackStackEntry !== entry) visit = Any()
        }
        if (entry != null) navigation?.addOnDestinationChangedListener(listener)
        onDispose {
            if (entry != null) navigation?.removeOnDestinationChangedListener(listener)
            visit = Any()
        }
    }
    fun current() = currentEditor === editor && visit === expected && canEdit() && focused() &&
        lifecycle.currentState == Lifecycle.State.RESUMED &&
        (navigation == null || entry != null && navigation.currentBackStackEntry === entry) &&
        VaultLease.current(ticket) && !latest.preview && !latest.covered && latest.workspace == workspace &&
        latest.connection === connection && latest.verifiedSession === session &&
        latest.integration === local && FileScope.current(latest) == route

    return CommandCopy(windowFocused && stage == Lifecycle.State.RESUMED && current()) { draft ->
        if (current()) {
            val copied = context.copySensitive(context.getString(R.string.console_copy_command),draft)
            Toast.makeText(context,if (copied) R.string.console_command_copied
                else R.string.console_command_copy_failed,Toast.LENGTH_SHORT).show()
        }
    }
}
