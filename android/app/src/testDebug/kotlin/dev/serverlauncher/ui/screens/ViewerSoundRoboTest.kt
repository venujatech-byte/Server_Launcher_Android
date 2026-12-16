package dev.serverlauncher.ui.screens

import android.os.Looper
import dev.serverlauncher.data.RdpAudioDevice
import dev.serverlauncher.data.RdpAudioStop
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uniffi.server_launcher_core.DesktopViewer
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.PcmPacket

/** Only a suspended fake channel and a byte-counting sink. No AudioManager or RDP traffic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ViewerSoundRoboTest {
    private class Peer : DesktopViewer(NoHandle) {
        var pulls = 0
        var stops = 0
        val wave = CompletableDeferred<PcmPacket?>()
        override fun audioAvailable() = true
        override suspend fun nextAudio(): PcmPacket? {
            if (++pulls != 1) awaitCancellation()
            return wave.await()
        }
        override fun stopAudio() { stops++ }
    }

    private class Sink : RdpAudioDevice {
        lateinit var interrupt: (RdpAudioStop) -> Unit
        var writes = 0
        var closes = 0
        override fun observe(stop: (RdpAudioStop) -> Unit) { interrupt = stop }
        override fun open(rate: Int, channels: Int, ceiling: Int) = ceiling
        override fun write(pcm: ByteArray): Int { writes++; return pcm.size }
        override fun close() { closes++ }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sound = ViewerSound(scope)
    private val peer = Peer()
    private val sink = Sink()
    private val bytes = ByteArray(16) { 5 }
    private fun drain() = shadowOf(Looper.getMainLooper()).idle()
    @After fun teardown() { sound.stop(); scope.cancel(); peer.close() }

    @Test fun oneBlockedPullThenOneWriteAndFocusLossStopsTheNextPull() {
        sound.attach(peer)
        sound.play(sink) { true }
        drain()
        drain()
        assertEquals(1, peer.pulls)
        assertEquals(0, sink.writes)
        peer.wave.complete(PcmPacket(bytes, 48_000, 2))
        drain()
        assertTrue(bytes.all { it == 0.toByte() })
        assertEquals(1, sink.writes)
        assertEquals(2, peer.pulls)
        sink.interrupt(RdpAudioStop.Focus)
        assertEquals(1, peer.stops)
        assertEquals(1, sink.closes)
        sound.play(sink) { true }
        drain()
        assertEquals(2, peer.pulls)
        assertEquals(RdpAudioStop.Focus, sound.ended)
    }

    @Test fun routeLostDuringAwaitWipesLateWaveBeforePlayback() {
        var current = true
        sound.attach(peer)
        sound.play(sink) { current }
        drain()
        current = false
        peer.wave.complete(PcmPacket(bytes, 44_100, 1))
        drain()
        assertTrue(bytes.all { it == 0.toByte() })
        assertEquals(0, sink.writes)
        assertEquals(1, peer.stops)
        assertEquals(RdpAudioStop.Inactive, sound.ended)
    }

    @Test fun muteDuringLoginStopsTheNewChannelBeforeItCanPlay() {
        sound.stop()
        sound.attach(peer)
        sound.play(sink) { true }
        drain()
        assertEquals(1, peer.stops)
        assertEquals(0, peer.pulls)
        assertEquals(0, sink.writes)
        assertEquals(RdpAudioStop.Muted, sound.ended)
    }
}
