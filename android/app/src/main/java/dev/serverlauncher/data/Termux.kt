package dev.serverlauncher.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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

private const val PACKAGE = "com.termux"
private const val RUN = "com.termux.RUN_COMMAND"
private val service = ComponentName(PACKAGE, "com.termux.app.RunCommandService")
const val PERMISSION = "com.termux.permission.RUN_COMMAND"

/** Private receiver reached only by a one-shot, explicitly targeted PendingIntent. */
class CommandResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TermuxCallbacks.deliver(intent.action ?: return) {
            val result = intent.getBundleExtra("result") ?: return@deliver invalidResult()
            @Suppress("DEPRECATION") // Reject missing or mis-typed keys rather than defaulting to success.
            decodeTermuxResult(
                result.get("err") as? Int, result.get("exitCode") as? Int,
                result.getString("stdout"), result.getString("stderr"),
                result.getString("stdout_original_length"), result.getString("stderr_original_length"),
            )
        }
    }
}

private fun CommandSpec.request(interactive: Boolean = false) =
    TermuxRequest(path, arguments, workingDirectory = workdir, interactive = interactive)

class Termux internal constructor(private val context: Context, private val visible: () -> Boolean) {
    private val prefs = context.getSharedPreferences("integration", Context.MODE_PRIVATE)
    private val pending = mutableMapOf<String, PendingIntent>()
    private val launch get() = context.packageManager.getLaunchIntentForPackage(PACKAGE)
    private var binding: String? = null
    private var revision = 0L
    private var verifying = false
    private var retired = false
    var directory by mutableStateOf("")
    var installed by mutableStateOf(false)
        private set
    var allowed by mutableStateOf(false)
        private set
    var linked by mutableStateOf(false)
        private set
    var profiles by mutableStateOf(emptyList<String>())
        private set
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

    @Suppress("DEPRECATION") // The API 26-compatible overloads also work on newer Android releases.
    private fun currentBinding(): String? = try {
        val pm = context.packageManager
        val info = pm.getServiceInfo(service, 0)
        val app = pm.getPackageInfo(PACKAGE, 0)
        if (info.enabled && info.applicationInfo.enabled && info.exported &&
            info.permission == PERMISSION && pm.getPermissionInfo(PERMISSION, 0).packageName == PACKAGE)
            info.applicationInfo.uid.toString() + ":" + app.firstInstallTime + ":" + app.lastUpdateTime
        else null
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun refresh() {
        if (retired) return
        val identity = currentBinding()
        installed = identity != null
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
        installed = false
        allowed = false
        linked = false
        binding = null
        invalidate()
    }

    /** Revoke authority first. A waiting Main.immediate coroutine may resume inside withdraw(). */
    private fun invalidate() {
        revision++
        profiles = emptyList()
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

    private fun send(request: TermuxRequest, callback: PendingIntent?): Boolean {
        val intent = Intent(RUN).setComponent(service)
            .putExtra(RUN + "_PATH", request.path)
            .putExtra(RUN + "_ARGUMENTS", request.argv.toTypedArray())
            .putExtra(RUN + "_WORKDIR", request.workdir)
            .putExtra(RUN + "_BACKGROUND", !request.interactive)
        request.stdin?.let { intent.putExtra(RUN + "_STDIN", it) }
        if (callback != null) intent.putExtra(RUN + "_PENDING_INTENT", callback)
        if (request.interactive) intent.putExtra(RUN + "_SESSION_ACTION", "0")
        return try { context.startService(intent) == service } catch (_: RuntimeException) { false }
    }

    private suspend fun dispatch(request: TermuxRequest, timeoutMillis: Long, probe: Boolean = false): TermuxResult {
        request.validationError?.let { return TermuxResult(message = it) }
        refresh()
        if (!visible()) return TermuxResult(message = "Return to Server Launcher and review the command again.")
        if (!allowed || !probe && !linked) return TermuxResult(message = context.getString(R.string.check_failed))
        if (request.distro != null && request.distro !in profiles)
            return TermuxResult(message = "Refresh and choose an installed PRoot profile.")
        if (timeoutMillis !in 1L..3_600_000L) return TermuxResult(message = "Invalid Termux result timeout.")
        val generation = revision
        val id = UUID.randomUUID().toString()
        // Termux fills a result Bundle. Mutation is confined to this explicit, unexported receiver.
        val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val callback = try {
            PendingIntent.getBroadcast(context, 0, Intent(context, CommandResult::class.java).setAction(id), flags)
        } catch (_: RuntimeException) { null } ?: return TermuxResult(message = context.getString(R.string.termux_failed))
        val response = TermuxCallbacks.register(id)
        pending[id] = callback
        return try {
            currentCoroutineContext().ensureActive()
            if (!request.claim()) return TermuxResult(message = "Review the command again before another run.")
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
            else result ?: TermuxResult(message = "No result in time. The process may still be running in Termux.")
        } finally {
            TermuxCallbacks.withdraw(id)
            pending.remove(id)?.cancel()
        }
    }

    /** Call only from a user-confirmed review of this exact immutable request. */
    suspend fun executeReviewed(request: TermuxRequest, timeoutMillis: Long = 60_000L): TermuxResult =
        withContext(Dispatchers.Main.immediate) { dispatch(request, timeoutMillis) }

    suspend fun verify(): Boolean = withContext(Dispatchers.Main.immediate) {
        if (retired || verifying) return@withContext false
        refresh()
        val generation = revision
        verifying = true
        linkError = null
        try {
            val result = dispatch(checkAccess().request(), 15_000L, probe = true)
            if (generation != revision) return@withContext false
            if (result.verifiesLink() && allowed && binding != null) {
                prefs.edit().putString("linkedInstall", binding).remove("linked").apply()
                linked = true
            } else {
                disconnect()
                linkError = result.message ?: context.getString(R.string.check_failed)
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
            val names = result.installedProfiles()
            profiles = names.orEmpty()
            selectedProfile = selectedProfile?.takeIf { it in profiles } ?: profiles.singleOrNull()
            profilesChecked = true
            if (names == null) profileError = result.message ?: "Could not list profiles. Check proot-distro in Termux."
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
                request.argv.getOrNull(1)?.let { it in profiles } == true)
        val accepted = visible() && linked && validProfile && request.validationError == null && send(request, null)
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
