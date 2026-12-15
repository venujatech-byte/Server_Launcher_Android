package dev.serverlauncher.data

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.*
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.*
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.serverlauncher.R

internal class DeviceAccess(val challenge: Challenge, val request: (() -> Unit) -> Unit)
internal val LocalAccess = staticCompositionLocalOf<DeviceAccess?> { null }

@Composable
fun rememberUnlock(): (() -> Unit) -> Unit {
    val access = LocalAccess.current ?: rememberDeviceAccess()
    // Navigation can remove a requesting page while the system dialog is up.
    val owner = remember { mutableStateOf(true) }
    DisposableEffect(owner) { onDispose { owner.value = false } }
    return { operation -> access.request { if (owner.value) operation() } }
}

@Composable
internal fun rememberDeviceAccess(onInterrupted: () -> Unit = {}): DeviceAccess {
    val relock by rememberUpdatedState(onInterrupted)
    val activity = LocalActivity.current as FragmentActivity
    val challenge = remember(activity) { Challenge(SystemClock::elapsedRealtime) }
    fun finish(ok: Boolean) {
        val resumed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (challenge.result(ok && !activity.isDestroyed && !activity.isFinishing, resumed, relock) == false) {
            Toast.makeText(activity, R.string.unlock_needed, Toast.LENGTH_LONG).show()
        }
    }
    val credential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finish(it.resultCode == Activity.RESULT_OK)
    }
    val prompt = remember(activity) {
        BiometricPrompt(activity, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finish(true)
            override fun onAuthenticationError(code: Int, message: CharSequence) = finish(false)
        })
    }
    DisposableEffect(challenge) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && challenge.awaitingResume) finish(true)
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (challenge.pending) {
                challenge.finish(false)
                prompt.cancelAuthentication()
            }
        }
    }
    return remember(activity, challenge) {
        DeviceAccess(challenge) { operation ->
            if (challenge.begin(operation)) {
                val title = activity.getString(R.string.require_unlock)
                try {
                    if (Build.VERSION.SDK_INT >= 30) prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
                        .setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build())
                    else {
                        @Suppress("DEPRECATION")
                        val intent = activity.getSystemService(KeyguardManager::class.java)
                            ?.createConfirmDeviceCredentialIntent(title, null)
                        if (intent != null) credential.launch(intent) else finish(false)
                    }
                } catch (_: RuntimeException) { finish(false) }
            }
        }
    }
}
