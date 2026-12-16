package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.*

class Check(private val scope: CoroutineScope, private val inspect: suspend (HostConfig) -> Inspection? = ::inspectHost) {
    var message by mutableIntStateOf(0)
    var review by mutableStateOf<Pair<HostConfig,Inspection>?>(null)
    fun test(host: HostConfig) {
        if (message == R.string.testing) return
        message = R.string.testing
        scope.launch {
            val result = try { inspect(host) } catch (_: VaultException) { null }
            message = if (result == null) R.string.test_failed else 0
            review = result?.let { host to it }
        }
    }
}

@Composable
fun rememberCheck(id: String?): Check {
    val scope = rememberCoroutineScope()
    return remember(id) { Check(scope) }
}

@Composable
fun Check.Message() {
    if (message != 0) Text(stringResource(message), color = if (message == R.string.testing) Blue else Red, style = Body)
}

@Composable
fun Check.Result(a: Actions) {
    val (config, inspection) = review ?: return
    val key = remember(inspection) { inspection.keyInfo() }
    DisposableEffect(inspection) { onDispose { inspection.close() } }
    Trust(a, config.name, config.address, config.port.toInt(), config.user, key.fingerprint,
        key, { review = null }, { replace -> a.trust(inspection, replace, config.unlock) })
}
