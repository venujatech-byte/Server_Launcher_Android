package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.ViewTreeObserver
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpOutgoingImage
import dev.serverlauncher.data.readRdpOfferPng
import dev.serverlauncher.data.groupedFingerprint
import dev.serverlauncher.data.rdpFingerprint
import dev.serverlauncher.data.validRdpAccount
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.Session

internal object PickRdpOfferPng : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) =
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/png")
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)

    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.data?.takeIf {
        resultCode == Activity.RESULT_OK && intent.clipData == null && validGrantUri(it) &&
            !DocumentsContract.isTreeUri(it)
    }
}

private const val IMAGE_LEASE = 120_000L

/** RDP is fixed to NLA and SSH-loopback; this also freezes the exact form destination. */
internal data class RdpOfferPlan(val endpoint: String, val port: UShort, val user: String, val certificate: String) {
    fun pin() = rdpFingerprint(certificate.filter { it != ':' && it != '\n' })
    fun matches(port: UShort, user: String, pin: ByteArray) =
        this.port == port && this.user == user && certificate == groupedFingerprint(pin)
    override fun toString() = "RdpOfferPlan"
}

/** Adopted once by the viewer; the URI, provider and original file never enter ViewerRun. */
internal class RdpOfferSelection(
    private var session: Session?, val image: RdpOutgoingImage, val plan: RdpOfferPlan,
    private val issued: Long = SystemClock.elapsedRealtime(),
) : AutoCloseable {
    fun available(owner: Session) = session === owner && SystemClock.elapsedRealtime() - issued in 0L until IMAGE_LEASE
    fun remaining() = (issued + IMAGE_LEASE - SystemClock.elapsedRealtime()).coerceIn(0L, IMAGE_LEASE)
    override fun close() { session = null; image.close() }
}

private class PendingPng(val uri: Uri, val owner: Session, val plan: RdpOfferPlan,
    val issued: Long = SystemClock.elapsedRealtime())

internal class RdpOfferChoice(
    val image: RdpOfferSelection?, val busy: Boolean,
    val take: (RdpOfferSelection) -> RdpOfferSelection?, val show: @Composable () -> Unit,
)

@Composable
internal fun rememberRdpOfferPicker(a: Actions, endpoint: String, port: UShort): RdpOfferChoice? {
    val route = FileScope.current(a)
    if (Build.VERSION.SDK_INT < 28 || a.preview || a.covered || a.deviceWorkspace ||
        port.toInt() != 3389 || !route.permitsRdpOffer()) return null
    val context = LocalContext.current.applicationContext
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(a)
    val owner = a.verifiedSession
    return key(route, a.connection, endpoint, port, view, lifecycle) {
        var editing by remember { mutableStateOf(false) }
        var reviewed by remember { mutableStateOf<RdpOfferPlan?>(null) }
        var focused by remember { mutableStateOf(view.hasWindowFocus()) }
        var pending by remember { mutableStateOf<PendingPng?>(null) }
        var ready by remember { mutableStateOf<RdpOfferSelection?>(null) }
        var notice by remember { mutableIntStateOf(0) }
        fun forget() { editing = false; reviewed = null; pending = null; ready?.close(); ready = null }
        fun forgetContent() { if (editing || pending != null || ready != null) forget() }
        fun owns(session: Session) = !latest.covered && !latest.preview &&
            latest.connection === a.connection && FileScope.current(latest) == route &&
            latest.verifiedSession === session && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { forgetContent() }
        DisposableEffect(view, owner) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                focused = it
                if (!it) forgetContent()
            }
            tree.addOnWindowFocusChangeListener(listener)
            focused = view.hasWindowFocus()
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                forgetContent()
            }
        }
        val picker = rememberScopedPicker(a, route, ready != null || pending != null,
            { notice = R.string.rdp_offer_file_error }) { kind, uris ->
            // System picker may return immediately before the receiving window gets focus.
            if (kind is FileChoice.RdpOfferPng && kind.plan == reviewed && owner != null &&
                latest.verifiedSession === owner)
                pending = PendingPng(uris.single(), owner, kind.plan)
            else notice = R.string.rdp_offer_file_error
        }
        val request = pending
        LaunchedEffect(request, focused) {
            if (request == null || !focused || !owns(request.owner)) return@LaunchedEffect
            val decoded = context.readRdpOfferPng(request.uri)
            if (!isActive || pending !== request || reviewed != request.plan || !owns(request.owner)) {
                decoded?.close()
                return@LaunchedEffect
            }
            if (decoded != null && SystemClock.elapsedRealtime() - request.issued in 0L until IMAGE_LEASE)
                ready = RdpOfferSelection(request.owner, decoded, request.plan, request.issued)
            else {
                decoded?.close()
                notice = R.string.rdp_offer_file_error
            }
            pending = null
        }
        LaunchedEffect(ready, request) {
            val remaining = ready?.remaining() ?: request?.let {
                (it.issued + IMAGE_LEASE - SystemClock.elapsedRealtime()).coerceIn(0L, IMAGE_LEASE)
            } ?: return@LaunchedEffect
            delay(remaining)
            forget()
            notice = R.string.rdp_offer_expired
        }
        if (ready != null) SecureWindow()
        fun remove() { picker.cancel(); forget(); notice = 0 }
        RdpOfferChoice(ready, editing || picker.choosing || request != null,
            take = { image ->
                if (ready === image && owner != null && owns(owner) && image.available(owner) &&
                    image.plan == reviewed && image.plan.endpoint == endpoint && image.plan.port == port) {
                    ready = null
                    reviewed = null
                    image
                } else null
            }, show = {
                val bitmap = ready?.image?.preview
                when {
                    picker.cancelLogin != null -> {
                        Text(s(R.string.rdp_offer_reconnect), style = Body, color = Muted)
                        FrameReconnect(a)
                        TextButton(::remove) { Text(s(R.string.cancel_run)) }
                    }
                    bitmap != null -> {
                        Text(s(R.string.rdp_offer_selected, bitmap.width, bitmap.height), style = Body, color = Ink)
                        TextButton(::remove) { Text(s(R.string.rdp_offer_remove)) }
                    }
                    editing -> {
                        if (a.preferences.requiresLock) Text(s(R.string.rdp_offer_lock), style = Body, color = Muted)
                        RdpOfferPlanForm(endpoint, port, ::remove) { plan ->
                            if (owner != null && owns(owner) && editing && pending == null && ready == null) {
                                editing = false
                                reviewed = plan
                                picker(FileChoice.RdpOfferPng(plan))
                            }
                        }
                    }
                    picker.choosing || request != null -> {
                        Text(s(R.string.rdp_offer_preparing), style = Body, color = Muted)
                        TextButton(::remove) { Text(s(R.string.cancel_run)) }
                    }
                    owner != null -> {
                        TextButton({ if (owns(owner)) { notice = 0; editing = true } }) { Text(s(R.string.rdp_offer_prepare)) }
                    }
                }
                if (notice != 0) Text(s(notice), style = Body, color = Orange)
            })
    }
}

@Composable
private fun RdpOfferPlanForm(endpoint: String, port: UShort, cancel: () -> Unit, accept: (RdpOfferPlan) -> Unit) {
    var user by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    val account = user
    val entered = fingerprint
    val pin = remember(entered) { rdpFingerprint(entered) }
    Text(s(R.string.rdp_offer_plan), style = Body, color = Muted)
    Text(s(R.string.rdp_identity), style = Body, color = Muted)
    Rows {
        FieldRow(s(R.string.rdp_offer_account), user, onValue = { user = it.take(193) })
        FieldRow(s(R.string.rdp_sha256), fingerprint, last = true, onValue = { fingerprint = it.take(96) })
    }
    if (pin != null) Text(groupedFingerprint(pin), style = Mono, color = Ink)
    if (!validRdpAccount(account)) Text(s(R.string.rdp_account_hint), style = Body, color = Muted)
    BottomActions(s(R.string.rdp_offer_choose), {
        if (entered == fingerprint && account == user && pin != null && validRdpAccount(account))
            accept(RdpOfferPlan(endpoint, port, account, groupedFingerprint(pin)))
    }, s(R.string.cancel_run), cancel, enabled = pin != null && validRdpAccount(account))
}
