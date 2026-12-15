package dev.serverlauncher.ui.screens

import android.content.BroadcastReceiver
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.BatteryManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.MonitorPage
import dev.serverlauncher.data.readPhoneMonitor
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

/** Synthetic sticky broadcasts and sensor events only. No live hardware. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
class DeviceStatusRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val sensors get() = shadowOf(app.getSystemService(SensorManager::class.java))
    private lateinit var owner: ActivityController<FragmentActivity>

    @After fun close() { if (::owner.isInitialized) owner.pause().stop().destroy() }

    @Test fun powerReusesOneStickyReadAndNeverInventsHealth() {
        val battery = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 51)
            .putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_TEMPERATURE, 387)
            .putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_OVERHEAT)
        var reads = 0
        val context = object : ContextWrapper(app) {
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent {
                assertNull(receiver)
                assertTrue(filter.hasAction(Intent.ACTION_BATTERY_CHANGED))
                reads++
                return battery
            }
        }
        fun power() = readPhoneMonitor(context, MonitorPage.Power).rows.associate { it.id to it.subtitle }
        assertEquals(mapOf("power" to "51%", "health" to "Overheated", "temp" to "38.7 °C"), power())
        assertEquals(1, reads)
        battery.putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        assertFalse(power().containsKey("health"))
        battery.putExtra(BatteryManager.EXTRA_PRESENT, false)
        assertTrue(power().isEmpty())
    }

    private fun add(type: Int): Sensor = ShadowSensor.newInstance(type).also {
        shadowOf(it).setName("Test sensor $type")
        sensors.addSensor(it)
    }

    private fun open() {
        owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        owner.get().setContent { LauncherTheme { PhoneSensors() } }
        ui.waitForIdle()
        assertTrue(sensors.listeners.isEmpty())
    }

    private fun start() {
        ui.onNodeWithText("Start 60-second check").performClick()
        ui.waitForIdle()
    }

    @Test fun onlyReviewedTypesAreUsedAndPauseDoesNotRestartSampling() {
        val light = add(Sensor.TYPE_LIGHT)
        val motion = add(Sensor.TYPE_ACCELEROMETER)
        val other = add(Sensor.TYPE_GYROSCOPE)
        open()
        start()
        ui.runOnIdle {
            val listener = sensors.listeners.single()
            assertTrue(sensors.hasListener(listener, light))
            assertTrue(sensors.hasListener(listener, motion))
            assertFalse(sensors.hasListener(listener, other))
            fun sample(sensor: Sensor, vararg values: Float) {
                sensors.sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(sensor)
                    .setTimestamp(100L).setValues(values).build(), sensor)
            }
            sample(light, 24f)
            sample(light, Float.NaN)
            sample(motion, 3f, 4f, 0f)
            sample(motion, 0f, 0f, 1f)
        }
        ui.onNodeWithText("24.0 lx").assertExists()
        ui.onNodeWithText("5.0 m/s²").assertExists()
        owner.pause()
        assertTrue(sensors.listeners.isEmpty())
        owner.resume()
        ui.onNodeWithText("24.0 lx").assertDoesNotExist()
        ui.onNodeWithText("Start 60-second check").assertExists()
        assertTrue(sensors.listeners.isEmpty())
    }

    @Test fun deniedOrExpiredChecksLeaveNoListeners() {
        add(Sensor.TYPE_PROXIMITY)
        open()
        sensors.setForceListenersToFail(true)
        start()
        ui.onNodeWithText("No supported readings available.").assertExists()
        assertTrue(sensors.listeners.isEmpty())
        ui.onNodeWithText("Stop check").performClick()
        sensors.setForceListenersToFail(false)
        start()
        assertTrue(sensors.listeners.isNotEmpty())
        ui.mainClock.advanceTimeBy(60_100L)
        ui.waitForIdle()
        assertTrue(sensors.listeners.isEmpty())
        ui.onNodeWithText("Start 60-second check").assertExists()
    }
}
