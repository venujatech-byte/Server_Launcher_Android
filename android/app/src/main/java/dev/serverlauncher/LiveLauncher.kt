package dev.serverlauncher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.serverlauncher.data.Storage
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.nav.Shell
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.Workspaces

@Composable
fun LiveLauncher() {
    val context = LocalContext.current.applicationContext
    var attempt by remember { mutableIntStateOf(0) }
    var initial by remember { mutableStateOf<Workspaces?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        failed = false
        initial = withContext(Dispatchers.IO) {
            try { Storage.open(context) } catch (_: Exception) { null }
        }
        failed = initial == null
    }
    val data = initial
    if (data != null) Shell(emptyList(), linked = false, initial = data)
    else LauncherTheme {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), Arrangement.spacedBy(20.dp)) {
            Text(stringResource(R.string.app_name),style = Title)
            if (failed) {
                Text(stringResource(R.string.storage_error),style = Body,color = Red)
                BottomActions(stringResource(R.string.retry), { attempt++ })
            }
        }
    }
}
