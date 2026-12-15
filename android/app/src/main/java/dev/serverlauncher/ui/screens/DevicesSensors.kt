package dev.serverlauncher.ui.screens

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.sqrt

@Composable
internal fun PhoneSensors() {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.getSystemService(SensorManager::class.java) }
    val names = remember(manager) {
        try {
            manager?.getSensorList(Sensor.TYPE_ALL).orEmpty().asSequence()
                .map { it.name }.distinct().take(64).sorted().joinToString("\n")
        } catch (_: RuntimeException) { "" }
    }
    var checking by remember { mutableStateOf(false) }
    if (manager != null && names.isNotEmpty()) {
        ListRow(R.drawable.ic_activity, if (checking) "Stop check" else "Start 60-second check",
            "Light, proximity and motion on this page only. Nothing saved.", onClick = { checking = !checking })
        if (checking) {
            val check = remember(manager) { SensorCheck(manager) }
            LifecycleResumeEffect(check) {
                check.start()
                onPauseOrDispose { check.stop(); checking = false }
            }
            LaunchedEffect(check) { delay(60_000L); checking = false }
            if (check.readings.isEmpty()) {
                Text("No supported readings available.", Modifier.padding(16.dp), color = Muted, style = Body)
            } else {
                KeyValueCard(*check.readings.values.toTypedArray())
                if (check.motion.size > 1) Sparkline(check.motion, Blue)
            }
        }
    }
    Text(names.ifEmpty { "No sensors reported." }, Modifier.padding(16.dp), style = Body, color = Muted)
}

/** One foreground check. Never retain axis samples or subscribe to other sensor types. */
private class SensorCheck(private val manager: SensorManager) : SensorEventListener {
    val readings = mutableStateMapOf<Int, Pair<String, String>>()
    var motion by mutableStateOf(emptyList<Float>())
    private var nextMotion = 0L
    private var closed = false

    fun start() {
        if (closed || readings.isNotEmpty()) return
        fun watch(type: Int, title: String) {
            try {
                val sensor = manager.getDefaultSensor(type) ?: return
                if (manager.registerListener(this, sensor, 2_000_000)) readings[type] = title to "Waiting…"
            } catch (_: RuntimeException) { /* Device policy can deny an individual sensor. */ }
        }
        watch(Sensor.TYPE_LIGHT, "Light")
        watch(Sensor.TYPE_PROXIMITY, "Proximity")
        watch(Sensor.TYPE_ACCELEROMETER, "Acceleration incl. gravity")
    }

    fun stop() {
        closed = true
        manager.unregisterListener(this)
        readings.clear()
        motion = emptyList()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val type = event.sensor.type
        val title = readings[type]?.first ?: return
        val v = event.values
        if (closed || v.isEmpty() || !v[0].isFinite()) return
        val reading = when (type) {
            Sensor.TYPE_LIGHT -> if (v[0] >= 0f) "%.1f lx".format(Locale.ROOT, v[0]) else return
            Sensor.TYPE_PROXIMITY -> when {
                v[0] < 0f -> return
                v[0] >= event.sensor.maximumRange && event.sensor.maximumRange > 0f -> "Far"
                else -> "%.1f cm".format(Locale.ROOT, v[0])
            }
            Sensor.TYPE_ACCELEROMETER -> {
                // The requested period is only a hint; bound UI updates even on faster hardware.
                if (event.timestamp < nextMotion || v.size < 3) return
                val norm = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                if (!norm.isFinite()) return
                nextMotion = event.timestamp + 2_000_000_000L
                motion = (motion + norm).takeLast(30)
                "%.1f m/s²".format(Locale.ROOT, norm)
            }
            else -> return
        }
        readings[type] = title to reading
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
