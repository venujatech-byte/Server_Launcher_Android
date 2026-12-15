package dev.serverlauncher.data

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.*
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.*
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R

@Composable
fun rememberUnlock(): (() -> Unit) -> Unit {
    val activity = LocalActivity.current as FragmentActivity
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun finish(ok: Boolean) {
        val next = pending ?: return
        pending = null
        if (ok) next() else Toast.makeText(activity,R.string.unlock_needed,Toast.LENGTH_LONG).show()
    }
    val credential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finish(it.resultCode == Activity.RESULT_OK)
    }
    val prompt = remember(activity) {
        BiometricPrompt(activity,object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finish(true)
            override fun onAuthenticationError(code: Int, message: CharSequence) = finish(false)
        })
    }
    return { operation ->
        if (pending == null) {
            pending = operation
            val title = activity.getString(R.string.require_unlock)
            try {
                if (Build.VERSION.SDK_INT >= 30) prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build())
                else {
                    @Suppress("DEPRECATION")
                    val intent = activity.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title,null)
                    if (intent != null) credential.launch(intent) else finish(false)
                }
            } catch (_: RuntimeException) { finish(false) }
        }
    }
}
