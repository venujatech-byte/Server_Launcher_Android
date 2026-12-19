package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LocalManagedSshPending
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DesktopServiceKind
import uniffi.server_launcher_core.DesktopServiceStatus
import uniffi.server_launcher_core.XrdpControl

private enum class ManagerTab(val label: Int) {
    Status(R.string.manager_status), Host(R.string.manager_host), Setup(R.string.manager_setup),
    Manual(R.string.manager_manual), History(R.string.manager_history),
}

private class XrdpManagerReview(val action: XrdpControl, val statusVisit: Any, val request: WorkRequest)

/** No setup, administration, port probing or desktop login occurs on entering this page. */
@Composable
internal fun DesktopServiceManager(a: Actions, target: DesktopServiceTarget) {
    val owner = a.connection ?: return
    val config = owner.host.config?.copy() ?: return
    val pin = owner.host.info?.fingerprint
    val session = a.verifiedSession
    val vault by VaultLease.owners.state.collectAsState()
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stage by lifecycle.currentStateAsState()
    val current by rememberUpdatedState(a)
    val ticket = vault.id
    val kind = if (target.rdp) DesktopServiceKind.XRDP else DesktopServiceKind.TIGER_VNC
    // SAF may stop the Activity and retire SSH; keep only the approved redacted write outside that key.
    val exportStart = if (target.rdp) null else key(a.workspace,owner,config,pin,ticket,target,lifecycle) {
        rememberVncStartExport()
    }
    key(a.workspace,owner,config,pin,session,ticket,target,view,lifecycle) {
        val scope = rememberCoroutineScope()
        var tab by remember { mutableStateOf(ManagerTab.Status) }
        var statusVisit by remember { mutableStateOf(Any()) }
        var setupVisit by remember { mutableStateOf(Any()) }
        var handshake by remember { mutableStateOf(DesktopHandshakeVisit()) }
        fun retireHandshake() { handshake = DesktopHandshakeVisit() }
        fun selectTab(next: ManagerTab) {
            if (tab == ManagerTab.Status && next != tab) {
                statusVisit = Any()
                retireHandshake()
            }
            if (tab == ManagerTab.Setup && next != tab) setupVisit = Any()
            tab = next
        }
        var startVnc by remember { mutableStateOf(false) }
        var lastStart by remember { mutableStateOf<VncStartReceipt?>(null) }
        var xrdpReview by remember { mutableStateOf<XrdpManagerReview?>(null) }
        var journalVisit by remember { mutableStateOf<Any?>(null) }
        var lastXrdp by remember { mutableStateOf<XrdpActionReceipt?>(null) }
        var xrdpOutput by remember { mutableStateOf<ExecutionOutput?>(null) }
        var work by remember { mutableStateOf<Job?>(null) }
        var report by remember { mutableStateOf<DesktopServiceStatus?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun sameScope() = !current.preview && !current.covered && !current.deviceWorkspace &&
            current.workspace == config.id && current.connection === owner && owner.host.config == config &&
            owner.host.info?.fingerprint == pin && hasVerifiedRoute(config.strict,config.address,pin) &&
            VaultLease.current(ticket)
        fun allowed() = sameScope() && session != null && current.verifiedSession === session
        fun foreground() = allowed() && view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED
        fun clear() {
            val task = work
            work = null
            retireHandshake()
            report = null
            failed = false
            xrdpOutput = null
            task?.cancel()
        }
        fun clearScope() {
            setupVisit = Any()
            journalVisit = null
            lastXrdp = null
            clear()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clearScope() }
        LaunchedEffect(a.covered) { if (a.covered) clearScope() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clearScope() }
            tree.addOnWindowFocusChangeListener(listener)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clearScope()
            }
        }
        fun read() {
            val ssh = session ?: return
            if (work != null || !foreground()) return
            setupVisit = Any()
            retireHandshake()
            report = null
            failed = false
            val task = scope.launch(start = CoroutineStart.LAZY) {
                val token = coroutineContext[Job]
                try {
                    val result = ssh.desktopServiceStatus(kind,target.port)
                    if (isActive && work === token && foreground()) {
                        if (result.port == target.port) report = result else failed = true
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (isActive && work === token && foreground()) failed = true }
                finally { if (work === token) work = null }
            }
            work = task
            task.start()
        }
        val connected = vault.phase == VaultOwners.Phase.Open && allowed()
        val ready = connected && stage == Lifecycle.State.RESUMED && window.isWindowFocused
        val visible = report.takeIf { connected && window.isWindowFocused && stage == Lifecycle.State.RESUMED }
        val reportedOs = if (connected) owner.stats?.os else null
        val os = reportedOs?.let(::readableOutput)
        val uptime = if (connected) owner.stats?.seconds?.toLong()?.takeIf { it >= 0 } else null
        val xrdpUnconfirmed = s(R.string.manager_xrdp_unconfirmed)
        fun reviewXrdp(action: XrdpControl) {
            val proof = report ?: return
            val hostOs = owner.stats?.os
            if (!target.rdp || work != null || journalVisit != null || xrdpReview != null ||
                !foreground() || !window.isWindowFocused ||
                action !in xrdpControls(hostOs,proof)) return
            val next = remoteRequest(current,ActivityKind.Service,action.notice) { it.prepareXrdpControl(action) }
            val request = WorkRequest(next.workspace,next.kind,next.notice,{ latest ->
                journalVisit == null && foreground() && window.isWindowFocused && report === proof &&
                    owner.stats?.os == hostOs && next.matches(latest)
            }) {
                next.prepare()?.let { prepared ->
                    PreparedWork(prepared.preview,prepared.release,prepared.progress) {
                        action.checkObservation(prepared.execute(),xrdpUnconfirmed)
                    }
                }
            }
            retireHandshake()
            xrdpReview = XrdpManagerReview(action,statusVisit,request)
        }
        val outcome = xrdpOutput
        val review = xrdpReview
        val journal = journalVisit
        // Use exclusive branches instead of a labeled return from Compose key.
        when {
            startVnc && !target.rdp -> DesktopVncStart(a,target.port,ticket,{ startVnc = false }) { lastStart = it }
            journal != null && session != null && target.rdp -> key(journal) {
                val account = accountEndpoint(config.address,config.port.toInt(),config.user)
                DesktopXrdpJournal(a,session,account,currentScope = {
                    journalVisit === journal && foreground() && view.isAttachedToWindow && window.isWindowFocused
                }) { if (journalVisit === journal) journalVisit = null }
            }
            outcome != null -> {
                val account = accountEndpoint(config.address,config.port.toInt(),config.user)
                ExecutionResult(account,outcome) { xrdpOutput = null }
            }
            review != null -> {
                val account = accountEndpoint(config.address,config.port.toInt(),config.user)
                WorkReview(a,account,review.request) { returned ->
                    // Null means Run was never admitted. The request still needs its original report here.
                    if (returned != null && xrdpReview === review) {
                        lastXrdp = if (tab == ManagerTab.Status && statusVisit === review.statusVisit &&
                            view.isAttachedToWindow && review.request.matches(current))
                            XrdpActionReceipt(review.action,review.action.observed(returned)) else null
                    }
                    xrdpReview = null
                    if (returned != null) {
                        // A fresh observation is necessary after every attempted action, even on unknown result.
                        clear()
                        if (foreground() && window.isWindowFocused) xrdpOutput = returned
                    }
                }
            }
            else -> {
                ScreenScaffold(s(target.title),s(R.string.manager_title),a.back,scroll = false,
                    trailing = {
                        IconButton(::read,enabled = ready && work == null) {
                            Glyph(R.drawable.ic_refresh_cw,description = s(R.string.manager_refresh))
                        }
                    },
                    actions = {
                        BottomActions(s(R.string.manager_open_viewer,target.protocol.name),{
                            if (journalVisit == null && foreground())
                                current.openDesktopTarget?.invoke(false,target.route(current.workspace))
                        },secondary = if (target.rdp) null else s(R.string.manager_start_vnc),cancel = {
                            if (!target.rdp && foreground() && work == null) {
                                clear()
                                startVnc = true
                            }
                        },icon = R.drawable.ic_monitor,enabled = ready && a.openDesktopTarget != null,
                            secondaryEnabled = ready && work == null)
                        Text(s(if (connected) R.string.manager_private else R.string.manager_no_session),
                            style = Body,color = Muted,modifier = Modifier.padding(top = 4.dp))
                    }) {
                    SegmentedTabs(ManagerTab.entries.map { s(it.label) },tab.ordinal) { selectTab(ManagerTab.entries[it]) }
                    key(tab) {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(vertical = 14.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (tab) {
                                ManagerTab.Status -> {
                                    DesktopManagerStatus(target,visible,os,connected,
                                        if (ready) handshake.outcome else DesktopHandshake.NotTested,
                                        { selectTab(ManagerTab.Setup) },{ selectTab(ManagerTab.Manual) })
                                    val visit = statusVisit
                                    if (target.rdp) {
                                        DesktopXrdpControls(reportedOs,visible,ready && work == null,::reviewXrdp)
                                        ManagerCard(s(R.string.manager_xrdp_journal_title)) {
                                            TextButton({
                                                if (statusVisit === visit && tab == ManagerTab.Status && journalVisit == null &&
                                                    xrdpReview == null && xrdpOutput == null && work == null && foreground() &&
                                                    view.isAttachedToWindow && window.isWindowFocused) {
                                                    statusVisit = Any()
                                                    retireHandshake()
                                                    journalVisit = Any()
                                                }
                                            },enabled = ready && work == null) {
                                                Text(s(R.string.manager_xrdp_journal_open))
                                            }
                                        }
                                    }
                                    // A queued confirmation cannot outlive this Status visit, even between frames.
                                    key(visit) {
                                        if (target.rdp && ready && work == null) {
                                            ServiceManagerCheck(a,user = false) {
                                                statusVisit === visit && tab == ManagerTab.Status &&
                                                    xrdpReview == null && xrdpOutput == null && journalVisit == null &&
                                                    work == null && foreground() && view.isAttachedToWindow && window.isWindowFocused
                                            }
                                        }
                                        val transport = handshake.token
                                        fun currentTransport() = handshake.token === transport && statusVisit === visit &&
                                            tab == ManagerTab.Status && !startVnc && journalVisit == null &&
                                            xrdpReview == null && xrdpOutput == null &&
                                            foreground() && window.isWindowFocused && work == null
                                        key(transport) {
                                            DesktopTransportCheck(target,session,ready && work == null,
                                                accountEndpoint(config.address,config.port.toInt(),config.user),pin,
                                                onHandshake = { result ->
                                                    if (currentTransport()) handshake = handshake.observed(transport,result)
                                                },foreground = ::currentTransport)
                                        }
                                    }
                                    if (work != null) Text(s(R.string.manager_reading),style = Body,color = Muted)
                                    else if (failed) Text(s(R.string.manager_read_failed),style = Body,color = Red)
                                    else if (connected && visible == null) TextButton(::read,enabled = ready) {
                                        Text(s(R.string.manager_refresh))
                                    }
                                    if (!connected && !LocalManagedSshPending.current) TextButton({ a.go(Page.Overview) },enabled = !a.covered) {
                                        Text(s(if (hasVerifiedRoute(config.strict,config.address,pin)) R.string.connect_first
                                            else R.string.verify_host))
                                    }
                                }
                                ManagerTab.Host -> DesktopManagerHost(config,pin,visible,os,uptime,connected)
                                ManagerTab.Setup -> {
                                    DesktopManagerSetup(target,visible,os) { selectTab(ManagerTab.Manual) }
                                    val visit = setupVisit
                                    fun currentSetup() = setupVisit === visit && tab == ManagerTab.Setup && work == null &&
                                        !startVnc && xrdpReview == null && xrdpOutput == null &&
                                        foreground() && view.isAttachedToWindow && window.isWindowFocused
                                    key(visit) {
                                        if (target.rdp) {
                                            if (ready && work == null) XrdpUnitOverrideCheck(a,::currentSetup)
                                            XrdpXorgBackendCheck(a,ready && work == null,::currentSetup)
                                        } else {
                                            VncStartReadinessCheck(a,target.port,ready && work == null,::currentSetup)
                                            VncRemovalEvidence(a,visible?.vncDpkgInstalledRecord,
                                                canCheckUnits = ready && work == null,currentScope = ::currentSetup)
                                        }
                                    }
                                }
                                ManagerTab.Manual -> DesktopManagerManual(target)
                                ManagerTab.History -> if (target.rdp) {
                                    DesktopXrdpHistory(lastXrdp.takeIf { ready &&
                                        view.isAttachedToWindow && view.hasWindowFocus() })
                                } else {
                                    val receipt = lastStart
                                    DesktopManagerHistory(receipt,ready,if (receipt == null || exportStart == null) null else {
                                        {
                                            if (foreground() && window.isWindowFocused && lastStart === receipt) {
                                                exportStart(receipt) {
                                                    sameScope() && lastStart === receipt && tab == ManagerTab.History && !startVnc &&
                                                        (owner.session == null || current.verifiedSession === session)
                                                }
                                            }
                                        }
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
