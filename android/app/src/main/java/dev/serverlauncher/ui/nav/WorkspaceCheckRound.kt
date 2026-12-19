package dev.serverlauncher.ui.nav

import androidx.compose.runtime.mutableStateMapOf
import dev.serverlauncher.data.hasVerifiedRoute
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Workspaces

internal data class WorkspaceProbeProfile(val config: HostConfig, val pin: String?) {
    val eligible get() = config.port != 0.toUShort() && !config.unlock &&
        hasVerifiedRoute(config.strict, config.address, pin)
}

/** A fresh identity for each change to the exact saved configs or their pins, not unrelated storage. */
internal class WorkspaceProbeRoster(val profiles: List<WorkspaceProbeProfile>)

internal fun Workspaces?.probeRoster(previous: WorkspaceProbeRoster? = null): WorkspaceProbeRoster? =
    this?.let { snapshot ->
        val profiles = snapshot.hosts.map { WorkspaceProbeProfile(it.copy(), snapshot.pins[it.id]) }
        previous?.takeIf { it.profiles == profiles } ?: WorkspaceProbeRoster(profiles)
    }

/** This backend may report only TCP reachability. It never owns an authenticated session. */
internal fun interface WorkspaceProbe {
    suspend fun check(address: String, port: Int, current: () -> Boolean): WorkspaceReachability
}

private const val MAX_PROFILES = 12
private const val PARALLEL_PROBES = 3
private const val PROBE_MS = 1_200L

/** One main-thread round per unlocked Shell generation. A stale result is never shown or retried. */
internal class WorkspaceCheckRound(private val probe: WorkspaceProbe) {
    private val states = mutableStateMapOf<WorkspaceProbeProfile, WorkspaceReachability>()
    private var generation: Any? = null
    private var job: Job? = null
    private var permit = AtomicBoolean(false)
    private var started = false

    fun status(owner: Any, profile: WorkspaceProbeProfile): WorkspaceReachability =
        if (generation === owner) states[profile] ?: WorkspaceReachability.Unknown else WorkspaceReachability.Unknown

    suspend fun once(owner: Any, profiles: List<WorkspaceProbeProfile>, current: () -> Boolean) {
        if (started || !current()) return
        started = true
        generation = owner
        val allowed = AtomicBoolean(true)
        permit = allowed
        job = currentCoroutineContext().job
        fun admit() = allowed.get() && current()
        try {
            val candidates = profiles.filter { it.eligible }.distinctBy { it.config.id }.take(MAX_PROFILES)
            coroutineScope {
                for (batch in candidates.chunked(PARALLEL_PROBES)) {
                    if (!admit()) break
                    batch.map { profile ->
                        launch {
                            if (!admit()) return@launch
                            states[profile] = WorkspaceReachability.Checking
                            val result = withTimeoutOrNull(PROBE_MS) {
                                probe.check(profile.config.address, profile.config.port.toInt(), ::admit)
                            } ?: WorkspaceReachability.Unreachable
                            if (isActive && admit()) states[profile] = result
                        }
                    }.joinAll()
                }
            }
        } finally {
            allowed.set(false)
            if (permit === allowed) {
                job = null
                if (!currentCoroutineContext().isActive || !current()) clear()
            }
        }
    }

    private fun clear() {
        generation = null
        states.clear()
    }

    fun retire() {
        permit.set(false)
        job?.cancel()
        clear()
    }
}
