package dev.serverlauncher.data

import android.os.SystemClock
import androidx.compose.runtime.*
import dev.serverlauncher.R
import kotlinx.coroutines.*
import uniffi.server_launcher_core.*

internal enum class TailscaleStep { Review, Connecting, Verify, Browser, Continue, Failed }

/** One explicit SSH check. Never publish a session or issue a command while the browser owns focus. */
internal class TailscaleSignIn(
    private val scope: CoroutineScope,
    private val sameOwner: () -> Boolean,
    private val foreground: () -> Boolean,
    private val relock: () -> Boolean,
    private val devicePrompt: () -> Boolean,
    private val open: suspend (HostConfig,String,TailscaleCheck) -> Session,
) : TailscaleCheck {
    var step by mutableStateOf(TailscaleStep.Review)
        private set
    var error by mutableIntStateOf(0)
        private set
    var browserUnavailable by mutableStateOf(false)
        private set
    private var browserAttempted = false
    private var ticket: TailscaleTicket? = null
    private var running: Job? = null
    private val accepted = CompletableDeferred<Unit>()
    private var retired = false
    private var promptStop = false
    private var openedBrowser = false
    // Valid before or after the Connection's ON_STOP observer. The picker never owns this check.
    val browserHandoff get() = openedBrowser && !retired && !relock() && sameOwner() &&
        running?.isActive == true && ticket?.current == true

    fun ready() = !retired && scope.isActive && sameOwner() && foreground()

    // The callback can run on a Rust worker. Do not expose the token as Compose state or log text.
    override fun requireLogin(token: String) {
        scope.launch(Dispatchers.Main.immediate) {
            if (running?.isActive != true || retired) return@launch
            if (step != TailscaleStep.Connecting || !sameOwner() || ticket?.offer(token) != true)
                stop(R.string.tail_invalid)
            else step = TailscaleStep.Verify
        }
    }

    fun launchBrowser(automatic: Boolean, launch: (String) -> Unit) {
        if (step != TailscaleStep.Verify || !ready() || running?.isActive != true) return
        if (automatic && (browserAttempted || relock())) return
        browserAttempted = true
        val check = ticket ?: return stop(R.string.tail_expired)
        try {
            if (!check.openLogin(launch)) return stop(R.string.tail_expired)
        } catch (_: RuntimeException) {
            if (!retired && sameOwner()) {
                if (check.current) browserUnavailable = true else stop(R.string.tail_expired)
            }
            return
        }
        if (!retired && sameOwner()) {
            browserUnavailable = false
            step = TailscaleStep.Browser
            openedBrowser = true
        }
    }

    fun requestUnlock(unlock: (() -> Unit) -> Unit, authorized: () -> Unit) {
        val requested = step
        if (!ready() || requested != TailscaleStep.Review && requested != TailscaleStep.Continue) return
        promptStop = requested == TailscaleStep.Continue
        unlock {
            promptStop = false
            if (step == requested && ready()) authorized()
        }
    }

    fun mayPark(): Boolean {
        val ownPrompt = promptStop
        promptStop = false
        if (retired || !sameOwner() || running?.isActive != true) return false
        val check = ticket ?: return false
        // App Lock never allows browser parking. Only this pending device prompt can use
        // the vault's existing, short-lived keyguard holding policy on older Android.
        return check.permitStop(relock()) ||
            ownPrompt && step == TailscaleStep.Continue && check.current && devicePrompt()
    }

    private fun deadlineMessage(check: TailscaleTicket) =
        if (check.challenged) R.string.tail_expired else R.string.tail_no_approval

    fun resumed() {
        val check = ticket
        check?.resumed()
        promptStop = false
        openedBrowser = false
        // The elapsed deadline can pass during sleep before the coroutine timer runs.
        if (!retired && error == 0 && running?.isActive == true && check != null && !check.current && sameOwner()) {
            stop(deadlineMessage(check))
        }
    }

    fun approve() {
        if (step != TailscaleStep.Continue || !ready()) return
        if (ticket?.current != true) stop(R.string.tail_expired) else accepted.complete(Unit)
    }

    fun stop(reason: Int = 0) {
        retired = true
        ticket?.clear()
        if (reason != 0) { error = reason; step = TailscaleStep.Failed }
        running?.cancel()
    }

    suspend fun authenticate(config: HostConfig, fingerprint: String): Session {
        if (!ready() || step != TailscaleStep.Review || !hasVerifiedRoute(config.strict,config.address,fingerprint)
            || config.port.toInt() != 22) throw RemoteException.Trust()
        val check = TailscaleTicket(SystemClock::elapsedRealtime)
        ticket = check
        running = currentCoroutineContext().job
        step = TailscaleStep.Connecting
        var parked: Session? = null
        try {
            val result = withTimeout(TAILSCALE_WAIT_MS) {
                val next = open(config,fingerprint,this@TailscaleSignIn)
                parked = next
                ensureActive()
                if (!sameOwner() || !check.current) throw RemoteException.Offline()
                if (check.challenged) {
                    step = TailscaleStep.Continue
                    accepted.await()
                }
                ensureActive()
                if (!ready() || !check.current || !next.connected()) throw RemoteException.Offline()
                next
            }
            parked = null
            return result
        } catch (_: TimeoutCancellationException) {
            error = deadlineMessage(check)
            step = TailscaleStep.Failed
            throw RemoteException.Offline()
        } catch (e: RemoteException) {
            error = when {
                !check.current -> deadlineMessage(check)
                e is RemoteException.Denied || e is RemoteException.Permission -> R.string.tail_denied
                e is RemoteException.Trust || e is RemoteException.Locked -> e.messageId()
                else -> R.string.tail_unreachable
            }
            step = TailscaleStep.Failed
            throw e
        } finally {
            check.clear()
            running = null
            parked?.let { try { it.retire() } finally { it.close() } }
        }
    }
}
