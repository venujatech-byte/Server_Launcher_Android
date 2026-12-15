package dev.serverlauncher.data

import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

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
    fun append(event: ActivityEvent): Journal {
        if (!options.enabled || event.kind !in options.sources) return this
        return copy(events = (events + event).takeLast(options.limit))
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

internal data class LogSnapshot(
    val workspace: String? = null,
    val journal: Journal = Journal(),
    val failed: Boolean = false,
    val dropped: Boolean = false
)

/** One active workspace, one serialized read/write stream, compare-and-set via the native vault. */
internal class LogWriter(
    private val load: (String) -> String?,
    private val save: (String, String?, String?) -> Unit
) {
    private val mutable = MutableStateFlow(LogSnapshot())
    val state: StateFlow<LogSnapshot> = mutable
    private var expected: String? = null

    fun open(workspace: String) {
        expected = null
        mutable.value = try {
            val data = load(workspace)
            val journal = Journal.load(data)
            expected = data
            LogSnapshot(workspace, journal)
        } catch (_: Exception) {
            LogSnapshot(workspace, failed = true)
        }
    }

    fun close(workspace: String) {
        if (state.value.workspace == workspace) {
            expected = null
            mutable.value = LogSnapshot()
        }
    }

    fun update(workspace: String, change: (Journal) -> Journal): Boolean {
        val current = state.value
        if (current.workspace != workspace || current.failed) return false
        val next = change(current.journal)
        if (next == current.journal) return true
        try {
            val data = next.persisted()
            if (data != expected) {
                save(workspace, expected, data)
                expected = data
            }
        } catch (_: Exception) {
            // A stale expected value, closed vault or failed write must never show as success.
            mutable.value = current.copy(failed = true)
            return false
        }
        mutable.value = current.copy(journal = next)
        return true
    }

    fun overflow(workspace: String) {
        val current = state.value
        if (current.workspace == workspace) mutable.value = current.copy(dropped = true)
    }
}

object ActivityLog {
    private val writer = LogWriter(
        { readNotebook(it, "logs") },
        { workspace, expected, value -> saveNotebook(workspace, "logs", expected, value) }
    )
    internal val state get() = writer.state
    // Control changes always have room; a burst of event calls cannot queue unbounded data or block UI.
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val pending = AtomicInteger()
    private val overflowPending = AtomicBoolean()

    init {
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            for (action in queue) action()
        }
    }

    fun open(workspace: String) { queue.trySend { writer.open(workspace) } }
    fun close(workspace: String) { queue.trySend { writer.close(workspace) } }

    fun record(workspace: String, kind: ActivityKind, result: ActivityResultCode = ActivityResultCode.Success) {
        val count = pending.incrementAndGet()
        if (count > 128) {
            pending.decrementAndGet()
            if (!overflowPending.getAndSet(true)) queue.trySend {
                writer.overflow(workspace)
                overflowPending.set(false)
            }
            return
        }
        val event = ActivityEvent(System.currentTimeMillis(), kind, result)
        queue.trySend {
            try { writer.update(workspace) { it.append(event) } }
            finally { pending.decrementAndGet() }
        }
    }

    internal suspend fun revise(workspace: String, change: (Journal) -> Journal): Boolean {
        val ack = CompletableDeferred<Boolean>()
        queue.send { ack.complete(writer.update(workspace, change)) }
        return ack.await()
    }
}
