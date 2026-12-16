package dev.serverlauncher.data

import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import kotlinx.coroutines.*
import uniffi.server_launcher_core.CommandSpec
import uniffi.server_launcher_core.checkAccess
import uniffi.server_launcher_core.listDistros
import java.util.UUID

private fun CommandSpec.request(interactive: Boolean = false) =
    TermuxRequest(path, arguments, workingDirectory = workdir, interactive = interactive)

class Termux internal constructor(private val context: Context, private val visible: () -> Boolean) {
    private val prefs = context.getSharedPreferences("integration", Context.MODE_PRIVATE)
    private val pending = mutableMapOf<String, PendingIntent>()
    private val launch get() = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
    private var binding: String? = null
    private var revision = 0L
    private var approval = 0L
    private var verifying = false
    private var retired = false
    var directory by mutableStateOf("")
    internal var serviceState by mutableStateOf<TermuxBinding>(TermuxBinding.Missing)
        private set
    val installed get() = serviceState is TermuxBinding.Ready
    var allowed by mutableStateOf(false)
        private set
    var linked by mutableStateOf(false)
        private set
    internal var listedProfiles by mutableStateOf(emptyList<String>())
        private set
    val profiles by derivedStateOf { listedProfiles.filter { it.length <= MAX_GUEST_ALIAS } }
    var selectedProfile by mutableStateOf<String?>(null)
        private set
    var profileError by mutableStateOf<String?>(null)
        private set
    var profilesChecked by mutableStateOf(false)
        private set
    var checkingProfiles by mutableStateOf(false)
        private set
    var linkError by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        if (retired) return
        serviceState = context.termuxBinding()
        val identity = (serviceState as? TermuxBinding.Ready)?.identity
        allowed = installed && context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        val next = identity.takeIf { allowed }
        if (binding != next) {
            binding = next
            invalidate()
        }
        linked = allowed && prefs.getString("linkedInstall", null) == binding
        if (!linked) prefs.edit().remove("linked").remove("linkedInstall").apply()
    }

    /** A disposed session cannot rebind on resume or revoke a later session's approval. */
    internal fun retire() {
        if (retired) return
        retired = true
        serviceState = TermuxBinding.Missing
        allowed = false
        linked = false
        binding = null
        invalidate()
    }

    /** Revoke authority first. A waiting Main.immediate coroutine may resume inside withdraw(). */
    private fun invalidate() {
        revision++
        listedProfiles = emptyList()
        profilesChecked = false
        selectedProfile = null
        profileError = null
        linkError = null
        directory = ""
        val active = pending.toMap()
        pending.clear()
        for ((id, callback) in active) {
            TermuxCallbacks.withdraw(id)
            callback.cancel()
        }
    }

    fun disconnect() {
        if (retired) return
        linked = false
        prefs.edit().remove("linked").remove("linkedInstall").apply()
        invalidate()
    }

    fun open() {
        if (retired || !visible()) return
        try { context.startActivity(requireNotNull(launch)) }
        catch (_: RuntimeException) { failed() }
    }

    private fun failed() = Toast.makeText(context, R.string.termux_failed, Toast.LENGTH_LONG).show()

    private fun send(request: TermuxRequest, callback: PendingIntent?, userOpensTerminal: Boolean = false): Boolean = try {
        val intent = request.termuxIntent(callback, userOpensTerminal)
        // RunCommandService promotes itself in onCreate/onStartCommand on API 26+.
        // Request it once while resumed. An OS denial must not trigger a second dispatch.
        !retired && visible() && allowed && context.startForegroundService(intent) == intent.component
    } catch (_: RuntimeException) { false }

    private suspend fun dispatch(request: TermuxRequest, timeoutMillis: Long, probe: Boolean = false): TermuxResult {
        request.validationError?.let { return TermuxResult(message = it) }
        refresh()
        if (!visible()) return TermuxResult(message = "Return to Server Launcher and review the command again.")
        if (!allowed || !probe && !linked) return TermuxResult(message = context.getString(R.string.check_failed))
        if (request.guestAlias != null && request.guestAlias !in profiles)
            return TermuxResult(message = "Refresh and choose an installed PRoot profile.")
        if (timeoutMillis !in 1L..3_600_000L) return TermuxResult(message = "Invalid Termux result timeout.")
        if (!request.claim()) return TermuxResult(message = "Review the command again before another run.")
        // A foreground receipt can contain the terminal transcript. Prompts and results stay in Termux.
        if (request.interactive) {
            currentCoroutineContext().ensureActive()
            val status = if (send(request, null)) "Sent to Termux. Open Termux to finish and check the result."
                else context.getString(R.string.termux_failed)
            return TermuxResult(message = status)
        }
        val generation = revision
        val approved = approval
        val id = UUID.randomUUID().toString()
        val callback = context.termuxReceipt(id) ?: return TermuxResult(message = context.getString(R.string.termux_failed))
        val response = TermuxCallbacks.register(id)
        pending[id] = callback
        return try {
            currentCoroutineContext().ensureActive()
            if (!send(request, callback)) return TermuxResult(message = context.getString(R.string.termux_failed))
            val result = try {
                withTimeoutOrNull(timeoutMillis) { response.await() }
            } catch (cancelled: CancellationException) {
                // Withdrawal of the child callback is not cancellation of the caller.
                currentCoroutineContext().ensureActive()
                if (generation == revision) throw cancelled
                null
            }
            if (generation == revision) refresh()
            if (generation != revision || !allowed || !probe && !linked)
                TermuxResult(message = "Termux access changed. The process may still be running in Termux.")
            else if (!probe && result?.policyDenied == true && approval == approved) {
                // Never revoke a newer verification, reset profiles or cancel unrelated commands.
                prefs.edit().remove("linkedInstall").apply()
                linked = false
                linkError = result.message
                result
            } else result ?: TermuxResult(message = if (probe) context.getString(R.string.termux_probe_timeout)
                else "No result in time. The process may still be running in Termux.")
        } finally {
            TermuxCallbacks.withdraw(id)
            pending.remove(id)?.cancel()
        }
    }

    /** Call only from a user-confirmed review of this exact immutable request. */
    suspend fun executeReviewed(request: TermuxRequest, timeoutMillis: Long = 60_000L): TermuxResult =
        withContext(Dispatchers.Main.immediate) { dispatch(request, timeoutMillis) }

    suspend fun verify(current: () -> Boolean = { true }): Boolean = withContext(Dispatchers.Main.immediate) {
        if (retired || verifying || !visible() || !current()) return@withContext false
        refresh()
        val generation = revision
        verifying = true
        linkError = null
        try {
            val result = dispatch(checkAccess().request(), 15_000L, probe = true)
            // An echo arriving after the user leaves setup is not ongoing consent.
            if (generation != revision || !visible() || !current()) return@withContext false
            if (result.verifiesLink() && allowed && binding != null) {
                prefs.edit().putString("linkedInstall", binding).remove("linked").apply()
                if (!linked) profileError = null // Relinking retires the previous guest access error.
                approval++
                linked = true
            } else {
                disconnect()
                linkError = when {
                    result.fileMissing -> context.getString(R.string.termux_probe_missing)
                    result.message != null -> result.message
                    result.exitCode != 0 -> context.getString(R.string.termux_probe_exit)
                    result.truncated || result.stderr.isNotEmpty() -> context.getString(R.string.termux_probe_warning)
                    else -> context.getString(R.string.termux_probe_mismatch)
                }
            }
            linked
        } finally { verifying = false }
    }

    suspend fun refreshProfiles() = withContext(Dispatchers.Main.immediate) {
        if (retired || checkingProfiles) return@withContext
        refresh()
        val generation = revision
        checkingProfiles = true
        profileError = null
        try {
            val result = dispatch(listDistros().request(), 15_000L)
            if (generation != revision) return@withContext
            if (result.policyDenied) {
                profileError = result.message
                return@withContext
            }
            val names = result.installedProfiles()
            listedProfiles = names.orEmpty()
            // Discovery is not consent to use the only (or a replacement) guest.
            selectedProfile = selectedProfile?.takeIf { it in profiles }
            profilesChecked = true
            if (names == null) profileError = if (result.fileMissing)
                context.getString(R.string.proot_list_missing)
            else result.message ?: context.getString(R.string.proot_list_failed)
        } finally { checkingProfiles = false }
    }

    fun selectProfile(alias: String) {
        if (alias in profiles) selectedProfile = alias
    }

    /** Foreground launch means accepted by the service, never evidence of process success. */
    fun foreground(spec: CommandSpec): Boolean {
        refresh()
        val request = spec.request(interactive = true)
        val validProfile = request.path != TERMUX_BIN + "proot-distro" ||
            (!checkingProfiles && request.argv.firstOrNull() == "login" &&
                request.argv.getOrNull(1)?.let { it == selectedProfile && it in profiles } == true)
        val accepted = visible() && linked && validProfile && request.validationError == null &&
            send(request, null, userOpensTerminal = true)
        if (!accepted) failed()
        return accepted
    }
}

@Composable
fun rememberTermux(stopWhenLocked: () -> Boolean = { false }): Termux {
    val lockEnabled by rememberUpdatedState(stopWhenLocked)
    val access = LocalAccess.current
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val integration = remember(context, owner) {
        Termux(context) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }.apply { refresh() }
    }
    // Do not rely on disposal alone: a stopped window can pause recomposition.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (lockEnabled() && access?.challenge?.current != true) integration.retire()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { integration.refresh() }
    DisposableEffect(integration) { onDispose { integration.retire() } }
    return integration
}
