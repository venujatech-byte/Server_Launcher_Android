package dev.serverlauncher.data

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.*
import android.os.Process
import android.system.Os
import androidx.annotation.Keep
import java.io.File
import kotlinx.coroutines.*

internal const val SHELL_COMMAND = "line"
internal const val SHELL_TEXT = "text"

/** This class runs under a disposable Android isolated UID, never the launcher UID. */
class IsolatedShellService : Service() {
    private class Binding(val address: Uri?) {
        val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private var binding: Binding? = null

    private fun isolated() = Build.VERSION.SDK_INT >= 28 && Process.isIsolated() &&
        Process.myUid() != applicationInfo.uid

    override fun onBind(intent: Intent): IBinder? {
        if (!isolated() || binding != null || intent.action != SHELL_CONSOLE_ACTION) return null
        val address = intent.data
        if (Build.VERSION.SDK_INT == 28) {
            if (address?.scheme != SHELL_BIND_SCHEME || address.fragment != null ||
                !consoleInstance.matches(address.schemeSpecificPart.orEmpty())) return null
        } else if (address != null) return null

        val owner = Binding(address)
        binding = owner
        val admission = ShellAdmission()
        return Messenger(Handler(Looper.getMainLooper()) { request ->
            val recipient = request.replyTo
            if (recipient != null && binding === owner && isolated() && request.sendingUid == applicationInfo.uid) {
                val line = request.data.getString(SHELL_COMMAND).orEmpty()
                admission.claim(request.what, line)?.let { tool ->
                    owner.work.launch {
                        if (tool == ConsoleTool.PtyCheck) {
                            val result = ptyCheck()
                            currentCoroutineContext().ensureActive()
                            send(recipient,result)
                        } else executeLocalConsole(tool, ::startProcess, ::identity) { send(recipient, it) }
                    }
                }
            }
            true
        }).binder
    }

    @Keep
    private external fun inspectLocalPty(): Int

    private fun ptyCheck(): ShellResult {
        if (!isolated()) return ShellResult(ShellState.ToolUnavailable)
        val stage = try {
            System.loadLibrary("server_launcher_core")
            if (!isolated()) return ShellResult(ShellState.ToolUnavailable)
            inspectLocalPty()
        } catch (_: LinkageError) { return ShellResult(ShellState.ToolUnavailable) }
        catch (_: SecurityException) { return ShellResult(ShellState.ToolUnavailable) }
        return ShellResult(ShellState.Finished,localPtyMessage(stage),if (stage == 3) 0 else 1)
    }

    private fun identity(): ShellResult {
        if (!isolated()) return ShellResult(ShellState.ToolUnavailable)
        return try { isolatedId(Process.myUid(), Os.getuid(), Os.geteuid(), Os.getgid(), Os.getegid()) }
        catch (_: SecurityException) { ShellResult(ShellState.ToolUnavailable) }
    }

    private fun startProcess(argv: List<String>) = ProcessBuilder(argv)
        .directory(File("/")).redirectErrorStream(true).apply {
            environment().clear()
        }.start()

    private fun send(recipient: Messenger, result: ShellResult) {
        try {
            recipient.send(Message.obtain().apply {
                what = SHELL_CONSOLE
                arg1 = result.exitCode ?: -1
                arg2 = result.state.replyCode
                if (result.state == ShellState.Finished)
                    data = Bundle().apply { putString(SHELL_TEXT, result.text) }
            })
        } catch (_: RemoteException) { /* Caller retired. */ }
    }

    private fun close() {
        val owner = binding
        binding = null
        owner?.work?.cancel()
    }

    override fun onUnbind(intent: Intent): Boolean {
        if (intent.action == SHELL_CONSOLE_ACTION && binding?.address == intent.data) close()
        return false
    }

    override fun onDestroy() {
        close()
        super.onDestroy()
    }
}
