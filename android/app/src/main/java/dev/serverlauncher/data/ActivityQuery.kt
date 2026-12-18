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
            (range == null || entry.time in range) && matches(entry,search,sourceName,resultName)
        }
    }

    /** One future wake, just when a matching row enters or leaves the inclusive window. */
    fun nextChangeInMillis(events: List<ActivityEvent>, now: Long, sourceName: (ActivityKind) -> String,
                           resultName: (ActivityResultCode) -> String): Long? {
        val duration = period.millis ?: return null
        val start = now.coerceAtLeast(Long.MIN_VALUE + duration) - duration
        val search = text.trim()
        var next: Long? = null
        for (event in events) {
            if (!matches(event,search,sourceName,resultName)) continue
            val at = event.time
            val boundary = when {
                at > now -> at
                at >= start && at < Long.MAX_VALUE - duration -> at + duration + 1
                else -> continue
            }
            if (next == null || boundary < next) next = boundary
        }
        return next?.let { if (now < 0 && it > Long.MAX_VALUE + now) Long.MAX_VALUE else it - now }
    }

    private fun matches(entry: ActivityEvent, search: String, sourceName: (ActivityKind) -> String,
                        resultName: (ActivityResultCode) -> String): Boolean =
        (result == null || entry.result == result) && (source == null || entry.kind == source) &&
            (search.isEmpty() || sourceName(entry.kind).contains(search,true) ||
                resultName(entry.result).contains(search,true))
}
