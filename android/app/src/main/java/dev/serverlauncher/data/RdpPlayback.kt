package dev.serverlauncher.data

import androidx.annotation.MainThread

internal enum class RdpAudioStop { Muted, Inactive, Format, Focus, Unplugged, Unavailable }

// Submitted means accepted by AudioTrack, not proof of audible playback.
internal data class RdpAudioStats(
    val capacityFrames: Int, val largestPacketBytes: Int,
    val submittedFrames: Long, val droppedFrames: Long
)

internal interface RdpAudioDevice : AutoCloseable {
    fun observe(stop: (RdpAudioStop) -> Unit)
    /** Effective queue capacity in frames, or null if focus was denied. */
    fun open(rate: Int, channels: Int, ceiling: Int): Int?
    fun write(pcm: ByteArray): Int
}

/**
 * One user opt-in, one authenticated viewer. Close before replacing or disconnecting it.
 * Only negotiated PCM16LE reaches this sink. No extra queue: native retains at most 120 ms
 * and supplies at most 40 ms per offer. Short writes drop the remainder, never block or retry.
 */
@MainThread
internal class RdpPlayback(
    private val device: RdpAudioDevice,
    private val current: () -> Boolean,
    private val onStopped: (RdpAudioStop) -> Unit,
) : AutoCloseable {
    private enum class State { New, Armed, Playing, Closed }
    private var state = State.New
    private var sampleRate = 0
    private var channelCount = 0
    private var capacity = 0
    private var largest = 0
    private var submitted = 0L
    private var dropped = 0L
    val stats get() = RdpAudioStats(capacity, largest, submitted, dropped)

    /** Call only on an explicit opt-in. No valid packet means no track or focus request. */
    fun start(): Boolean {
        if (state != State.New) return false
        state = State.Armed
        return try {
            if (!current()) return stop(RdpAudioStop.Inactive)
            device.observe { stop(it) }
            state == State.Armed
        } catch (_: RuntimeException) { stop(RdpAudioStop.Unavailable) }
    }

    /** Takes ownership, including malformed and late packets. A false result stops the pull loop. */
    fun offer(bytes: ByteArray, rate: Int, channels: Int): Boolean {
        try {
            if (state == State.New || state == State.Closed) return false
            if (!current()) return stop(RdpAudioStop.Inactive)
            if (rate != 44_100 && rate != 48_000 || channels !in 1..2) return stop(RdpAudioStop.Format)
            val stride = channels * 2
            if (bytes.isEmpty() || bytes.size % stride != 0 || bytes.size / stride > rate / 25)
                return stop(RdpAudioStop.Format)
            if (state == State.Armed) {
                val ceiling = rate * 120 / 1000
                val actual = device.open(rate, channels, ceiling) ?: return stop(RdpAudioStop.Focus)
                if (state != State.Armed) return false
                if (actual !in 1..ceiling) return stop(RdpAudioStop.Unavailable)
                if (!current()) return stop(RdpAudioStop.Inactive)
                capacity = actual
                sampleRate = rate
                channelCount = channels
                state = State.Playing
            }
            if (rate != sampleRate || channels != channelCount) return stop(RdpAudioStop.Format)
            val count = device.write(bytes)
            if (count !in 0..bytes.size || count % stride != 0) return stop(RdpAudioStop.Unavailable)
            largest = maxOf(largest, bytes.size)
            submitted += count / stride
            dropped += (bytes.size - count) / stride
            return state == State.Playing
        } catch (_: RuntimeException) {
            return stop(RdpAudioStop.Unavailable)
        } finally { bytes.fill(0) }
    }

    private fun stop(reason: RdpAudioStop?): Boolean {
        if (state == State.Closed) return false
        state = State.Closed
        device.close()
        if (reason != null) onStopped(reason)
        return false
    }

    override fun close() { stop(null) }
}
