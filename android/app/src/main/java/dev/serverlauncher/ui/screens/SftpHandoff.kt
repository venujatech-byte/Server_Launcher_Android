package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import java.lang.ref.WeakReference
import uniffi.server_launcher_core.Session

internal enum class SftpPick { Documents, Destination, Folder, Identity, FramePng, RdpOfferPng }
internal enum class IdentityFile { Key, Password, EncryptedKey, Passphrase }
internal sealed interface FileChoice {
    data class Upload(val folder: String) : FileChoice
    data class Download(val file: ReviewedFile) : FileChoice
    data object Folder : FileChoice
    data object FramePng : FileChoice
    data class RdpOfferPng(val plan: RdpOfferPlan) : FileChoice
    class Identity(val method: IdentityFile, val encryptedKey: Uri? = null) : FileChoice
}

/** Bind a result to the selected route and authentication policy, never an SSH session or password. */
internal data class FileScope(
    val workspace: String, val id: String?, val address: String?, val port: UShort?,
    val user: String?, val pin: String?, val strict: Boolean?, val passwordAuth: Boolean?, val unlock: Boolean?,
    val accountFingerprint: String?, val hasPassword: Boolean,
    val login: SshReauth = SshReauth.Saved,
) {
    fun needsLogin(choice: FileChoice) = choice is FileChoice.RdpOfferPng || login != SshReauth.Saved &&
        choice !is FileChoice.Identity && choice != FileChoice.Folder

    fun permits(choice: FileChoice): Boolean {
        if (choice == FileChoice.Folder) return true
        if (workspace.isBlank() || id != workspace || strict != true || address == null ||
            port == null || port == 0.toUShort() || user.isNullOrBlank() || unlock == null || passwordAuth == null) return false
        // Keys can be enrolled before verification; password files require the reviewed host key.
        if (choice is FileChoice.Identity) {
            val needsKey = choice.method == IdentityFile.Passphrase
            return validRemoteAddress(address) && passwordAuth == (choice.method == IdentityFile.Password) &&
                (!passwordAuth || hasVerifiedRoute(strict,address,pin)) &&
                (if (passwordAuth) !hasPassword else accountFingerprint == null) &&
                (if (needsKey) choice.encryptedKey?.let(::validGrantUri) == true else choice.encryptedKey == null)
        }
        if (choice is FileChoice.RdpOfferPng) {
            val plan = choice.plan
            if (privatePort(ViewerProtocol.RDP,address,plan.endpoint,plan.port.toString()) == null ||
                !validRdpAccount(plan.user) || plan.pin() == null) return false
        }
        return hasVerifiedRoute(strict,address,pin) && when (login) {
            SshReauth.Saved -> if (passwordAuth) hasPassword else !accountFingerprint.isNullOrBlank()
            SshReauth.PasswordOnce -> passwordAuth
            SshReauth.Tailscale -> port.toInt() == 22
        }
    }

    fun permitsRdpOffer() = permits(FileChoice.FramePng)

    override fun toString() = "FileScope"

    companion object {
        fun current(a: Actions): FileScope {
            val host = a.connection?.host
            val c = host?.config?.takeIf { host.id == a.workspace }
            return FileScope(a.workspace,c?.id,c?.address,c?.port,c?.user,host?.info?.fingerprint,
                c?.strict,c?.passwordAuth,c?.unlock,host?.identity?.fingerprint,host?.identity?.hasPassword == true,
                a.connection?.login ?: SshReauth.Saved)
        }
    }
}

/** Activity-owned only while the system picker is out. Never retain an Activity or navigation graph. */
internal class SftpHandoff : PickerHandoff<FileScope,SftpPick,FileChoice>() {
    private var launched = false
    private var stopped = false
    private var parked = false
    private var connection: WeakReference<Connection>? = null
    private var launchSession: WeakReference<Session>? = null
    private var owner: WeakReference<Lifecycle>? = null
    private var observer: LifecycleEventObserver? = null
    var cancelled: String? = null
        private set

    fun begin(scope: FileScope, choice: FileChoice): String {
        require(scope.permits(choice))
        val kind = when (choice) {
            FileChoice.Folder -> SftpPick.Folder
            FileChoice.FramePng -> SftpPick.FramePng
            is FileChoice.RdpOfferPng -> SftpPick.RdpOfferPng
            is FileChoice.Upload -> SftpPick.Documents
            is FileChoice.Download -> SftpPick.Destination
            is FileChoice.Identity -> SftpPick.Identity
        }
        cancelled = null
        return issue(scope,kind,choice,if (kind == SftpPick.Documents) MAX_BATCH_FILES else 1)
    }

    /** A relaunch or stale callback must not trigger a second picker for the same approval. */
    fun start(id: String, scope: FileScope, session: Session? = null): Boolean {
        val pending = current?.takeIf { it.id == id } ?: return false
        if (!pending.valid() || pending.workspace != scope) { clear(id); return false }
        if (launched || pending.result != null) return false
        launched = true
        if (pending.source is FileChoice.Upload || pending.source is FileChoice.Download)
            launchSession = session?.let(::WeakReference)
        return true
    }

    /** A split-screen picker may leave its original SSH lease live; never close a recovered lease. */
    fun retireLaunchingTransfer(id: String, scope: FileScope, candidate: Connection?) {
        val route = candidate ?: return
        val pending = current?.takeIf { it.id == id && it.workspace == scope && it.valid() } ?: return
        if (pending.result == null || !sameOwner(route)) return
        val original = launchSession?.get() ?: return
        launchSession = null
        if (route.session === original) route.close()
    }

    fun sameOwner(candidate: Connection?) = candidate != null && connection?.get() === candidate

    fun observe(lifecycle: Lifecycle, challenge: Challenge?, route: Connection? = null) {
        if (current == null || owner?.get() === lifecycle) return
        detach()
        if (route != null && connection == null) connection = WeakReference(route)
        val prompt = WeakReference(challenge)
        val next = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && prompt.get()?.current != true) stop()
        }
        owner = WeakReference(lifecycle)
        observer = next
        lifecycle.addObserver(next)
    }

    /** One ordinary background transition is expected for the picker. A relock revokes it. */
    internal fun stop() {
        val pending = current ?: return
        // One explicit browser handoff may park an unconsumed result, never a prepared review.
        if (!parked && pending.result != null && pending.valid() && pending.workspace.needsLogin(pending.source) &&
            pending.workspace.login == SshReauth.Tailscale && connection?.get()?.browserHandoff == true) {
            parked = true
            return
        }
        if (stopped || !launched || pending.result != null) clear(pending.id) else stopped = true
    }

    override fun receive(id: String?, kind: SftpPick, uris: List<Uri>) {
        val pending = current ?: return
        if (!launched || pending.id != id || pending.kind != kind || pending.result != null) return
        if (uris.isEmpty()) {
            cancelled = id
            clear(pending.id)
        } else if (uris.size > pending.limit || uris.distinct().size != uris.size ||
            (pending.source as? FileChoice.Identity)?.encryptedKey == uris.first()) clear(pending.id)
        else super.receive(id,kind,uris)
    }

    private fun detach() {
        observer?.let { owner?.get()?.removeObserver(it) }
        owner = null
        observer = null
    }

    override fun onReleased() {
        detach()
        launched = false
        stopped = false
        parked = false
        connection = null
        launchSession = null
    }
}
