package dev.serverlauncher.data

internal enum class ServiceState { All, Active, Failed, Inactive }

internal fun filterJournal(text: String, query: String): String {
    val term = query.trim()
    if (term.isEmpty()) return text
    return text.lineSequence().filter { it.contains(term, ignoreCase = true) }.joinToString("\n")
}

internal fun ServiceState.accepts(value: String): Boolean = when (this) {
    ServiceState.All -> true
    ServiceState.Active -> value == "active"
    ServiceState.Failed -> value == "failed"
    ServiceState.Inactive -> value == "inactive"
}

// Read only the exact fields requested by the native systemctl show command.
// Descriptions and journal lines can contain equals signs and are never executable input.
internal fun serviceFields(text: String): Map<String, String> = buildMap {
    text.lineSequence().forEach { line ->
        val split = line.indexOf('=')
        if (split <= 0) return@forEach
        val field = line.substring(0, split)
        val value = line.substring(split + 1)
        if (value.isNotEmpty() && field.all { it.isLetterOrDigit() } && !containsKey(field))
            put(field, readableOutput(value))
    }
}

internal fun serviceMemory(bytes: String?): String? =
    bytes?.toLongOrNull()?.takeIf { it >= 0 }?.let { count ->
        when {
            count < 1024 -> "$count B"
            count < 1024L * 1024 -> "${count / 1024} KiB"
            else -> "${count / (1024L * 1024)} MiB"
        }
    }

// systemd reports a cumulative counter, not CPU utilisation. Ignore unavailable or unset counters.
internal fun serviceCpu(nanos: String?): String? {
    val n = nanos?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    val seconds = n / 1_000_000_000
    return when {
        n in 1..999_999 -> "<1 ms"
        seconds == 0L -> "${n / 1_000_000} ms"
        seconds < 60 -> "$seconds s"
        seconds < 3_600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3_600}h ${seconds / 60 % 60}m"
    }
}

// Display hint only. Native stop and restart re-check the live unit at execution time.
internal fun matchesProject(id: String?, fields: Map<String, String>): Boolean {
    val unit = projectUnit(id) ?: return false
    return fields["Id"] == unit && fields["LoadState"] == "loaded" &&
        fields["Transient"] == "yes" && fields["Description"] == "Server Launcher $id"
}

internal fun projectUnit(id: String?): String? = id?.takeIf {
    it.length == 32 && it.all { c -> c in 'a'..'f' || c in '0'..'9' }
}?.let { "server-launcher-$it.service" }
