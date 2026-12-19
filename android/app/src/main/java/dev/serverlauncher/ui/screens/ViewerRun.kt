package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.runtime.*
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.RdpImageMode
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.DesktopViewer

internal fun privatePort(protocol: ViewerProtocol, saved: String, address: String, port: String): UShort? {
    if (!validRemoteAddress(saved) || address != saved && address != "127.0.0.1" ||
        port.length != 4 || port.any { it !in '0'..'9' }) return null
    val number = port.toInt()
    return when (protocol) {
        ViewerProtocol.VNC -> number.takeIf { it in 5900..5999 }
        ViewerProtocol.RDP -> number.takeIf { it == 3389 }
    }?.toUShort()
}

internal fun vncPasswordAllowed(value: CharSequence) =
    value.length in 1..8 && value.all { it in ' '..'~' }

/** A single foreground review. Never retry login, reconnect or queue input behind a slow send. */
internal class ViewerRun(
    private val scope: CoroutineScope, val ssh: Session, val port: UShort,
    val destination: AndroidDocument? = null,
    val document: RdpDocument? = null,
    private val selectedImage: RdpOfferSelection? = null,
    val defaults: ViewerEditorDefaults = ViewerEditorDefaults(),
    private val current: () -> Boolean,
) {
    var pendingFileLogin by mutableStateOf<RdpAttempt?>(null)
        private set
    var started by mutableStateOf(false)
        private set
    var interactive by mutableStateOf(false)
        private set
    var clipboardApproved by mutableStateOf(false)
        private set
    private var imageMode by mutableStateOf(RdpImageMode.OFF)
    val imagePreviewApproved get() = imageMode == RdpImageMode.PREVIEW
    val imagePlan get() = selectedImage?.plan
    val hasImageOffer get() = imagePlan != null
    var sound by mutableStateOf<ViewerSound?>(null)
        private set
    var typingAvailable by mutableStateOf(false)
        private set
    var inputBusy by mutableStateOf(false)
        private set
    var failure by mutableIntStateOf(0)
        private set
    var frame by mutableStateOf<ViewerFrame?>(null)
        private set

    private var closed = false
    @Volatile private var viewer: DesktopViewer? = null
    private var attached: ViewerClipboard? = null
    private var imagePreview: ViewerImagePreview? = null
    private var outgoing: ViewerImageOffer? = null
    private var reader: Job? = null
    private var input: Job? = null
    private var openingSecret: ByteArray? = null
    private var openingFile: ByteArray? = null

    fun viewerAlive() = try { viewer?.connected() == true } catch (_: IllegalStateException) { false }
    fun owns(display: ViewerFrame) = !closed && frame === display && display.revision != 0 &&
        current() && viewerAlive()

    fun clipboard(display: ViewerFrame, focused: () -> Boolean): ViewerClipboard? {
        val device = viewer ?: return null
        if (attached != null || !clipboardApproved || !interactive || frame !== display) return null
        return ViewerClipboard(scope,device,port.toInt() != 3389) {
            focused() && owns(display)
        }.also { attached = it }
    }

    fun detach(clip: ViewerClipboard?) {
        if (clip == null || attached !== clip) return
        attached = null
        val interrupted = clip.busy
        clip.close()
        // A cancelled native operation has an ambiguous outcome. Do not rearm on that session.
        if (interrupted && !closed) { failure = R.string.vnc_offline; close() }
    }

    fun images(display: ViewerFrame, focused: () -> Boolean): ViewerImagePreview? {
        val device = viewer ?: return null
        if (imagePreview != null || !imagePreviewApproved || !interactive || frame !== display) return null
        return ViewerImagePreview(scope,device) { focused() && owns(display) }.also { imagePreview = it }
    }

    fun detachImages(images: ViewerImagePreview?) {
        if (images == null || imagePreview !== images) return
        imagePreview = null
        val interrupted = images.busy
        images.close()
        if (interrupted && !closed) { failure = R.string.vnc_offline; close() }
    }

    fun offerImage(display: ViewerFrame, focused: () -> Boolean): ViewerImageOffer? {
        val device = viewer ?: return null
        val selected = selectedImage ?: return null
        if (outgoing != null || imageMode != RdpImageMode.OFFER || frame !== display) return null
        return ViewerImageOffer(scope,device,ssh,selected) {
            focused() && owns(display)
        }.also { outgoing = it }
    }

    fun detachOffer(offer: ViewerImageOffer?) {
        if (offer == null || outgoing !== offer) return
        outgoing = null
        val interrupted = offer.busy
        offer.close()
        if (interrupted && !closed) { failure = R.string.vnc_offline; close() }
    }

    fun imageRemaining() = selectedImage?.remaining()

    fun expireOffer() {
        val offer = outgoing
        if (offer?.busy == true) {
            failure = R.string.rdp_offer_expired
            close()
        } else {
            offer?.expire()
            selectedImage?.close()
        }
    }

    fun startVnc(password: ByteArray, control: Boolean, clipboard: Boolean = false) {
        if (document != null || hasImageOffer || port.toInt() !in 5900..5999 ||
            password.size !in 1..8 || password.any { it.toInt() !in 32..126 }) {
            password.fill(0)
            return
        }
        start(password,control,ViewerProtocol.VNC,clipboard) { ssh.openVnc(port,password,control,clipboard) }
    }

    val allowsCustomSize: Boolean get() = document == null && destination == null && !hasImageOffer

    fun startRdp(pin: ByteArray, user: String, password: ByteArray, size: RdpSize, control: Boolean,
                 security: RdpSecurity, clipboard: Boolean = false, audio: Boolean = false,
                 imageMode: RdpImageMode = RdpImageMode.OFF, customSize: RdpCustomSize? = null) {
        val preview = imageMode == RdpImageMode.PREVIEW
        val offer = imageMode == RdpImageMode.OFFER
        if (closed || started || pendingFileLogin != null || !scope.isActive ||
            port.toInt() != 3389 || pin.size != 32 || pin.all { it == 0.toByte() } ||
            !validRdpAccount(user) || password.size !in 1..512 || (clipboard || preview) && !control ||
            customSize != null && !allowsCustomSize ||
            preview && (destination != null || document != null) || offer != hasImageOffer ||
            offer && (security != RdpSecurity.NLA || clipboard || destination != null || document != null ||
                selectedImage?.available(ssh) != true || imagePlan?.matches(port,user,pin) != true)) {
            password.fill(0)
            return
        }
        val login = RdpAttempt(pin,user,password,size,control,security,clipboard,audio,imageMode)
        if (document == null) openRdp(login,null,customSize)
        else if (current() && document.available(ssh,SystemClock.elapsedRealtime())) pendingFileLogin = login
        else {
            password.fill(0)
            failure = R.string.rdp_file_expired
            close()
        }
    }

    fun canShare(login: RdpAttempt) = !started && !closed && scope.isActive &&
        pendingFileLogin === login && document != null && current()

    // The approval can never substitute another document or continue without the selected bytes.
    fun confirmFile(login: RdpAttempt): Boolean {
        if (!canShare(login)) return false
        val file = document?.take(ssh,SystemClock.elapsedRealtime()) ?: return false
        pendingFileLogin = null
        openRdp(login,file)
        return started
    }

    private fun openRdp(login: RdpAttempt, file: ByteArray?, custom: RdpCustomSize? = null) = with(login) {
        start(password,login.input,ViewerProtocol.RDP,clipboard,audio,file,images) {
            ssh.openRdp(pin,user,password,custom?.width ?: size.width,custom?.height ?: size.height,
                login.input,security,clipboard,audio,file,images)
        }
    }

    private fun start(password: ByteArray, control: Boolean, protocol: ViewerProtocol,
                      clipboard: Boolean, audio: Boolean = false, file: ByteArray? = null,
                      images: RdpImageMode = RdpImageMode.OFF, open: suspend () -> DesktopViewer) {
        if (closed || started || !scope.isActive || (clipboard || images == RdpImageMode.PREVIEW) && !control) {
            password.fill(0)
            file?.fill(0)
            return
        }
        openingSecret = password
        openingFile = file
        if (!current()) {
            failure = R.string.vnc_offline
            close()
            return
        }
        started = true
        interactive = control
        clipboardApproved = clipboard
        imageMode = images
        if (audio) sound = ViewerSound(scope)
        reader = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val device = try { open() } finally { clearOpening() }
                viewer = device
                ensureActive()
                if (closed || !current() || !device.connected()) throw RemoteException.Offline()
                sound?.attach(device)
                typingAvailable = control && device.typingAvailable()
                val display = ViewerFrame(device.width().toInt(),device.height().toInt(),
                    copyAllowed = protocol == ViewerProtocol.VNC)
                frame = display
                receive(device,display)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val rdp = protocol == ViewerProtocol.RDP
                if (!closed) failure = when (e) {
                    is RemoteException.Permission -> if (rdp) R.string.rdp_rejected else R.string.vnc_rejected
                    is RemoteException.Trust -> if (rdp) R.string.rdp_untrusted else R.string.vnc_auth_required
                    is RemoteException.RdpNegotiation -> if (rdp) R.string.rdp_negotiation else R.string.vnc_unsupported
                    is RemoteException.Offline -> R.string.vnc_offline
                    is RemoteException.DriveUnavailable -> R.string.rdp_drive_unavailable
                    else -> if (rdp) R.string.rdp_failed else R.string.vnc_unsupported
                }
            } finally { release() }
        }
    }

    private suspend fun receive(device: DesktopViewer, display: ViewerFrame) = withContext(Dispatchers.Default) {
        while (isActive) {
            val start = SystemClock.elapsedRealtime()
            val rects = device.nextFrame()
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (closed || !current() || frame !== display) throw RemoteException.Offline()
                    if (rects.isNotEmpty()) display.paint(rects)
                }
            } finally {
                for (rect in rects) rect.bgra.fill(0)
            }
            // Blocked reads already consumed part or all of this 25 Hz budget.
            delay((if (rects.isEmpty()) 100L else 40L) - (SystemClock.elapsedRealtime() - start))
        }
    }

    fun click(x: UShort, y: UShort, button: UByte) = send { this.click(x,y,button) } != null

    fun movePointer(display: ViewerFrame, point: ViewerPointerPoint): Boolean {
        if (frame !== display || point.x.toInt() >= display.width || point.y.toInt() >= display.height) return false
        return send { this.movePointer(point.x,point.y) } != null
    }
    fun key(symbol: UInt) { send { press(symbol) } }

    fun switchWindows(display: ViewerFrame) {
        if (frame === display) send { this.switchWindows() }
    }

    fun sendTerminalShortcut(display: ViewerFrame) {
        if (frame === display) send { this.sendTerminalShortcut() }
    }

    fun pasteRemoteClipboard(display: ViewerFrame, clip: ViewerClipboard, receipt: ViewerPasteReceipt) {
        if (frame === display && attached === clip && clipboardApproved && !inputBusy && owns(display) &&
            clip.claimPaste(receipt)) send { this.pasteRemoteClipboard() }
    }

    fun scroll(display: ViewerFrame, x: UShort, y: UShort, up: Boolean): Job? {
        if (frame !== display || x.toInt() >= display.width || y.toInt() >= display.height) return null
        return send { this.click(x,y,if (up) 4u else 5u) }
    }

    fun text(value: CharSequence) {
        if (!typingAvailable || !validViewerText(value)) return
        val bytes = value.toString().encodeToByteArray()
        send(bytes) { typeText(bytes) }
    }

    private fun send(bytes: ByteArray? = null, event: suspend DesktopViewer.() -> Unit): Job? {
        val device = viewer
        val display = frame
        if (device == null || display == null || !interactive || inputBusy || !scope.isActive || !owns(display)) {
            bytes?.fill(0)
            return null
        }
        // Claim synchronously; there is no queue behind a slow keystroke or text send.
        inputBusy = true
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                device.event()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (!closed) { failure = R.string.vnc_offline; close() }
            } finally {
                bytes?.fill(0)
                inputBusy = false
            }
        }.also { input = it }
    }

    fun close() {
        closed = true
        reader?.cancel()
        release()
    }

    private fun clearOpening() {
        openingSecret?.fill(0)
        openingSecret = null
        openingFile?.fill(0)
        openingFile = null
    }

    private fun release() {
        pendingFileLogin?.password?.fill(0)
        pendingFileLogin = null
        document?.close()
        clearOpening()
        val device = viewer
        viewer = null
        sound?.stop(RdpAudioStop.Inactive)
        sound = null
        attached?.close()
        attached = null
        imagePreview?.close()
        imagePreview = null
        typingAvailable = false
        clipboardApproved = false
        imageMode = RdpImageMode.OFF
        outgoing?.close()
        outgoing = null
        selectedImage?.close()
        input?.cancel()
        frame?.clear()
        frame = null
        if (device != null) try { device.disconnect() } finally { device.close() }
    }
}
