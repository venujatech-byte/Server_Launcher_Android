package dev.serverlauncher.ui.screens

import androidx.annotation.MainThread
import androidx.compose.runtime.*
import dev.serverlauncher.data.RdpAudioDevice
import dev.serverlauncher.data.RdpAudioStop
import dev.serverlauncher.data.RdpPlayback
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DesktopViewer

/** One explicit opt-in per RDP connection. Losing sound never disconnects the screen. */
@MainThread
internal class ViewerSound(private val scope: CoroutineScope) {
    private var source: DesktopViewer? = null
    private var playback: RdpPlayback? = null
    private var reader: Job? = null
    var ended by mutableStateOf<RdpAudioStop?>(null)
        private set

    fun attach(peer: DesktopViewer) {
        // The user may have muted or switched tasks while RDP was negotiating.
        if (ended != null) { peer.stopAudio(); return }
        source = peer
        if (!peer.audioAvailable()) stop(RdpAudioStop.Unavailable)
    }

    fun play(device: RdpAudioDevice, current: () -> Boolean) {
        val peer = source ?: return
        if (playback != null || ended != null) return
        val output = RdpPlayback(device, { scope.isActive && current() }, ::stop)
        playback = output
        if (!output.start()) return
        reader = scope.launch(Dispatchers.Main) {
            try {
                while (isActive) {
                    // Native waits for a wave or retirement. No timer or idle polling.
                    val packet = peer.nextAudio() ?: break
                    if (!output.offer(packet.bytes, packet.rate, packet.channels)) break
                    yield() // Never starve focus changes behind a burst of tiny packets.
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Playback failure is local to this optional channel. */ }
            finally { stop(RdpAudioStop.Unavailable) }
        }
    }

    fun stop(reason: RdpAudioStop = RdpAudioStop.Muted) {
        if (ended != null) return
        ended = reason
        playback?.close()
        playback = null
        reader?.cancel()
        reader = null
        val peer = source
        source = null
        peer?.stopAudio()
    }
}
