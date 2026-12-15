package dev.serverlauncher.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build

internal const val TERMUX_PACKAGE = "com.termux"
private const val RUN = "com.termux.RUN_COMMAND"
private val service = ComponentName(TERMUX_PACKAGE, "com.termux.app.RunCommandService")
const val PERMISSION = "com.termux.permission.RUN_COMMAND"

/** Private receiver reached only by a one-shot, explicitly targeted PendingIntent. */
class CommandResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TermuxCallbacks.deliver(intent.action ?: return) {
            val result = intent.getBundleExtra("result") ?: return@deliver invalidResult()
            @Suppress("DEPRECATION") // Reject missing or mis-typed keys rather than defaulting to success.
            decodeTermuxResult(
                result.get("err") as? Int, result.get("exitCode") as? Int,
                result.getString("stdout"), result.getString("stderr"),
                result.getString("stdout_original_length"), result.getString("stderr_original_length"),
            )
        }
    }
}

@Suppress("DEPRECATION") // The API 26-compatible overloads also work on newer Android releases.
internal fun Context.termuxBinding(): String? = try {
    val pm = packageManager
    val info = pm.getServiceInfo(service, 0)
    val app = pm.getPackageInfo(TERMUX_PACKAGE, 0)
    val permission = pm.getPermissionInfo(PERMISSION, 0)
    val base = permission.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
    if (info.enabled && info.applicationInfo.enabled && info.exported &&
        info.permission == PERMISSION && permission.packageName == TERMUX_PACKAGE &&
        base == PermissionInfo.PROTECTION_DANGEROUS)
        info.applicationInfo.uid.toString() + ":" + app.firstInstallTime + ":" + app.lastUpdateTime
    else null
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun TermuxRequest.termuxIntent(callback: PendingIntent?): Intent {
    val intent = Intent(RUN).setComponent(service)
        .putExtra(RUN + "_PATH", path)
        .putExtra(RUN + "_ARGUMENTS", argv.toTypedArray())
        .putExtra(RUN + "_WORKDIR", workdir)
        .putExtra(RUN + "_BACKGROUND", !interactive)
    stdin?.let { intent.putExtra(RUN + "_STDIN", it) }
    if (callback != null) intent.putExtra(RUN + "_PENDING_INTENT", callback)
    if (interactive) intent.putExtra(RUN + "_SESSION_ACTION", "0")
    return intent
}

// Termux fills a result Bundle. Mutation is confined to this explicit, unexported receiver.
internal fun Context.termuxReceipt(id: String): PendingIntent? = try {
    val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    PendingIntent.getBroadcast(this, 0, Intent(this, CommandResult::class.java).setAction(id), flags)
} catch (_: RuntimeException) { null }
