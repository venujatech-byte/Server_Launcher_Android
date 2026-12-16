package dev.serverlauncher.data

import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.os.Process
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

private val Context.component get() = ComponentName(this, IsolatedShellService::class.java)

@Suppress("DEPRECATION")
internal fun Context.supportsBasicShell(): Boolean {
    if (Build.VERSION.SDK_INT < 28) return false
    return try {
        val info = packageManager.getServiceInfo(component, 0)
        info.enabled && !info.exported && info.processName == "$packageName:basic_shell" &&
            info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0
    } catch (_: Exception) { false }
}

// A single command, no persisted session. The app never invokes sh directly.
internal suspend fun Context.runBasicShell(line: String): String? {
    if (!validShellLine(line) || !supportsBasicShell()) return null
    return withTimeoutOrNull(8_000) { awaitBasicShell(line, SHELL_LEGACY) { true } }
}

internal fun Context.supportsLocalConsole(): Boolean =
    Build.VERSION.SDK_INT >= 29 && supportsBasicShell()

internal suspend fun Context.runLocalConsole(line: String, eligible: () -> Boolean): String? {
    if (!eligible() || !validLocalConsoleCommand(line) || !supportsLocalConsole()) return null
    return withTimeoutOrNull(8_000) { awaitBasicShell(line, SHELL_CONSOLE, eligible) }
}

@Suppress("DEPRECATION")
private suspend fun Context.awaitBasicShell(line: String, mode: Int, eligible: () -> Boolean): String? {
    // Retire a queued binding callback with its owner, before finally/Android unbind runs.
    val result = CompletableDeferred<String?>(parent = currentCoroutineContext().job)
    val receiver = Messenger(Handler(Looper.getMainLooper()) {
        if (result.isActive && it.what == mode && it.sendingUid >= 0 && it.sendingUid != Process.myUid() &&
            (Build.VERSION.SDK_INT < 34 || Process.isIsolatedUid(it.sendingUid))) {
            val exit = if (mode == SHELL_CONSOLE && it.arg1 < 0) "[Exit status unavailable]" else "[Exit ${it.arg1}]"
            result.complete(if (!eligible()) null else it.data.getString(SHELL_TEXT)
                ?.takeIf { text -> text.length <= SHELL_LIMIT + 64 }
                ?.let { text -> "${readableOutput(text)}\n$exit" })
        }
        true
    })
    val connection = object : ServiceConnection {
        var submitted = false
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (submitted || !result.isActive || name != component) return
            if (!eligible()) { result.complete(null); return }
            submitted = true
            try {
                Messenger(binder).send(Message.obtain().apply {
                    what = mode
                    replyTo = receiver
                    data = Bundle().apply { putString(SHELL_COMMAND, line) }
                })
            } catch (_: RemoteException) { result.complete(null) }
        }
        override fun onNullBinding(name: ComponentName) { result.complete(null) }
        override fun onBindingDied(name: ComponentName) { result.complete(null) }
        override fun onServiceDisconnected(name: ComponentName) { result.complete(null) }
    }
    try {
        if (!eligible()) return null
        val intent = Intent().setComponent(component)
        val bound = when (mode) {
            SHELL_LEGACY -> bindService(intent, connection, Context.BIND_AUTO_CREATE)
            SHELL_CONSOLE -> if (Build.VERSION.SDK_INT >= 29) {
                val instance = "console_" + UUID.randomUUID().toString().replace("-", "")
                bindIsolatedService(intent.setAction(SHELL_CONSOLE_ACTION), Context.BIND_AUTO_CREATE,
                    instance, mainExecutor, connection)
            } else false
            else -> false
        }
        if (!bound) return null
        return result.await()
    } catch (_: SecurityException) {
        return null
    } catch (error: IllegalArgumentException) {
        if (mode == SHELL_CONSOLE) return null else throw error
    } finally {
        result.cancel()
        try { unbindService(connection) } catch (_: IllegalArgumentException) { /* Not bound. */ }
    }
}
