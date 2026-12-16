package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import dev.serverlauncher.R
import dev.serverlauncher.data.messageId
import dev.serverlauncher.data.reviewedUtf8Size
import kotlinx.coroutines.*
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.SshTerminal
import uniffi.server_launcher_core.TerminalKey

internal enum class TerminalPhase { Review, Opening, Open, Ended, Retired }
internal data class TerminalChunk(val index: Long, val text: String)

/** One approved session and one output reader; UI calls and publications stay on main. */
internal class SshTerminalRun(
    private val scope: CoroutineScope, private val owner: Session, private val eligible: () -> Boolean
) {
    private var peer: SshTerminal? = null
    private var stream: Job? = null
    private var write: Job? by mutableStateOf(null)
    private val chunks = mutableStateListOf<TerminalChunk>()
    private var index = 0L
    val output: List<TerminalChunk> get() = chunks
    val sending get() = write != null
    var phase by mutableStateOf(TerminalPhase.Review)
        private set
    var notice by mutableIntStateOf(0)
        private set

    fun open() {
        if (phase != TerminalPhase.Review || !eligible()) return
        phase = TerminalPhase.Opening
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!eligible()) return@launch
                val next = owner.openTerminal()
                if (!isActive || phase != TerminalPhase.Opening || !eligible()) {
                    next.release()
                    return@launch
                }
                peer = next
                phase = TerminalPhase.Open
                while (isActive && owns(next)) {
                    val packet = next.nextOutput()
                    if (!isActive || !owns(next)) break
                    if (packet == null) {
                        finish(R.string.terminal_ended)
                        break
                    }
                    if (packet.reviewedUtf8Size(multiline = true) !in 0..4099) {
                        finish(R.string.terminal_failed)
                        break
                    }
                    if (packet.isNotEmpty()) {
                        if (chunks.size == 15) chunks.removeAt(0)
                        chunks.add(TerminalChunk(index++,packet))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && eligible() && phase != TerminalPhase.Retired) finish(errorLabel(e))
            } finally {
                if (phase == TerminalPhase.Opening || phase == TerminalPhase.Open) retire()
                if (stream === coroutineContext[Job]) stream = null
            }
        }
        stream = task
        task.start()
    }

    fun text(value: String): Boolean {
        if (value.reviewedUtf8Size() !in 1..1024) return false
        return dispatch { target ->
            val bytes = value.encodeToByteArray()
            try { target.sendText(bytes) } finally { bytes.fill(0) }
        }
    }

    fun key(value: TerminalKey): Boolean = dispatch { it.press(value) }

    /** Only the local display; queued native output and unsent input are unaffected. */
    fun clearOutput() {
        if (chunks.isNotEmpty() && (phase == TerminalPhase.Open || phase == TerminalPhase.Ended) && eligible())
            chunks.clear()
    }

    private fun dispatch(send: suspend (SshTerminal) -> Unit): Boolean {
        val target = peer ?: return false
        if (write != null || !owns(target)) return false
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (owns(target)) send(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && owns(target)) finish(errorLabel(e))
            } finally {
                if (write === coroutineContext[Job]) write = null
            }
        }
        write = task
        task.start()
        return true
    }

    private fun owns(target: SshTerminal) =
        phase == TerminalPhase.Open && peer === target && eligible()

    private fun errorLabel(error: Exception) = (error as? RemoteException)?.messageId()
        ?.takeUnless { it == R.string.remote_failed } ?: R.string.terminal_failed

    private fun finish(label: Int) {
        phase = TerminalPhase.Ended
        notice = label
        shutdown()
    }

    fun retire() {
        if (phase == TerminalPhase.Retired) return
        phase = TerminalPhase.Retired
        chunks.clear()
        notice = 0
        shutdown()
    }

    private fun shutdown() {
        val target = peer
        peer = null
        target?.release()
        write?.cancel()
        write = null
        stream?.cancel()
        stream = null
    }
}

private fun SshTerminal.release() {
    try { if (!uniffiIsDestroyed) disconnect() }
    catch (_: IllegalStateException) { /* Another owner already retired the native handle. */ }
    finally { close() }
}
