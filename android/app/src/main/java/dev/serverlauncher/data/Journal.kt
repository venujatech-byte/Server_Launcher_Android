package dev.serverlauncher.data

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** No free-form strings in an activity event: labels are localized only when displayed. */
@Serializable
enum class ActivityKind {
    Workspace, Host, Connection, Project, Console, Command, Script, Service, Transfer,
    Docker, Desktop, Device, Backup, Security, Settings, Http, Package, Runtime
}

@Serializable
enum class ActivityResultCode { Success, Started, Warning, Failed, Cancelled }

@Serializable
internal data class ActivityEvent(val time: Long, val kind: ActivityKind, val result: ActivityResultCode)

@Serializable
internal data class LogOptions(
    val enabled: Boolean = true,
    val retain: Boolean = false,
    val limit: Int = 500,
    val sources: Set<ActivityKind> = ActivityKind.entries.toSet()
) {
    init { require(limit in listOf(100, 500, 1500)) }
}

@Serializable
internal data class Journal(
    val options: LogOptions = LogOptions(),
    val events: List<ActivityEvent> = emptyList()
) {
    fun append(event: ActivityEvent): Journal = append(listOf(event))

    fun append(batch: List<ActivityEvent>): Journal {
        if (!options.enabled) return this
        val accepted = batch.filter { it.kind in options.sources }
        if (accepted.isEmpty()) return this
        val cap = options.limit
        if (accepted.size >= cap) return copy(events = accepted.takeLast(cap))
        val first = (events.size + accepted.size - cap).coerceAtLeast(0)
        return copy(events = buildList(events.size - first + accepted.size) {
            for (i in first until events.size) add(events[i])
            addAll(accepted)
        })
    }

    // Never retroactively persist activity observed while retention was off.
    fun configure(next: LogOptions): Journal = Journal(next,
        if (next.retain && !options.retain) emptyList() else events.takeLast(next.limit))

    fun persisted(): String? {
        val snapshot = if (options.retain) this else copy(events = emptyList())
        return if (snapshot == Journal()) null else Json.encodeToString(snapshot)
    }

    companion object {
        fun load(value: String?): Journal {
            if (value == null) return Journal()
            val parsed = Json.decodeFromString<Journal>(value)
            require(parsed.events.size <= parsed.options.limit)
            require(parsed.options.retain || parsed.events.isEmpty())
            return parsed
        }
    }
}

internal fun List<ActivityEvent>.report(): String = buildString {
    appendLine("Time (UTC)\tSource\tResult")
    for (event in this@report) {
        append(Instant.ofEpochMilli(event.time))
        append('\t'); append(event.kind.name)
        append('\t'); appendLine(event.result.name)
    }
}
