package dev.serverlauncher.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.text.format.Formatter
import dev.serverlauncher.R
import java.util.Locale
import uniffi.server_launcher_core.MonitorSource
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.RemoteException

internal suspend fun readRemoteMonitor(session: Session, page: MonitorPage, pid: String?): MonitorSnapshot {
    check(session.connected())
    val target = page.target(pid)
    val rows = page.panel?.let { session.panel(it, target) }
        ?: session.monitor(requireNotNull(page.source), target)
    if (page == MonitorPage.WholeDisks) {
        check(session.connected())
        return wholeDiskSnapshot(rows)
    }
    if (page == MonitorPage.Ram) {
        check(session.connected())
        val (chart, details) = rows.partition { it.id == "ram" }
        return MonitorSnapshot(details, chart)
    }
    val highlights = when (page) {
        MonitorPage.Sensors -> rows
        MonitorPage.Cpu, MonitorPage.Top -> {
            try {
                session.monitor(MonitorSource.HIGHLIGHTS, "").filter { it.id == "cpu" }
            } catch (_: RemoteException.Failed) {
                // A restricted /proc/stat must not hide CPU details or process rows.
                emptyList()
            }
        }
        MonitorPage.Graphics -> rows.filter { it.id.endsWith(":gpu_busy_percent") }
        MonitorPage.Temperature -> rows.filter { it.subtitle.endsWith(" °C") }.maxByOrNull {
            it.subtitle.removeSuffix(" °C").toFloatOrNull() ?: Float.NEGATIVE_INFINITY
        }?.let { listOf(it) }.orEmpty()
        MonitorPage.Storage -> rows.filter { it.id == "/" }.map {
            PanelRow(it.id, it.title, it.state, it.subtitle, "")
        }
        MonitorPage.Power -> rows.map { PanelRow(it.id, it.title, it.state, it.subtitle, "") }
        else -> emptyList()
    }
    check(session.connected())
    return MonitorSnapshot(if (page == MonitorPage.Sensors) emptyList() else rows, highlights)
}

// No root, shell, usage-access grants, nearby scans, storage grants or enumeration
// of other applications. In particular TrafficStats covers only our own UID.
internal fun readPhoneMonitor(context: Context, page: MonitorPage): MonitorSnapshot {
    require(page == MonitorPage.Sensors || page in MonitorPage.phonePages)
    val rows = mutableListOf<PanelRow>()
    val highlights = mutableListOf<PanelRow>()
    val dashboard = page == MonitorPage.Sensors
    fun reading(id: String, label: Int, value: String) = PanelRow(id, context.getString(label), value, "", "")
    fun bytes(size: Long) = Formatter.formatShortFileSize(context, size)
    if (page == MonitorPage.Cpu) {
        rows += reading("cores", R.string.monitor_cores, Runtime.getRuntime().availableProcessors().toString())
        rows += reading("abi", R.string.monitor_abi, Build.SUPPORTED_ABIS.joinToString())
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != Build.UNKNOWN)
            rows += reading("chip", R.string.monitor_chip, Build.SOC_MODEL)
    }
    if (dashboard || page == MonitorPage.Ram) {
        context.getSystemService(ActivityManager::class.java)?.let { am ->
            val mem = ActivityManager.MemoryInfo().apply { am.getMemoryInfo(this) }
            monitorPercent(mem.totalMem - mem.availMem, mem.totalMem)?.let {
                highlights += reading("ram", R.string.memory, "$it%")
                if (!dashboard) {
                    rows += reading("total", R.string.monitor_total, bytes(mem.totalMem))
                    rows += reading("free", R.string.monitor_free, bytes(mem.availMem))
                    rows += reading("low", R.string.monitor_threshold, bytes(mem.threshold))
                    rows += reading("pressure", R.string.monitor_low, context.getString(
                        if (mem.lowMemory) R.string.monitor_yes else R.string.monitor_no))
                }
            }
        }
    }
    if (dashboard || page == MonitorPage.Storage) {
        val storage = StatFs(context.filesDir.absolutePath)
        val total = storage.totalBytes
        val available = storage.availableBytes
        monitorPercent(total - storage.freeBytes, total)?.let {
            highlights += reading("disk", R.string.monitor_storage, "$it%")
            if (!dashboard) {
                rows += reading("total", R.string.monitor_total, bytes(total))
                rows += reading("free", R.string.monitor_available, bytes(available))
                rows += reading("used", R.string.monitor_used, bytes(total - storage.freeBytes))
            }
        }
    }
    if (dashboard || page == MonitorPage.Power || page == MonitorPage.Temperature) {
        // Read the sticky status once; never leave a receiver registered.
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery != null && battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) {
            if (page != MonitorPage.Temperature) {
                val percentage = monitorCharge(battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
                if (percentage != null) {
                    val value = reading("power", R.string.monitor_charge, "$percentage%")
                    highlights += value
                    if (!dashboard) rows += value
                }
                if (!dashboard) {
                    val status = when (battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                        BatteryManager.BATTERY_STATUS_CHARGING -> R.string.monitor_charging
                        BatteryManager.BATTERY_STATUS_DISCHARGING -> R.string.monitor_discharging
                        BatteryManager.BATTERY_STATUS_FULL -> R.string.monitor_full
                        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> R.string.monitor_not_charging
                        else -> null
                    }
                    if (status != null) rows += reading("status", R.string.monitor_status, context.getString(status))
                    val health = when (battery.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
                        BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
                        BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
                        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheated"
                        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Overvoltage"
                        BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
                        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
                        else -> null
                    }
                    if (health != null) rows += PanelRow("health", "Battery health", health, "", "")
                    val voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                    if (voltage > 0) rows += reading("voltage", R.string.monitor_voltage, "$voltage mV")
                }
            }
            if (!dashboard) {
                val tenths = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (tenths in -1000..2000) {
                    val temp = reading("temp", R.string.monitor_battery_temp,
                        String.format(Locale.ROOT, "%.1f °C", tenths / 10f))
                    rows += temp
                    if (page == MonitorPage.Temperature) highlights += temp
                }
            }
        }
    }
    if (page == MonitorPage.Traffic) {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx >= 0) rows += reading("rx", R.string.monitor_received, bytes(rx))
        if (tx >= 0) rows += reading("tx", R.string.monitor_sent, bytes(tx))
    }
    return MonitorSnapshot(rows, highlights)
}
