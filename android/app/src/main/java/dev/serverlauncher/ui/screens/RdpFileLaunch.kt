package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.RdpSize
import kotlinx.coroutines.delay
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.RdpImageMode

/** Never save, print or reconstruct a pending login from editable fields. */
internal class RdpAttempt(
    pin: ByteArray, val user: String, val password: ByteArray, val size: RdpSize,
    val input: Boolean, val security: RdpSecurity, val clipboard: Boolean, val audio: Boolean,
    val images: RdpImageMode,
) {
    val pin = pin.copyOf()
}

@Composable
internal fun RdpFileLaunch(
    run: ViewerRun, login: RdpAttempt, endpoint: String, approved: ByteArray?, mode: RdpSecurity,
    cancel: () -> Unit, record: (ActivityResultCode) -> Unit,
) {
    val document = checkNotNull(run.document)
    val window = LocalWindowInfo.current
    fun current() = window.isWindowFocused && mode == login.security &&
        approved != null && approved.contentEquals(login.pin) && run.canShare(login)
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RdpFileReview(document,run.ssh,login,endpoint,login.user,login.pin,mode,::current,cancel) {
            if (current() && run.confirmFile(login)) record(ActivityResultCode.Started) else cancel()
        }
    }
}

@Composable
internal fun ExpireRdpSelection(run: ViewerRun, cancel: () -> Unit) {
    val document = run.document ?: return
    LaunchedEffect(run) {
        delay(document.remaining(SystemClock.elapsedRealtime()))
        if (!run.started) cancel()
    }
}
