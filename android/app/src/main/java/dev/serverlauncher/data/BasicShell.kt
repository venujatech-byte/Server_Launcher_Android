package dev.serverlauncher.data

import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.os.Process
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
    return withTimeoutOrNull(8_000) { awaitBasicShell(line) }
}

private suspend fun Context.awaitBasicShell(line: String): String? {
    // Retire a queued binding callback with its owner, before finally/Android unbind runs.
    val result = CompletableDeferred<String?>(parent = currentCoroutineContext().job)
    val receiver = Messenger(Handler(Looper.getMainLooper()) {
        if (result.isActive && it.sendingUid >= 0 && it.sendingUid != Process.myUid() &&
            (Build.VERSION.SDK_INT < 34 || Process.isIsolatedUid(it.sendingUid))) {
            result.complete(it.data.getString(SHELL_TEXT)?.takeIf { text -> text.length <= SHELL_LIMIT + 64 }
                ?.let { text -> "${readableOutput(text)}\n[Exit ${it.arg1}]" })
        }
        true
    })
    val connection = object : ServiceConnection {
        var submitted = false
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (submitted || !result.isActive || name != component) return
            submitted = true
            try {
                Messenger(binder).send(Message.obtain().apply {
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
        if (!bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)) return null
        return result.await()
    } catch (_: SecurityException) {
        return null
    } finally {
        result.cancel()
        try { unbindService(connection) } catch (_: IllegalArgumentException) { /* Not bound. */ }
    }
}
