package dev.serverlauncher.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpOutgoingBgra
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DesktopViewer
import uniffi.server_launcher_core.Session

/** The checked UI uses the very same immutable account, certificate and selected pixels as the offer. */
internal class ViewerImageOffer(
    private val scope: CoroutineScope, private val peer: DesktopViewer, private val ssh: Session,
    private val selected: RdpOfferSelection,
    private val current: () -> Boolean,
) {
    var reviewing by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableIntStateOf(0)
        private set
    var responseBytes by mutableIntStateOf(0)
        private set
    val user get() = selected.plan.user
    val certificate get() = selected.plan.certificate
    val preview get() = selected.image.preview
    val canReview get() = !used && !closed && preview != null
    private var used = false
    private var closed = false
    private var task: Job? = null
    private var observation: Job? = null
    private var sending: RdpOutgoingBgra? = null

    private fun eligible() = !closed && scope.isActive && current() && selected.available(ssh)
    private fun available() = eligible() &&
        try { peer.imageOfferAvailable() } catch (_: IllegalStateException) { false }

    fun review() {
        if (!canReview || reviewing) return
        if (!eligible()) return discard(R.string.rdp_offer_expired)
        if (!available()) return discard(R.string.rdp_offer_not_ready)
        reviewing = true
        notice = 0
    }

    fun confirm() {
        if (!reviewing || !canReview) return
        if (!available()) return discard(R.string.rdp_offer_not_ready)
        reviewing = false // Do not render the bitmap when the one-use encoder consumes it.
        used = true
        busy = true
        notice = R.string.rdp_offer_sending
        task = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val packet = selected.image.takeOffer()
                try {
                    if (!isActive || !eligible()) return@launch
                    if (packet == null) notice = R.string.rdp_offer_failed
                    else if (!available()) notice = R.string.rdp_offer_not_ready
                    else {
                        sending = packet
                        val accepted = try {
                            peer.offerClipboardImage(packet.width.toUShort(), packet.height.toUShort(), packet.bytes)
                        } catch (_: OutOfMemoryError) {
                            // UniFFI can allocate when crossing the JNI boundary. Never reoffer.
                            if (isActive && eligible()) notice = R.string.rdp_offer_failed
                            return@launch
                        }
                        if (isActive && eligible()) {
                            notice = if (accepted) R.string.rdp_offer_ack else R.string.rdp_offer_refused
                            if (accepted) observeResponse()
                        }
                    }
                } finally { packet?.close(); sending = null }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isActive && eligible()) notice = R.string.rdp_offer_failed }
            finally { selected.close(); busy = false }
        }
    }

    private fun observeResponse() {
        observation = scope.launch {
            withTimeoutOrNull(30_000L) {
                // A read-only native receipt contains a byte count, never image/clipboard data.
                while (isActive && !closed && current()) {
                    val bytes = try { peer.clipboardImageResponseWrittenBytes() }
                        catch (_: IllegalStateException) { return@withTimeoutOrNull }
                    if (bytes != null) {
                        if (bytes in 44u..1_048_568u && bytes % 4u == 0u && current() && !closed) {
                            responseBytes = bytes.toInt()
                        }
                        return@withTimeoutOrNull
                    }
                    delay(250L)
                }
            }
        }
    }

    fun discard(message: Int = 0) {
        observation?.cancel()
        observation = null
        responseBytes = 0
        reviewing = false
        used = true
        selected.close()
        notice = message
    }

    fun expire() { if (!used || notice == R.string.rdp_offer_sending) discard(R.string.rdp_offer_expired) }

    fun close() {
        if (closed) return
        closed = true
        discard()
        sending?.close()
        sending = null
        task?.cancel()
    }
}

@Composable
internal fun rememberViewerImageOffer(run: ViewerRun, frame: ViewerFrame): ViewerImageOffer? {
    if (!run.hasImageOffer) return null
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var offer by remember(run, frame, view, lifecycle) { mutableStateOf<ViewerImageOffer?>(null) }
    DisposableEffect(run, frame, view, lifecycle) {
        val owned = run.offerImage(frame) { view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED }
        offer = owned
        onDispose { run.detachOffer(owned) }
    }
    return offer
}

@Composable
internal fun ViewerImageOfferReview(offer: ViewerImageOffer, account: String, sshPin: String, port: UShort) {
    val bitmap = offer.preview ?: return
    val (approve, dismiss) = reviewActions(offer, true, { offer.discard() }, offer::confirm)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.rdp_offer_target, account, sshPin, port.toInt(), offer.user, offer.certificate),
            style = Mono, color = Ink)
        Text(s(R.string.rdp_offer_selected, bitmap.width, bitmap.height), style = Section, color = Ink)
        Image(remember(bitmap) { bitmap.asImageBitmap() }, s(R.string.rdp_offer_preview),
            Modifier.fillMaxWidth().heightIn(max = 280.dp))
        Text(s(R.string.rdp_offer_warning), style = Body, color = Orange)
        BottomActions(s(R.string.rdp_offer_button), approve, s(R.string.cancel_run), dismiss)
    }
}

@Composable
internal fun ViewerImageOfferControls(offer: ViewerImageOffer) {
    if (offer.canReview) TextButton(offer::review) { Text(s(R.string.rdp_offer_review)) }
    if (offer.responseBytes > 0) {
        Text(s(R.string.rdp_offer_response_written,offer.responseBytes), style = Body, color = Ink)
    } else if (offer.notice != 0) Text(s(offer.notice), style = Body, color = Muted)
}
