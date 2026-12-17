package dev.serverlauncher.data

import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.os.Process
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    val outcome = awaitBasicShell(line, SHELL_LEGACY) { true }
    if (outcome.state != ShellState.Finished) return null
    val exit = outcome.exitCode?.let { "[Exit $it]" } ?: "[Exit status unavailable]"
    return "${readableOutput(outcome.text)}\n$exit"
}

internal fun Context.supportsLocalConsole(): Boolean =
    Build.VERSION.SDK_INT >= 29 && supportsBasicShell()

internal suspend fun Context.runLocalConsole(line: String, eligible: () -> Boolean): ShellResult {
    if (!eligible()) return ShellResult(ShellState.Stopped)
    if (!validLocalConsoleCommand(line) || !supportsLocalConsole()) return ShellResult(ShellState.Unavailable)
    return awaitBasicShell(line, SHELL_CONSOLE, eligible)
}

@Suppress("DEPRECATION")
private suspend fun Context.awaitBasicShell(line: String, mode: Int, eligible: () -> Boolean): ShellResult {
    var submitted = false
    return withTimeoutOrNull(8_000) {
        // Timeout/cancellation retires a queued bind callback before finally/Android unbind runs.
        val result = CompletableDeferred<ShellResult>(parent = currentCoroutineContext().job)
        val receiver = Messenger(Handler(Looper.getMainLooper()) {
            if (submitted && result.isActive && it.what == mode && it.sendingUid >= 0 &&
                it.sendingUid != Process.myUid() &&
                (Build.VERSION.SDK_INT < 34 || Process.isIsolatedUid(it.sendingUid))) {
                result.complete(if (eligible()) shellReply(it.arg2, it.arg1, it.data.getString(SHELL_TEXT))
                else ShellResult(ShellState.Stopped))
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (submitted || !result.isActive || name != component) return
                if (!eligible()) { result.complete(ShellResult(ShellState.Stopped)); return }
                submitted = true
                try {
                    Messenger(binder).send(Message.obtain().apply {
                        what = mode
                        replyTo = receiver
                        data = Bundle().apply { putString(SHELL_COMMAND, line) }
                    })
                } catch (_: RemoteException) { lost(name) }
            }

            private fun lost(name: ComponentName) {
                if (name == component) result.complete(ShellResult(ShellState.ServiceLost))
            }

            override fun onNullBinding(name: ComponentName) {
                if (name == component) result.complete(ShellResult(ShellState.BindRefused))
            }
            override fun onBindingDied(name: ComponentName) = lost(name)
            override fun onServiceDisconnected(name: ComponentName) = lost(name)
        }
        try {
            if (!eligible()) return@withTimeoutOrNull ShellResult(ShellState.Stopped)
            val intent = Intent().setComponent(component)
            val bound = try {
                when (mode) {
                    SHELL_LEGACY -> bindService(intent, connection, Context.BIND_AUTO_CREATE)
                    SHELL_CONSOLE -> if (Build.VERSION.SDK_INT >= 29) {
                        val instance = "console_" + UUID.randomUUID().toString().replace("-", "")
                        bindIsolatedService(intent.setAction(SHELL_CONSOLE_ACTION), Context.BIND_AUTO_CREATE,
                            instance, mainExecutor, connection)
                    } else false
                    else -> false
                }
            } catch (_: SecurityException) { false }
            catch (_: IllegalArgumentException) { false }
            catch (e: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                if (e is CancellationException) throw e
                false
            }
            if (bound) result.await() else ShellResult(ShellState.BindRefused)
        } finally {
            result.cancel()
            try { unbindService(connection) } catch (_: IllegalArgumentException) { /* Not bound. */ }
        }
    } ?: ShellResult(if (submitted) ShellState.ResponseDeadline else ShellState.BindDeadline)
}
