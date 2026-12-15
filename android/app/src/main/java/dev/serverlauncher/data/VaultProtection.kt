package dev.serverlauncher.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.vaultProtectionEnabled

/** Register the Keystore bridge before the first protected login. No URI or
 * alternative root is accepted. Failure must never route to Storage.open. */
internal object VaultProtection {
    private external fun bind(storage: Storage, path: String): Boolean

    fun enabled(context: Context): Boolean {
        check(bind(Storage, context.noBackupFilesDir.resolve("vault").absolutePath))
        return vaultProtectionEnabled()
    }
}

internal suspend fun protectionEnabled(context: Context): Boolean =
    withContext(Dispatchers.IO) { VaultProtection.enabled(context) }
