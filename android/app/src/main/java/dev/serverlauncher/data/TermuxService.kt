package dev.serverlauncher.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.UserManager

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
            val exit = result.get("exitCode") as? Int
            if (exit == null && result.containsKey("exitCode")) return@deliver invalidResult()
            @Suppress("DEPRECATION")
            decodeTermuxResult(
                result.get("err") as? Int, exit,
                result.getString("stdout"), result.getString("stderr"),
                result.getString("stdout_original_length"), result.getString("stderr_original_length"),
                result.getString("errmsg"),
            )
        }
    }
}

internal sealed interface TermuxBinding {
    data object Missing : TermuxBinding
    data object Secondary : TermuxBinding
    data object Disabled : TermuxBinding
    data object Unsupported : TermuxBinding
    data class Ready(val identity: String, val version: String?) : TermuxBinding
}

// A package can be present without exposing RUN_COMMAND. Never infer trust from its store.
@Suppress("DEPRECATION") // The API 26-compatible overloads also work on newer Android releases.
internal fun Context.termuxBinding(): TermuxBinding {
    // The standard bootstrap is compiled for /data/data/com.termux, not a work profile.
    if (getSystemService(UserManager::class.java)?.isSystemUser == false) return TermuxBinding.Secondary
    val pm = packageManager
    val app = try { pm.getPackageInfo(TERMUX_PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS) }
    catch (_: PackageManager.NameNotFoundException) { return TermuxBinding.Missing }
    catch (_: SecurityException) { return TermuxBinding.Unsupported }
    val owner = app.applicationInfo ?: return TermuxBinding.Unsupported
    if (!owner.enabled || owner.flags and ApplicationInfo.FLAG_SUSPENDED != 0)
        return TermuxBinding.Disabled
    return try {
        val info = pm.getServiceInfo(service, 0)
        val permission = pm.getPermissionInfo(PERMISSION, 0)
        val base = permission.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
        if (info.enabled && info.applicationInfo.enabled && info.exported &&
            info.applicationInfo.uid == owner.uid && info.permission == PERMISSION &&
            permission.packageName == TERMUX_PACKAGE && base == PermissionInfo.PROTECTION_DANGEROUS)
            TermuxBinding.Ready("${owner.uid}:${app.firstInstallTime}:${app.lastUpdateTime}",
                app.versionName?.takeIf { it.length in 1..36 && it.all { c -> c.isLetterOrDigit() || c in ".-+_" } })
        else TermuxBinding.Unsupported
    } catch (_: PackageManager.NameNotFoundException) {
        TermuxBinding.Unsupported
    } catch (_: SecurityException) {
        TermuxBinding.Unsupported
    }
}

internal fun TermuxRequest.termuxIntent(callback: PendingIntent?, userOpensTerminal: Boolean = false): Intent {
    val intent = Intent(RUN).setComponent(service)
        .putExtra(RUN + "_PATH", path)
        .putExtra(RUN + "_ARGUMENTS", argv.toTypedArray())
        .putExtra(RUN + "_WORKDIR", workdir)
        .putExtra(RUN + "_BACKGROUND", !interactive)
    stdin?.let { intent.putExtra(RUN + "_STDIN", it) }
    if (callback != null) intent.putExtra(RUN + "_PENDING_INTENT", callback)
    // Termux session action 2 selects the terminal without a background Activity launch.
    if (interactive) intent.putExtra(RUN + "_SESSION_ACTION", if (userOpensTerminal) "2" else "0")
    return intent
}

// Termux fills a result Bundle. Mutation is confined to this explicit, unexported receiver.
internal fun Context.termuxReceipt(id: String): PendingIntent? = try {
    val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    PendingIntent.getBroadcast(this, 0, Intent(this, CommandResult::class.java).setAction(id), flags)
} catch (_: RuntimeException) { null }
