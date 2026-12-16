package dev.serverlauncher.data

import android.app.Service
import android.content.Intent
import android.os.*
import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

internal const val SHELL_COMMAND = "line"
internal const val SHELL_TEXT = "text"
internal const val SHELL_LIMIT = 16 * 1024

internal fun validShellLine(value: String) = value.length <= 1024 && value.isNotBlank() && value.reviewedUtf8Size() in 1..4096

internal fun basicOutput(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    val part = ByteArray(2048)
    while (bytes.size() <= SHELL_LIMIT) {
        val n = input.read(part, 0, minOf(part.size, SHELL_LIMIT + 1 - bytes.size()))
        if (n < 0) break
        if (n == 0) throw IOException("Empty read")
        bytes.write(part, 0, n)
    }
    return bytes.toByteArray().decodeToString(0, minOf(bytes.size(), SHELL_LIMIT)) +
        if (bytes.size() > SHELL_LIMIT) "\n[Output limited to 16 KiB]" else ""
}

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
                    work.launch { execute(plan, recipient, mode) }
                }
            }
            true
        }).binder
    }

    private suspend fun execute(plan: ShellInvocation, recipient: Messenger, mode: Int) {
        try {
            currentCoroutineContext().ensureActive()
            val process = ProcessBuilder(plan.argv)
                .directory(File("/")).redirectErrorStream(true).apply {
                    environment().clear()
                    environment()["PATH"] = "/system/bin"
                    environment()["HOME"] = "/"
                }.start()
            child.set(process)
            // An unconditional deadline, independent of the UI and a possibly blocked read.
            deadline = work.launch {
                delay(6_000)
                if (child.compareAndSet(process, null)) {
                    failed(recipient, mode)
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
            recipient.send(Message.obtain().apply {
                what = mode
                arg1 = if (process.isAlive) -1 else process.exitValue()
                data = Bundle().apply { putString(SHELL_TEXT, output) }
            })
        } catch (_: RemoteException) {
            // The caller closed before the result arrived.
        } catch (_: IOException) {
            failed(recipient, mode)
        } catch (_: SecurityException) {
            failed(recipient, mode)
        } finally {
            deadline?.cancel()
            child.getAndSet(null)?.destroyForcibly()
        }
    }

    private fun failed(recipient: Messenger, mode: Int) {
        try { recipient.send(Message.obtain().apply { what = mode }) }
        catch (_: RemoteException) { /* Caller retired. */ }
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
