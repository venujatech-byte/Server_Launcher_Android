package dev.serverlauncher.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class AndroidRdpAudio(context: Context, private val lifecycle: Lifecycle) : RdpAudioDevice {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var stopped: ((RdpAudioStop) -> Unit)? = null
    private var request: AudioFocusRequest? = null
    private var track: AudioTrack? = null
    private var maxFrames = 0
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY)
            stopped?.invoke(RdpAudioStop.Inactive)
    }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) stopped?.invoke(RdpAudioStop.Unplugged)
        }
    }
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.isSink }) stopped?.invoke(RdpAudioStop.Unplugged)
        }
    }

    override fun observe(stop: (RdpAudioStop) -> Unit) {
        stopped = stop
        lifecycle.addObserver(observer)
        ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        checkNotNull(manager).registerAudioDeviceCallback(devices, main)
    }

    override fun open(rate: Int, channels: Int, ceiling: Int): Int? {
        check(ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN)
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min in 1..ceiling * channels * 2)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).apply {
            if (Build.VERSION.SDK_INT >= 29) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }.build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(mask).setSampleRate(rate).build()
        val player = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(ceiling * channels * 2).build()
        track = player
        maxFrames = ceiling
        check(player.state == AudioTrack.STATE_INITIALIZED)
        check(player.sampleRate == rate && player.channelCount == channels &&
            player.audioFormat == AudioFormat.ENCODING_PCM_16BIT)
        if (player.bufferSizeInFrames > ceiling) player.setBufferSizeInFrames(ceiling)
        val capacity = player.bufferSizeInFrames
        check(capacity in 1..ceiling)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes).setWillPauseWhenDucked(true).setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0) stopped?.invoke(RdpAudioStop.Focus)
            }, main).build()
        request = focus
        if (manager?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
        player.play()
        return capacity
    }

    override fun write(pcm: ByteArray): Int {
        val player = checkNotNull(track)
        // A changed output route can enlarge the platform buffer.
        check(player.bufferSizeInFrames in 1..maxFrames)
        val data = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        return player.write(data, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
    }

    // A streaming AudioTrack.stop() alone drains queued frames. Discard them instead.
    override fun close() {
        val watching = stopped != null
        stopped = null
        safely { track?.pause() }
        safely { track?.flush() }
        safely { request?.let { manager?.abandonAudioFocusRequest(it) } }
        safely { track?.release() }
        track = null
        request = null
        if (watching) {
            safely { lifecycle.removeObserver(observer) }
            safely { manager?.unregisterAudioDeviceCallback(devices) }
            safely { context.unregisterReceiver(noisy) }
        }
    }

    private inline fun safely(action: () -> Unit) {
        try { action() } catch (_: RuntimeException) { /* Still retire the remaining resources. */ }
    }
}
