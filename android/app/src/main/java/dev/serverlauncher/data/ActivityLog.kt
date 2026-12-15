package dev.serverlauncher.data

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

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
            val data = if (!next.options.retain && current.journal.options == next.options) expected else next.persisted()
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

/**
 * Adjacent events for one workspace share a vault write. A control, clear,
 * settings change, or workspace transition always closes the preceding batch.
 * Only the single IO consumer touches the writer. Never hold this lock over IO.
 */
internal class LogInbox(private val writer: LogWriter) {
    private class Batch(val workspace: String, event: ActivityEvent) {
        val events = arrayListOf(event)
    }

    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private var tail: Batch? = null
    private var pending = 0
    private var overflow = false

    suspend fun processNext() = queue.receive().invoke()

    @Synchronized
    fun control(action: () -> Unit) {
        tail = null
        queue.trySend(action)
    }

    @Synchronized
    fun record(workspace: String, event: ActivityEvent) {
        if (pending >= 128) {
            if (!overflow) {
                overflow = true
                control {
                    writer.overflow(workspace)
                    synchronized(this) { overflow = false }
                }
            }
            return
        }
        pending++
        val last = tail
        if (last != null && last.workspace == workspace) {
            last.events.add(event)
            return
        }
        val group = Batch(workspace, event)
        tail = group
        queue.trySend {
            synchronized(this) { if (tail === group) tail = null }
            try {
                writer.update(workspace) { it.append(group.events) }
            } finally {
                synchronized(this) { pending -= group.events.size }
            }
        }
    }
}

object ActivityLog {
    private val writer = LogWriter(
        { readNotebook(it, "logs") },
        { workspace, expected, value -> saveNotebook(workspace, "logs", expected, value) }
    )
    internal val state get() = writer.state
    private val inbox = LogInbox(writer)

    init {
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            while (isActive) inbox.processNext()
        }
    }

    fun open(workspace: String) = inbox.control { writer.open(workspace) }
    fun close(workspace: String) = inbox.control { writer.close(workspace) }

    fun record(workspace: String, kind: ActivityKind, result: ActivityResultCode = ActivityResultCode.Success) {
        inbox.record(workspace, ActivityEvent(System.currentTimeMillis(), kind, result))
    }

    internal suspend fun revise(workspace: String, change: (Journal) -> Journal): Boolean {
        val ack = CompletableDeferred<Boolean>()
        inbox.control { ack.complete(writer.update(workspace, change)) }
        return ack.await()
    }
}
