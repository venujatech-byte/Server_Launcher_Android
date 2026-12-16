package dev.serverlauncher.data

internal enum class ActivityPeriod(val millis: Long?) {
    AnyTime(null), Hour(3_600_000), Day(86_400_000), Week(604_800_000)
}

/** Filter the bounded journal without changing what it records or retains. */
internal data class ActivityQuery(
    val text: String = "",
    val result: ActivityResultCode? = null,
    val source: ActivityKind? = null,
    val period: ActivityPeriod = ActivityPeriod.AnyTime
) {
    fun select(events: List<ActivityEvent>, now: Long, sourceName: (ActivityKind) -> String,
               resultName: (ActivityResultCode) -> String): List<ActivityEvent> {
        val range = period.millis?.let { (now.coerceAtLeast(Long.MIN_VALUE + it) - it)..now }
        val search = text.trim()
        return events.asReversed().filter { entry ->
            (result == null || entry.result == result) &&
                (source == null || entry.kind == source) &&
                (range == null || entry.time in range) &&
                (search.isEmpty() || sourceName(entry.kind).contains(search, true) ||
                    resultName(entry.result).contains(search, true))
        }
    }
}
