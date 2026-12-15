package dev.serverlauncher.data

import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import kotlinx.coroutines.*
import uniffi.server_launcher_core.*
import java.util.UUID

private const val PACKAGE = "com.termux"
private const val RUN = "com.termux.RUN_COMMAND"
const val PERMISSION = "com.termux.permission.RUN_COMMAND"

class CommandResult : BroadcastReceiver() {
    companion object { internal val requests = mutableMapOf<String, CompletableDeferred<String?>>() }

    override fun onReceive(context: Context, intent: Intent) {
        val request = requests.remove(intent.action ?: return) ?: return
        request.complete(runCatching {
            val result = intent.getBundleExtra("result") ?: return@runCatching null
            if (result.getInt("err",0) == 0 && result.getInt("exitCode",-1) == 0)
                result.getString("stdout")?.takeIf { it.length <= 65536 } else null
        }.getOrNull())
    }
}

class Termux(private val context: Context) {
    private val prefs = context.getSharedPreferences("integration",0)
    var directory by mutableStateOf("")
    var installed by mutableStateOf(false)
        private set
    var allowed by mutableStateOf(false)
        private set
    var linked by mutableStateOf(false)
        private set
    var debian by mutableStateOf<Boolean?>(null)
        private set
    private val launch get() = context.packageManager.getLaunchIntentForPackage(PACKAGE)

    fun refresh() {
        installed = launch != null
        allowed = installed && context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        if (!allowed) disconnect() else linked = prefs.getBoolean("linked",false)
    }

    fun disconnect() {
        linked = false
        debian = null
        directory = ""
        prefs.edit().remove("linked").apply()
    }

    fun open() {
        try { context.startActivity(requireNotNull(launch)) }
        catch (_: RuntimeException) { failed() }
    }

    private fun failed() = Toast.makeText(context,R.string.termux_failed,Toast.LENGTH_LONG).show()

    private fun send(spec: CommandSpec, callback: PendingIntent?): Boolean {
        if (!allowed || callback == null && !linked) return false
        val intent = Intent(RUN).setClassName(PACKAGE,"com.termux.app.RunCommandService")
            .putExtra(RUN + "_PATH",spec.path)
            .putExtra(RUN + "_ARGUMENTS",spec.arguments.toTypedArray())
            .putExtra(RUN + "_WORKDIR",spec.workdir)
            .putExtra(RUN + "_BACKGROUND",callback != null)
        if (callback != null) intent.putExtra(RUN + "_PENDING_INTENT",callback)
        else intent.putExtra(RUN + "_SESSION_ACTION","0")
        return try { context.startService(intent) != null } catch (_: RuntimeException) { false }
    }

    private suspend fun check(spec: CommandSpec): String? {
        val id = UUID.randomUUID().toString()
        val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val callback = PendingIntent.getBroadcast(context,0,Intent(context,CommandResult::class.java).setAction(id),flags)
        val result = CompletableDeferred<String?>()
        CommandResult.requests[id] = result
        return try {
            if (send(spec,callback)) withTimeoutOrNull(15000) { result.await() } else null
        } finally { CommandResult.requests.remove(id); callback.cancel() }
    }

    suspend fun verify(): Boolean {
        refresh()
        if (allowed && check(checkAccess())?.trim() == "launcher-ok" && allowed) {
            prefs.edit().putBoolean("linked",true).apply()
            linked = true
        } else disconnect()
        return linked
    }

    suspend fun detectDebian() {
        if (linked) debian = check(listDistros())?.lineSequence()?.any { it.trim() == "debian" } == true
    }

    fun foreground(spec: CommandSpec): Boolean = send(spec,null).also { if (!it) failed() }
}

@Composable
fun rememberTermux(): Termux {
    val context = LocalContext.current
    val integration = remember(context) { Termux(context).apply { refresh() } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { integration.refresh() }
    return integration
}
