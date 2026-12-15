package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import java.lang.ref.WeakReference

internal enum class SftpPick { Documents, Destination, Folder, Identity, FramePng }
internal enum class IdentityFile { Key, Password, EncryptedKey, Passphrase }
internal sealed interface FileChoice {
    data class Upload(val folder: String) : FileChoice
    data class Download(val file: ReviewedFile) : FileChoice
    data object Folder : FileChoice
    data object FramePng : FileChoice
    class Identity(val method: IdentityFile, val encryptedKey: Uri? = null) : FileChoice
}

/** Bind a result to the selected route and authentication policy, never an SSH session or password. */
internal data class FileScope(
    val workspace: String, val id: String?, val address: String?, val port: UShort?,
    val user: String?, val pin: String?, val strict: Boolean?, val passwordAuth: Boolean?, val unlock: Boolean?,
    val accountFingerprint: String?, val hasPassword: Boolean,
) {
    fun permits(choice: FileChoice): Boolean {
        if (choice == FileChoice.Folder) return true
        if (workspace.isBlank() || id != workspace || strict != true || address == null ||
            port == null || port == 0.toUShort() || user.isNullOrBlank() || unlock == null || passwordAuth == null) return false
        // First-time local enrollment needs a saved account, not an existing key, pin or session.
        if (choice is FileChoice.Identity) {
            val needsKey = choice.method == IdentityFile.Passphrase
            return validRemoteAddress(address) && passwordAuth == (choice.method == IdentityFile.Password) &&
                (if (passwordAuth) !hasPassword else accountFingerprint == null) &&
                (if (needsKey) choice.encryptedKey?.let(::validGrantUri) == true else choice.encryptedKey == null)
        }
        return hasVerifiedRoute(strict,address,pin) && if (passwordAuth) hasPassword else !accountFingerprint.isNullOrBlank()
    }

    override fun toString() = "FileScope"

    companion object {
        fun current(a: Actions): FileScope {
            val host = a.connection?.host
            val c = host?.config
            return FileScope(a.workspace,c?.id,c?.address,c?.port,c?.user,host?.info?.fingerprint,
                c?.strict,c?.passwordAuth,c?.unlock,host?.identity?.fingerprint,host?.identity?.hasPassword == true)
        }
    }
}

/** Activity-owned only while the system picker is out. Never retain an Activity or navigation graph. */
internal class SftpHandoff : PickerHandoff<FileScope,SftpPick,FileChoice>() {
    private var launched = false
    private var stopped = false
    private var owner: WeakReference<Lifecycle>? = null
    private var observer: LifecycleEventObserver? = null
    var cancelled: String? = null
        private set

    fun begin(scope: FileScope, choice: FileChoice): String {
        require(scope.permits(choice))
        val kind = when (choice) {
            FileChoice.Folder -> SftpPick.Folder
            FileChoice.FramePng -> SftpPick.FramePng
            is FileChoice.Upload -> SftpPick.Documents
            is FileChoice.Download -> SftpPick.Destination
            is FileChoice.Identity -> SftpPick.Identity
        }
        cancelled = null
        return issue(scope,kind,choice,if (kind == SftpPick.Documents) MAX_BATCH_FILES else 1)
    }

    /** A relaunch or stale callback must not trigger a second picker for the same approval. */
    fun start(id: String, scope: FileScope): Boolean {
        val pending = current?.takeIf { it.id == id } ?: return false
        if (!pending.valid() || pending.workspace != scope) { clear(id); return false }
        if (launched || pending.result != null) return false
        launched = true
        return true
    }

    fun observe(lifecycle: Lifecycle, challenge: Challenge?) {
        if (current == null || owner?.get() === lifecycle) return
        detach()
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
    }
}
