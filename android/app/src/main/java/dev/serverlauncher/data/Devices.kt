package dev.serverlauncher.data

import java.io.InputStream

private val serialPattern = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
private val words = Regex("\\s+")
private val modelPattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,75}")
private val capacity = Regex("[0-9]{1,12}(\\.[0-9]{1,2})?[KMGTPE]?i?B?", RegexOption.IGNORE_CASE)

/** No serial entry field. Only a unique online row can become a target; never persist this object. */
internal class ListedPhone private constructor(val serial: String, val label: String) {
    val shortId get() = "…" + serial.takeLast(4)
    companion object {
        fun online(output: String): List<ListedPhone>? {
            if (output.length > 128 * 1024) return null
            val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            if (lines.firstOrNull() != "List of devices attached" || lines.size > 257) return null
            val rows = lines.drop(1).map { it.split(words) }
            val counts = rows.groupingBy { it.first() }.eachCount()
            return rows.mapNotNull { row ->
                val id = row.first()
                if (row.getOrNull(1) != "device" || !serialPattern.matches(id) || counts[id] != 1)
                    return@mapNotNull null
                val model = row.firstOrNull { it.startsWith("model:") }?.substringAfter(':')
                    ?.takeIf { modelPattern.matches(it) }?.replace('_', ' ')
                ListedPhone(id, model ?: "Android device")
            }
        }
    }
}

internal enum class PhoneProbe(val label: String) {
    DEVICES("Read connected devices"), MODEL("Model"), OS_RELEASE("Android version"),
    STORAGE("Free storage"), BATTERY("Battery")
}

internal fun localPhoneRequest(target: ListedPhone?, probe: PhoneProbe): TermuxRequest {
    require((probe == PhoneProbe.DEVICES) == (target == null))
    val argv = buildList {
        // Use only the ADB service on this phone, not an endpoint inherited from a shell profile.
        for (key in listOf("ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS", "ANDROID_ADB_SERVER_PORT", "ANDROID_SERIAL")) {
            add("-u")
            add(key)
        }
        add(TERMUX_BIN + "adb")
        if (target != null) addAll(listOf("-s", target.serial, "shell"))
        addAll(when (probe) {
            PhoneProbe.DEVICES -> listOf("devices", "-l")
            PhoneProbe.MODEL -> listOf("getprop", "ro.product.model")
            PhoneProbe.OS_RELEASE -> listOf("getprop", "ro.build.version.release")
            PhoneProbe.STORAGE -> listOf("df", "-h", "/data")
            PhoneProbe.BATTERY -> listOf("dumpsys", "battery")
        })
    }
    return TermuxRequest("env", argv)
}

/** Summarize a small set of public device status fields. Do not display raw dumps or identifiers. */
internal fun phoneReading(probe: PhoneProbe, output: String): String? {
    if (output.length > 64 * 1024) return null
    return when (probe) {
        PhoneProbe.DEVICES -> null
        PhoneProbe.OS_RELEASE, PhoneProbe.MODEL -> output.trim().takeIf {
            it.length in 1..96 && it.all { c -> c.isLetterOrDigit() || c in " _-.+()" }
        }
        PhoneProbe.STORAGE -> {
            val row = output.lineSequence().map { it.trim().split(words) }.singleOrNull {
                it.size >= 6 && it.last() == "/data" && capacity.matches(it[1]) && capacity.matches(it[3])
            }
            row?.let { it[3] + " of " + it[1] }
        }
        PhoneProbe.BATTERY -> {
            val rows = output.lines()
            fun number(key: String) = rows.map(String::trim).singleOrNull { it.startsWith("$key:") }
                ?.substringAfter(':')?.trim()?.toIntOrNull()
            val scale = number("scale")?.takeIf { it in 1..10000 } ?: return null
            val level = number("level")?.takeIf { it in 0..scale } ?: return null
            val temp = number("temperature")?.takeIf { it in -600..1300 }
            (100 * level / scale).toString() + "%" + (temp?.let { "  ·  " + it / 10.0 + " °C" } ?: "")
        }
    }
}

internal const val PICK_LIMIT = 12 * 1024 * 1024

internal class PickedBytes(val storage: ByteArray, val size: Int)

// A provider's length is just an allocation hint. Bound the stream itself, and give decoding and
// copying the actual length so a partially used buffer does not require a second full-size copy.
internal fun InputStream.readPickedBytes(limit: Int = PICK_LIMIT, hint: Long? = null): PickedBytes {
    require(limit in 1..PICK_LIMIT)
    val initial = hint?.takeIf { it in 1L..limit.toLong() }?.toInt() ?: 8192
    var bytes = ByteArray(initial.coerceIn(minOf(8192, limit), limit))
    var size = 0
    while (true) {
        if (size == bytes.size) {
            val next = read()
            if (next < 0) break
            require(size < limit)
            bytes = bytes.copyOf(minOf(limit, size * 2))
            bytes[size++] = next.toByte()
        } else {
            val room = minOf(8192, bytes.size - size)
            val count = read(bytes, size, room)
            if (count < 0) break
            require(count in 1..room)
            size += count
        }
    }
    return PickedBytes(bytes, size)
}

internal fun safeDocumentName(name: String?) = name.orEmpty().filter {
    it.isLetterOrDigit() || it in " ._-()"
}.trim(' ', '.').take(100).ifBlank { "document" }

internal fun imageSample(width: Int, height: Int): Int {
    require(width > 0 && height > 0 && width.toLong() * height <= 64_000_000L)
    var sample = 1
    while (maxOf(width, height) > 1024 * sample) sample *= 2
    return sample
}
