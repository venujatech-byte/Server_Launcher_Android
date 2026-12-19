package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.validFrameSize
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

internal class VncStartSpec private constructor(
    val display: UByte, val width: UShort, val height: UShort, val depth: UByte,
) {
    val port get() = 5900 + display.toInt()

    companion object {
        fun parse(display: String, width: String, height: String, depth: Int): VncStartSpec? {
            fun number(value: String, digits: Int) =
                value.takeIf { it.length in 1..digits && it.all { c -> c in '0'..'9' } }?.toInt()
            val d = number(display,2) ?: return null
            val w = number(width,4) ?: return null
            val h = number(height,4) ?: return null
            if (d !in 1..99 || w < 320 || h < 240 || !validFrameSize(w,h) ||
                depth != 16 && depth != 24 && depth != 32) return null
            return VncStartSpec(d.toUByte(),w.toUShort(),h.toUShort(),depth.toUByte())
        }
    }
}

private class VncStartOutcome(val output: ExecutionOutput, val receipt: VncStartReceipt)

private data class ReviewedVncStart(val spec: VncStartSpec, val request: WorkRequest)

private val presets = listOf("1024" to "768","1280" to "720","1920" to "1080")
private val depths = listOf(16,24,32)
private const val startObservation = "Preflight passed; requesting a new loopback TigerVNC session.\n" +
    "Owned IPv4 loopback TigerVNC listener observed. Desktop login was not tested.\n"

private fun ExecutionOutput.confirmedVncStart() =
    outcome == ActivityResultCode.Success && stdout == startObservation

@Composable
internal fun DesktopVncStart(a: Actions, port: UShort, ticket: Long, back: () -> Unit,
                             completed: (VncStartReceipt) -> Unit) {
    val owner = a.connection ?: return
    val config = owner.host.config?.copy() ?: return
    val pin = owner.host.info?.fingerprint
    val session = a.verifiedSession
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stage by lifecycle.currentStateAsState()
    val current by rememberUpdatedState(a)
    fun owns(latest: Actions) = session != null && !latest.preview && !latest.covered && !latest.deviceWorkspace &&
        latest.workspace == config.id && latest.connection === owner && owner.host.config == config &&
        owner.host.info?.fingerprint == pin && hasVerifiedRoute(config.strict,config.address,pin) &&
        latest.verifiedSession === session && VaultLease.current(ticket)
    fun foreground(latest: Actions) = owns(latest) && lifecycle.currentState == Lifecycle.State.RESUMED &&
        window.isWindowFocused && view.hasWindowFocus()
    key(owner,config,pin,session,ticket,port) {
        var display by remember { mutableStateOf((port.toInt() - 5900).coerceIn(1,99).toString()) }
        var preset by remember { mutableIntStateOf(1) }
        var width by remember { mutableStateOf(presets[1].first) }
        var height by remember { mutableStateOf(presets[1].second) }
        var depth by remember { mutableIntStateOf(1) }
        var request by remember { mutableStateOf<ReviewedVncStart?>(null) }
        var output by remember { mutableStateOf<VncStartOutcome?>(null) }
        val account = accountEndpoint(config.address,config.port.toInt(),config.user)
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { if (output != null) { output = null; back() } }
        val result = output
        val review = request
        when {
            result != null -> {
                var offer by remember(result) { mutableStateOf(true) }
                val focused = reviewWindowFocus(result) { offer = false }
                LaunchedEffect(a.covered) { if (a.covered) offer = false }
                DisposableEffect(result) { onDispose { offer = false } }
                val startedPort = result.receipt.verifiedViewerPort
                fun canOpen() = output === result && offer && foreground(current) && focused()
                fun leaveResult() {
                    offer = false
                    output = null
                    back()
                }
                fun openStarted() {
                    val port = startedPort ?: return
                    val open = current.openDesktopTarget ?: return
                    if (!canOpen()) return
                    val route = DesktopServiceTarget(ViewerProtocol.VNC,port).route(current.workspace)
                    leaveResult()
                    // This opens the existing review screen, not a connection or a saved profile.
                    open(false,route)
                }
                ExecutionResultWithActions(account,result.output,::leaveResult) {
                    if (startedPort != null && offer && a.openDesktopTarget != null) {
                        BottomActions(s(R.string.manager_vnc_open_started,startedPort.toInt() - 5900),
                            ::openStarted,icon = R.drawable.ic_monitor,enabled = canOpen())
                    }
                }
            }
            review != null -> {
                WorkReview(a,account,review.request) { returned ->
                    request = null
                    if (returned != null && owns(current)) {
                        val receipt = VncStartReceipt(review.spec.port,returned.confirmedVncStart())
                        output = VncStartOutcome(returned,receipt)
                        completed(receipt)
                    }
                }
            }
            else -> {
                BackHandler(onBack = back)
                val spec = VncStartSpec.parse(display,width,height,depths[depth])
                val ready = spec != null && config.user != "root" && stage == Lifecycle.State.RESUMED && foreground(a)
                val unconfirmed = s(R.string.manager_vnc_start_unconfirmed)
                fun prepare() {
                    val selected = VncStartSpec.parse(display,width,height,depths[depth]) ?: return
                    if (request != null || config.user == "root" || !foreground(current)) return
                    val next = remoteRequest(current,ActivityKind.Service,R.string.manager_vnc_start_review) {
                        it.prepareVncStart(selected.display,selected.width,selected.height,selected.depth)
                    }
                    val checked = WorkRequest(next.workspace,next.kind,next.notice,
                        { latest -> foreground(latest) && next.matches(latest) }) {
                        next.prepare()?.let { prepared ->
                            PreparedWork(prepared.preview,prepared.release,prepared.progress) {
                                val result = prepared.execute()
                                if (result.exitCode == 0L && result.issue == null && !result.confirmedVncStart())
                                    ExecutionOutput(exitCode = result.exitCode,truncated = result.truncated,issue = unconfirmed)
                                else result
                            }
                        }
                    }
                    request = ReviewedVncStart(selected,checked)
                }
                ScreenScaffold(s(R.string.manager_vnc_start_title),account,back,actions = {
                    BottomActions(s(R.string.manager_vnc_review_start),::prepare,s(R.string.cancel_run),back,
                        icon = R.drawable.ic_check,enabled = ready)
                }) {
                    if (pin != null) Text(pin,style = Mono,color = Muted)
                    Spacer(Modifier.height(10.dp))
                    WorkspaceNotice(s(R.string.manager_vnc_start_requirements),s(R.string.manager_vnc_start_limits))
                    Spacer(Modifier.height(10.dp))
                    Rows {
                        FieldRow(s(R.string.manager_vnc_display),display,last = true,onValue = { value ->
                            if (value.length <= 2 && value.all { it in '0'..'9' }) display = value
                        })
                    }
                    if (spec != null) Text(s(R.string.manager_vnc_start_endpoint,spec.port),style = Body,color = Blue)
                    SectionHeader(s(R.string.manager_vnc_resolution))
                    SegmentedTabs(presets.map { it.first + "×" + it.second } + s(R.string.rdp_custom_size),preset) { next ->
                        preset = next
                        if (next < presets.size) {
                            width = presets[next].first
                            height = presets[next].second
                        }
                    }
                    if (preset == presets.size) Rows {
                        FieldRow(s(R.string.rdp_custom_width),width,onValue = { value ->
                            if (value.length <= 4 && value.all { it in '0'..'9' }) width = value
                        })
                        FieldRow(s(R.string.rdp_custom_height),height,last = true,onValue = { value ->
                            if (value.length <= 4 && value.all { it in '0'..'9' }) height = value
                        })
                    }
                    SectionHeader(s(R.string.manager_vnc_depth))
                    SegmentedTabs(depths.map { s(R.string.manager_vnc_depth_value,it) },depth) { depth = it }
                    if (spec == null) Text(s(R.string.manager_vnc_start_bounds),style = Body,color = Orange)
                    Spacer(Modifier.height(10.dp))
                    InfoBanner(Tone.Good,s(R.string.manager_vnc_localhost),s(R.string.manager_private_hint))
                }
            }
        }
    }
}
