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

/** One approved session and one output reader; UI calls and publications stay on main. */
internal class SshTerminalRun(
    private val scope: CoroutineScope, private val owner: Session,
    private val selected: () -> Boolean = { true }, private val eligible: () -> Boolean,
) {
    private var peer: SshTerminal? = null
    private var stream: Job? = null
    private var write: Job? = null
    private val pending = TerminalInputQueue()
    private val chunks = mutableStateListOf<TerminalChunk>()
    private var index = 0L
    val output: List<TerminalChunk> get() = chunks
    fun acceptsInput() = selected() && peer?.let(::owns) == true
    fun inputPending() = write != null || pending.isNotEmpty
    var phase by mutableStateOf(TerminalPhase.Review)
        private set
    var notice by mutableIntStateOf(0)
        private set

    fun open() {
        if (phase != TerminalPhase.Review || !selected() || !eligible()) return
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
                    val packet = next.nextDisplay()
                    if (!isActive || !owns(next)) break
                    if (packet == null) {
                        finish(R.string.terminal_ended)
                        break
                    }
                    if (packet.text.reviewedUtf8Size(multiline = true) !in 0..4099) {
                        finish(R.string.terminal_failed)
                        break
                    }
                    if (packet.text.isNotEmpty()) {
                        if (chunks.size == 15) chunks.removeAt(0)
                        val colors = if (packet.colors.size <= 64) packet.colors.map {
                            TerminalPaintRange(it.start.toInt(),it.end.toInt(),it.palette.toInt())
                        } else emptyList()
                        chunks.add(TerminalChunk(index++,packet.text,checkedTerminalColors(packet.text,colors)))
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
        if (!acceptsInput() || value.reviewedUtf8Size() !in 1..1024) return false
        return dispatch(TerminalWrite.Text(value.encodeToByteArray()))
    }

    fun key(value: TerminalKey): Boolean = dispatch(TerminalWrite.Key(value))

    fun modified(letter: Char, ctrl: Boolean, alt: Boolean): Boolean {
        if ((!ctrl && !alt) || letter !in 'a'..'z' && letter !in 'A'..'Z') return false
        return dispatch(TerminalWrite.Modified(letter.code.toUByte(),ctrl,alt))
    }

    /** Only the local display; queued native output and unsent input are unaffected. */
    fun clearOutput() {
        if (selected() && chunks.isNotEmpty() && (phase == TerminalPhase.Open || phase == TerminalPhase.Ended) && eligible())
            chunks.clear()
    }

    private fun dispatch(value: TerminalWrite): Boolean {
        val target = peer
        if (target == null || !selected() || !owns(target)) { value.discard(); return false }
        if (!pending.offer(value)) {
            // Never skip a keystroke then send the remainder (possibly ending with Enter).
            finish(R.string.terminal_input_overflow)
            return false
        }
        if (write != null) return true
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (isActive && owns(target) && pending.isNotEmpty) {
                    val next = pending.take() ?: break
                    try {
                        when (next) {
                            is TerminalWrite.Text -> target.sendText(next.bytes)
                            is TerminalWrite.Key -> target.press(next.key)
                            is TerminalWrite.Modified -> target.pressModifiedLetter(next.letter,next.ctrl,next.alt)
                        }
                    } finally { next.discard() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && owns(target)) finish(errorLabel(e))
            } finally {
                if (write === coroutineContext[Job]) {
                    pending.clear()
                    write = null
                }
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

    fun end() {
        if (phase == TerminalPhase.Open && eligible()) finish(R.string.terminal_ended)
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
        pending.clear()
        write?.cancel()
        write = null
        stream?.cancel()
        stream = null
        target?.release()
    }
}

private fun SshTerminal.release() {
    try { if (!uniffiIsDestroyed) disconnect() }
    catch (_: IllegalStateException) { /* Another owner already retired the native handle. */ }
    finally {
        try { close() }
        catch (_: IllegalStateException) { /* The native handle was already closed. */ }
    }
}
