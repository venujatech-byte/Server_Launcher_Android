package dev.serverlauncher

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import uniffi.server_launcher_core.fingerprint
import uniffi.server_launcher_core.reviewHost

@Composable
fun Launcher() {
    val status by produceState(R.string.app_name) {
        val key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAINdamAGCsQq31Uv+08lkBzoO4XLz2qYjJa8CGmj3B1Ea"
        check(fingerprint(key) == "SHA256:bbXpuKG6zhzdmnxq256TlqzFBzRl2f6OOg722cYNbU8")
        check(fingerprint("") == null)
        check(reviewHost("", 0u) == null)
        value = R.string.check_passed
        android.util.Log.i("LauncherSpike", "Offline key checks passed")
    }
    Text(stringResource(status))
}
