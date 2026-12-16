package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class RdpPlaybackTest {
    private class Fake : RdpAudioDevice {
        lateinit var lose: (RdpAudioStop) -> Unit
        var onOpen: () -> Unit = {}
        var capacity: Int? = 256
        var ceiling = 0
        var openCount = 0
        var writeCount = 0
        var closeCount = 0
        var written: Int? = null
        override fun observe(stop: (RdpAudioStop) -> Unit) { lose = stop }
        override fun open(rate: Int, channels: Int, ceiling: Int): Int? {
            openCount++
            this.ceiling = ceiling
            onOpen()
            return capacity
        }
        override fun write(pcm: ByteArray): Int {
            assertTrue(pcm.all { it == 3.toByte() })
            writeCount++
            return written ?: pcm.size
        }
        override fun close() { closeCount++ }
    }

    private val device = Fake()
    private var current = true
    private val losses = mutableListOf<RdpAudioStop>()
    private fun playback() = RdpPlayback(device, { current }) { losses += it }

    private fun RdpPlayback.packet(size: Int = 16, rate: Int = 48_000, channels: Int = 2): Boolean {
        val bytes = ByteArray(size) { 3 }
        return offer(bytes, rate, channels).also { assertTrue(bytes.all { it == 0.toByte() }) }
    }

    @Test fun explicitArmIsSilentAndNeverRevivesAfterClose() {
        val sink = playback()
        assertFalse(sink.packet())
        assertTrue(sink.start())
        assertFalse(sink.start())
        assertEquals(0, device.openCount)
        assertTrue(sink.packet())
        sink.close()
        sink.close()
        device.lose(RdpAudioStop.Focus)
        assertFalse(sink.packet())
        assertFalse(sink.start())
        assertEquals(1, device.openCount)
        assertEquals(1, device.closeCount)
        assertTrue(losses.isEmpty())
    }

    @Test fun invalidFramesNeverReachTheDevice() {
        for ((size, rate, channels) in listOf(
            Triple(0, 48_000, 2), Triple(3, 44_100, 1), Triple(6, 48_000, 2),
            Triple(16, 8_000, 1), Triple(16, 48_000, 0), Triple(16, 48_000, 3),
            Triple(7_684, 48_000, 2), Triple(65_536, 44_100, 1)
        )) {
            val sink = playback()
            assertTrue(sink.start())
            assertFalse(sink.packet(size, rate, channels))
            assertEquals(RdpAudioStop.Format, losses.last())
        }
        assertEquals(0, device.openCount)
        assertEquals(0, device.writeCount)
    }

    @Test fun shortWritesDropWholeFramesWithoutRetryAndFormatIsFixed() {
        val sink = playback()
        assertTrue(sink.start())
        assertTrue(sink.packet(7_680))
        assertEquals(5_760, device.ceiling)
        device.written = 4
        assertTrue(sink.packet())
        device.written = 0
        assertTrue(sink.packet())
        assertEquals(RdpAudioStats(256, 7_680, 1_921L, 7L), sink.stats)
        assertFalse(sink.packet(channels = 1))
        assertEquals(3, device.writeCount)
        assertEquals(RdpAudioStop.Format, losses.single())
    }

    @Test fun focusLossBackgroundOrUnplugImmediatelyRetireTheOwner() {
        for (reason in listOf(RdpAudioStop.Inactive, RdpAudioStop.Focus, RdpAudioStop.Unplugged)) {
            val sink = playback()
            assertTrue(sink.start())
            assertTrue(sink.packet(3_528, 44_100, 1))
            assertEquals(5_292, device.ceiling)
            device.lose(reason)
            device.lose(reason)
            assertFalse(sink.packet())
            assertEquals(reason, losses.last())
        }
        assertEquals(3, losses.size)
        assertEquals(3, device.closeCount)
        assertEquals(3, device.writeCount)
    }

    @Test fun revokedRouteDuringOpenAndFocusDenialNeverWrite() {
        device.capacity = null
        playback().run { assertTrue(start()); assertFalse(packet()) }
        device.capacity = 5_761
        playback().run { assertTrue(start()); assertFalse(packet()) }
        device.capacity = 100
        device.onOpen = { current = false }
        playback().run { assertTrue(start()); assertFalse(packet()) }
        assertFalse(playback().start())
        assertEquals(listOf(RdpAudioStop.Focus, RdpAudioStop.Unavailable,
            RdpAudioStop.Inactive, RdpAudioStop.Inactive), losses)
        assertEquals(0, device.writeCount)
        assertEquals(4, device.closeCount)
    }

    @Test fun staleOwnerAndLateFocusEventsDoNotReleaseANewSession() {
        val first = playback()
        assertTrue(first.start())
        assertTrue(first.packet())
        val late = device.lose
        current = false
        assertFalse(first.packet())
        current = true
        val next = playback()
        assertTrue(next.start())
        late(RdpAudioStop.Focus)
        assertTrue(next.packet())
        assertEquals(listOf(RdpAudioStop.Inactive), losses)
        assertEquals(2, device.writeCount)
        next.close()
        assertEquals(2, device.closeCount)
    }

    @Test fun failureOrWithdrawalDuringOpenReleasesExactlyOnceAndWipesInput() {
        device.onOpen = { throw IllegalStateException() }
        playback().run { assertTrue(start()); assertFalse(packet()); close() }
        device.onOpen = { device.lose(RdpAudioStop.Focus) }
        playback().run { assertTrue(start()); assertFalse(packet()); close() }
        assertEquals(0, device.writeCount)
        assertEquals(2, device.closeCount)
        assertEquals(listOf(RdpAudioStop.Unavailable, RdpAudioStop.Focus), losses)
    }

    @Test fun failedOrMisalignedPlatformWritesAreTerminal() {
        for (error in listOf(-6, 2, 20)) {
            val sink = playback()
            device.written = error
            assertTrue(sink.start())
            assertFalse(sink.packet())
            assertFalse(sink.packet())
            assertEquals(RdpAudioStop.Unavailable, losses.last())
        }
        assertEquals(3, device.closeCount)
        assertEquals(3, device.writeCount)
    }
}
