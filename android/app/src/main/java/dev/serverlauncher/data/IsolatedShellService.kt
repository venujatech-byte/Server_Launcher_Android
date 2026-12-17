package dev.serverlauncher.data

import android.app.Service
import android.content.Intent
import android.os.*
import android.os.Process
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

internal const val SHELL_COMMAND = "line"
internal const val SHELL_TEXT = "text"

internal fun validShellLine(value: String) = value.length <= 1024 && value.isNotBlank() && value.reviewedUtf8Size() in 1..4096

/** This class runs under a disposable Android isolated UID, never the launcher UID. */
class IsolatedShellService : Service() {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val child = AtomicReference<java.lang.Process?>()
    private var bound = false
    private var deadline: Job? = null

    private fun isolated() = Build.VERSION.SDK_INT >= 28 && Process.isIsolated() &&
        Process.myUid() != applicationInfo.uid

    override fun onBind(intent: Intent): IBinder? {
        if (!isolated() || bound) return null
        val mode = when (intent.action) {
            null -> SHELL_LEGACY
            SHELL_CONSOLE_ACTION -> if (Build.VERSION.SDK_INT >= 29) SHELL_CONSOLE else return null
            else -> return null
        }
        bound = true
        val admission = ShellAdmission(mode)
        return Messenger(Handler(Looper.getMainLooper()) { request ->
            val recipient = request.replyTo
            if (recipient != null && isolated() && request.sendingUid == applicationInfo.uid) {
                val line = request.data.getString(SHELL_COMMAND).orEmpty()
                admission.claim(request.what, line)?.let { plan ->
                    work.launch {
                        if (mode == SHELL_CONSOLE) {
                            executeFixedShell(start = { startProcess(plan) }) { send(recipient, mode, it) }
                        } else executeLegacy(plan, recipient, mode)
                    }
                }
            }
            true
        }).binder
    }

    private fun startProcess(plan: ShellInvocation) = ProcessBuilder(plan.argv)
        .directory(File("/")).redirectErrorStream(true).apply {
            environment().clear()
            environment()["PATH"] = "/system/bin"
            environment()["HOME"] = "/"
        }.start()

    private suspend fun executeLegacy(plan: ShellInvocation, recipient: Messenger, mode: Int) {
        try {
            currentCoroutineContext().ensureActive()
            val process = startProcess(plan)
            child.set(process)
            // An unconditional deadline, independent of the UI and a possibly blocked read.
            deadline = work.launch {
                delay(6_000)
                if (child.compareAndSet(process, null)) {
                    send(recipient, mode, ShellResult(ShellState.ToolDeadline))
                    process.destroyForcibly()
                }
            }
            currentCoroutineContext().ensureActive()
            val input = plan.input
            if (input == null) process.outputStream.close()
            else process.outputStream.bufferedWriter().use { it.write(input); it.newLine() }
            val output = process.inputStream.use(::basicOutput)
            if (process.isAlive && !process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
            currentCoroutineContext().ensureActive()
            if (!child.compareAndSet(process, null)) return
            val exit = if (process.isAlive) null else process.exitValue()
            send(recipient, mode, ShellResult(ShellState.Finished, output, exit))
        } catch (_: IOException) {
            send(recipient, mode, ShellResult(ShellState.ToolFailed))
        } catch (_: SecurityException) {
            send(recipient, mode, ShellResult(ShellState.ToolFailed))
        } finally {
            deadline?.cancel()
            child.getAndSet(null)?.destroyForcibly()
        }
    }

    private fun send(recipient: Messenger, mode: Int, result: ShellResult) {
        try {
            recipient.send(Message.obtain().apply {
                what = mode
                arg1 = result.exitCode ?: -1
                arg2 = result.state.replyCode
                if (result.state == ShellState.Finished)
                    data = Bundle().apply { putString(SHELL_TEXT, result.text) }
            })
        } catch (_: RemoteException) { /* Caller retired. */ }
    }

    private fun close() {
        work.cancel()
        child.getAndSet(null)?.destroyForcibly()
    }

    override fun onUnbind(intent: Intent): Boolean {
        close()
        return false
    }

    override fun onDestroy() {
        close()
        super.onDestroy()
    }
}
