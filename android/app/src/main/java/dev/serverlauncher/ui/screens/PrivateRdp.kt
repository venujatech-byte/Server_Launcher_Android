package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.RdpImageMode

@Composable
internal fun RdpPanel(
    run: ViewerRun, account: String, record: (ActivityResultCode) -> Unit,
    sshPin: String = "", dismiss: () -> Unit,
) {
    var security by remember(run) { mutableStateOf(if (run.hasImageOffer) RdpSecurity.NLA else run.defaults.security) }
    val mode = security
    val nla = mode == RdpSecurity.NLA
    val title = s(if (nla) R.string.rdp_nla_title else R.string.rdp_xrdp_title)
    ViewerPanel(run,title,s(R.string.rdp_display),account,record,dismiss,sshPin) {
        // A previous profile, an SSH key, or an external client cannot approve this certificate.
        var certificate by remember { mutableStateOf(run.imagePlan?.pin()) }
        val approved = certificate
        fun abandon() { run.close(); dismiss() }
        fun changePin() { if (run.document != null || run.hasImageOffer) abandon() else certificate = null }
        ExpireRdpSelection(run,::abandon)
        val login = run.pendingFileLogin
        if (login != null) {
            RdpFileLaunch(run,login,"$account\n$sshPin",approved,mode,::abandon,record)
        } else key(mode,approved) {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s(R.string.vnc_path,account,3389),style = Mono,color = Ink)
                if (run.hasImageOffer) Text(s(R.string.rdp_offer_login),style = Body,color = Orange)
                else SegmentedTabs(listOf(s(R.string.rdp_nla_label),s(R.string.rdp_xrdp_label)),if (nla) 0 else 1) {
                    val selected = if (it == 0) RdpSecurity.NLA else RdpSecurity.XRDP_TLS
                    if (selected != security) {
                        if (approved != null && run.document != null) abandon()
                        else { certificate = null; security = selected }
                    }
                }
                Text(s(if (nla) R.string.rdp_nla else R.string.rdp_xrdp),style = Body,color = if (nla) Muted else Orange)
                if (approved == null) CertificateReview { if (mode == security) certificate = it }
                else RdpLogin(run,approved,mode,::changePin,record) {
                    certificate === approved && mode == security
                }
            }
        }
    }
}

@Composable
private fun CertificateReview(approve: (ByteArray) -> Unit) {
    var text by remember { mutableStateOf("") }
    val entered = text
    val pin = remember(entered) { rdpFingerprint(entered) }
    Text(s(R.string.rdp_identity),style = Body,color = Muted)
    Rows {
        FieldRow(s(R.string.rdp_sha256),text,last = true,onValue = { text = it.take(96) })
    }
    if (pin != null) Text(groupedFingerprint(pin),style = Mono,color = Ink)
    else Text(s(R.string.rdp_format),style = Body,color = if (text.isEmpty()) Muted else Orange)
    BottomActions(s(R.string.rdp_confirm_pin),{
        if (pin != null && entered == text) approve(pin)
    }, enabled = pin != null)
}

@Composable
private fun RdpLogin(
    run: ViewerRun, pin: ByteArray, security: RdpSecurity, change: () -> Unit,
    record: (ActivityResultCode) -> Unit, stillApproved: () -> Boolean,
) {
    val user = remember { TextFieldState(run.defaults.account.orEmpty()) }
    val secret = remember { TextFieldState() }
    var size by remember { mutableStateOf(run.defaults.size) }
    var custom by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf("") }
    var height by remember { mutableStateOf("") }
    var control by remember { mutableStateOf(false) }
    var images by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var audio by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    DisposableEffect(user,secret) {
        onDispose { user.forgetSecret(); secret.forgetSecret() }
    }
    val planned = run.imagePlan
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val valid = validRdpAccount(planned?.user ?: user.text)
    val labels = remember { RdpSize.entries.map { it.width.toString() + "×" + it.height } }
    Text(groupedFingerprint(pin),style = Mono,color = Muted)
    TextButton(change) { Text(s(if (planned == null) R.string.rdp_change_pin else R.string.rdp_offer_change_pin)) }
    Text(s(R.string.rdp_single_use),style = Body,color = Muted)
    Rows {
        if (planned == null) VaultPasswordField(s(R.string.rdp_principal),user,true)
        else FieldRow(s(R.string.rdp_offer_account),planned.user)
        VaultPasswordField(s(R.string.rdp_password),secret,true)
        ViewerInput(control) {
            control = it
            if (!it) { sharing = false; images = false }
        }
        if (control && !run.hasImageOffer) {
            ClipboardOptIn(sharing) { sharing = it }
            if (run.destination == null && run.document == null) {
                ToggleRow(R.drawable.ic_monitor,s(R.string.rdp_image_opt_in),s(R.string.rdp_image_scope),images) { images = it }
            }
        }
        ToggleRow(R.drawable.ic_smartphone, s(R.string.rdp_audio), s(R.string.rdp_audio_hint), audio) { audio = it }
    }
    Text(s(R.string.rdp_account_hint),style = Body,color = if (!valid && user.text.isNotEmpty()) Orange else Muted)
    if (invalid) Text(s(R.string.rdp_secret_invalid),style = Body,color = Red)
    SectionHeader(s(R.string.rdp_size))
    val options = if (run.allowsCustomSize) labels + s(R.string.rdp_custom_size) else labels
    SegmentedTabs(options,if (custom) labels.size else size.ordinal) { choice ->
        if (choice < labels.size) {
            size = RdpSize.entries[choice]
            custom = false
        } else if (run.allowsCustomSize && !custom) {
            width = size.width.toString()
            height = size.height.toString()
            custom = true
        }
    }
    fun requestedSize() = if (custom && run.allowsCustomSize) RdpCustomSize.parse(width,height) else null
    val sizeValid = !custom || requestedSize() != null
    if (custom) {
        Rows {
            FieldRow(s(R.string.rdp_custom_width),width,onValue = { value ->
                if (value.length <= 4 && value.all { it in '0'..'9' }) width = value
            })
            FieldRow(s(R.string.rdp_custom_height),height,last = true,onValue = { value ->
                if (value.length <= 4 && value.all { it in '0'..'9' }) height = value
            })
        }
        Text(s(R.string.rdp_custom_size_hint),style = Body,color = if (sizeValid) Muted else Orange)
    }
    val button = when {
        run.document != null -> R.string.rdp_review_file
        control -> R.string.vnc_start_control
        else -> R.string.vnc_start_view
    }
    BottomActions(s(button),{
        val fixedSize = requestedSize()
        if (stillApproved() && validRdpAccount(planned?.user ?: user.text) && !run.started &&
            (!custom || fixedSize != null) &&
            (planned == null && !custom || view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED)) {
            val principal = planned?.user ?: user.text.toString()
            val bytes = rdpPasswordBytes(secret.text)
            secret.forgetSecret()
            invalid = bytes == null
            if (bytes != null) {
                user.forgetSecret()
                val imageMode = when {
                    run.hasImageOffer -> RdpImageMode.OFFER
                    images -> RdpImageMode.PREVIEW
                    else -> RdpImageMode.OFF
                }
                run.startRdp(pin,principal,bytes,size,control,security,sharing,audio,imageMode,customSize = fixedSize)
                if (run.started) record(ActivityResultCode.Started)
            }
        }
    },enabled = valid && secret.text.isNotEmpty() && sizeValid)
}
