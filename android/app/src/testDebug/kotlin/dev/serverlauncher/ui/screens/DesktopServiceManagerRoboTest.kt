package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** Real Shell entry and return routes; only synthetic, typed status and a fake SSH owner. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class DesktopServiceManagerRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun desktopOpensReadOnlyXrdpManagerAndReturnsToViewerDraft() = exercise(rdp = true)
    @Test fun desktopNotSystemdOpensTigerVncManagerWithClearlySelectedDefault() =
        exercise(rdp = false, checkRelocation = true)
    @Test fun desktopOpensTigerVncManagerAtTheExplicitPrivatePort() =
        exercise(rdp = false, chosenVncPort = 5907u)
    @Test fun xrdpReadsTheSystemManagerOnlyOnTapAndOnlyForItsCurrentStatusVisit() =
        exercise(rdp = true,readiness = true)
    @Test fun xrdpSetupChecksOnlyTheRequestedUnitInItsFocusedVisit() =
        exercise(rdp = true,setupOverrides = true)
    @Test fun xrdpXorgCheckIsIndependentOfLoginAndItsResultCannotOutliveSetup() =
        exercise(rdp = true,xorgBackend = true)
    @Test fun xrdpJournalReadsOnlyExplicitSystemUnitAndNeverRetainsOtherUnitsOrOffersExport() =
        exercise(rdp = true,xrdpJournal = true)
    @Test fun vncSystemUnitCheckIsExplicitAndItsResultCannotOutliveSetup() =
        exercise(rdp = false, vncSystemCheck = true)
    @Test fun vncStartRequirementsUseExactlyTheSelectedDisplayAndAreRetiredOnTabChange() =
        exercise(rdp = false, chosenVncPort = 5907u, vncReadiness = true)
    @Test fun vncStartupUnitEvidenceIsExplicitAndIndependentOfRunningUnits() =
        exercise(rdp = false,vncBootCheck = true)
    @Test fun vncPasswordTestNeedsAnExplicitMaskedReviewAndClearsItOnFocusLoss() =
        exercise(rdp = false, login = true)
    @Test fun tigerVncShowsObservedPackageWithoutInventingAServiceOrHandshake() =
        exercise(rdp = false,transportUnavailable = true)
    @Test fun aSuccessfulVncPasswordCheckDoesNotPromoteAnUnavailableHandshake() =
        exercise(rdp = false,login = true,transportUnavailable = true)
    @Test fun vncStartRequiresAValidDraftAndOneSeparateReview() = exercise(rdp = false,start = true)
    @Test fun confirmedStartOpensOnlyTheActualDisplayAndKeepsTheConfiguredPort() =
        exercise(rdp = false,start = true,openStarted = true)
    @Test fun aStartedDisplayOfferCannotBeUsedAfterLosingWindowFocus() =
        exercise(rdp = false,start = true,retireStarted = true)
    @Test fun zeroExitWithoutVncPostcheckExportsAnUnconfirmedObservation() =
        exercise(rdp = false,start = true,export = ExportCase.Return,vncEvidence = VncEvidence.Missing)
    @Test fun embeddedVncPostcheckCannotVerifyTheStart() =
        exercise(rdp = false,start = true,vncEvidence = VncEvidence.Embedded)
    @Test fun xrdpActionsNeedCurrentServiceObservationAndExplicitReviewedRun() = exercise(rdp = true,control = true)

    @Test fun latestVncReportSurvivesExpectedPickerStopAndExportsOnlyItsObservation() =
        exercise(rdp = false,start = true,export = ExportCase.Return)
    @Test fun lateVncReportCannotWriteAfterVaultRetirement() =
        exercise(rdp = false,start = true,export = ExportCase.Locked)
    @Test fun lateVncReportCannotWriteForAReplacementSshSession() =
        exercise(rdp = false,start = true,export = ExportCase.Replaced)

    @Test fun unconfirmedVncReportDoesNotClaimAListenerOrALogin() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lines = VncStartReceipt(5902,false).report(context).trimEnd().lines()
        assertEquals(listOf(context.getString(R.string.manager_vnc_report_title),
            context.getString(R.string.manager_vnc_report_port,5902),
            context.getString(R.string.manager_vnc_start_unconfirmed),
            context.getString(R.string.manager_vnc_report_limits)),lines)
    }

    private enum class ExportCase { Return, Locked, Replaced }
    private enum class VncEvidence { Confirmed, Missing, Embedded }

    private class ReportPicker(private val context: Context) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        var launches = 0
        var code = -1
        var intent: Intent? = null
        override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>, input: I, options: ActivityOptionsCompat?) {
            code = requestCode
            launches++
            intent = contract.createIntent(context,input)
        }
    }

    private fun exercise(
        rdp: Boolean, start: Boolean = false, export: ExportCase? = null, control: Boolean = false, login: Boolean = false,
        vncEvidence: VncEvidence = VncEvidence.Confirmed, readiness: Boolean = false, setupOverrides: Boolean = false,
        checkRelocation: Boolean = false, chosenVncPort: UShort? = null, vncSystemCheck: Boolean = false,
        openStarted: Boolean = false, retireStarted: Boolean = false, transportUnavailable: Boolean = false,
        vncReadiness: Boolean = false, xorgBackend: Boolean = false, xrdpJournal: Boolean = false,
        vncBootCheck: Boolean = false,
    ) {
        val libraryOverride = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(libraryOverride)
        System.setProperty(libraryOverride,library.absolutePath)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val picker = ReportPicker(activity)
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val host = HostConfig("manager-fixture","Manager host","manager.test.invalid",
            22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val initial = Workspaces(hosts = listOf(host),active = host.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(host.id to pin))
        val expectedPort: UShort = if (rdp) 3389u else chosenVncPort ?: 5901u
        val expectedProtocol = if (rdp) DesktopServiceKind.XRDP else DesktopServiceKind.TIGER_VNC
        var reads = 0
        var managerReads = 0
        var managerState = ManagerReadiness.UNAVAILABLE
        var heldManagerState: CompletableDeferred<ManagerReadiness>? = null
        val stockUnit = "FragmentPath=/usr/lib/systemd/system/xrdp.service\nSourcePath=\nDropInPaths=\n"
        val customUnit = stockUnit.replace("DropInPaths=\n","DropInPaths=/fixture/private/override.conf\n")
        var unitFiles = stockUnit
        var heldUnitFiles: CompletableDeferred<String>? = null
        var unitFileReads = 0
        var xorgReads = 0
        var heldXorg: CompletableDeferred<XrdpXorgBackend>? = null
        val journalReads = CopyOnWriteArrayList<XrdpJournalUnit>()
        var heldJournal: CompletableDeferred<XrdpJournalSnapshot>? = null
        var vncUnitReads = 0
        var heldVncUnits: CompletableDeferred<VncSystemUnits>? = null
        var bootReads = 0
        var heldBoot: CompletableDeferred<List<VncBootUnit>?>? = null
        var readinessReads = 0
        var heldReadiness: CompletableDeferred<VncStartReadiness>? = null
        val preparations = AtomicInteger()
        var starts = 0
        var checks = 0
        var logins = 0
        var borrowedPassword: ByteArray? = null
        var blockedLogin: CompletableDeferred<Unit>? = null
        var xrdpState = DesktopUnitState.FAILED
        var xrdpListener = if (rdp) DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED
            else DesktopListenerState.LOOPBACK_OBSERVED
        val xrdpPrepared = CopyOnWriteArrayList<XrdpControl>()
        val xrdpRun = CopyOnWriteArrayList<XrdpControl>()
        val xrdpPreflight = "Reviewed xrdp preflight passed; requesting one service action."
        val xrdpAccepted = "Active xrdp unit and IPv4 loopback listener observed. Desktop login was not tested."
        val xrdpReport = "$xrdpPreflight\n$xrdpAccepted\n"
        var xrdpOverride: TaskResult? = null
        var heldXrdp: CompletableDeferred<TaskResult>? = null
        val observed = "Owned IPv4 loopback TigerVNC listener observed. Desktop login was not tested."
        val vncPreflight = "Preflight passed; requesting a new loopback TigerVNC session."
        val vncReport = "$vncPreflight\n$observed\n"
        val vncPrivate = "Private fixture path and account details"
        val ssh = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary(if (control) "Debian GNU/Linux 12 (bookworm)" else "Fixture Linux",
                65uL,null,null,1uL)
            override suspend fun units(user: Boolean): List<ServiceRow> = if (!checkRelocation) emptyList() else
                listOf(ServiceRow("finished-once.service","loaded","active","exited","One-shot"),
                    ServiceRow("cancelled.service","loaded","failed","failed","Fixture failure"),
                    ServiceRow("stopped.service","loaded","inactive","dead","Fixture stopped")) +
                    List(24) { ServiceRow("worker-$it.service","loaded","active","running","Worker") }
            override suspend fun systemdReadiness(user: Boolean): ManagerReadiness {
                managerReads++
                check(readiness && rdp)
                assertFalse(user)
                val held = heldManagerState ?: return managerState
                return withContext(NonCancellable) { held.await() }
            }
            override suspend fun unitDetails(user: Boolean, name: String, view: UnitView): String {
                check(setupOverrides && rdp)
                assertFalse(user)
                assertEquals("xrdp.service",name)
                assertEquals(UnitView.FILES,view)
                unitFileReads++
                val held = heldUnitFiles ?: return unitFiles
                return withContext(NonCancellable) { held.await() }
            }
            override suspend fun xrdpXorgBackend(): XrdpXorgBackend {
                check(xorgBackend && rdp)
                xorgReads++
                val held = heldXorg ?: return XrdpXorgBackend.OBSERVED
                return withContext(NonCancellable) { held.await() }
            }
            override suspend fun xrdpJournal(unit: XrdpJournalUnit): XrdpJournalSnapshot {
                check(xrdpJournal && rdp)
                journalReads.add(unit)
                val held = heldJournal
                if (held != null) return withContext(NonCancellable) { held.await() }
                return if (unit == XrdpJournalUnit.XRDP) XrdpJournalSnapshot(XrdpJournalState.ENTRIES,
                    "2026-12-19T20:06:11+00:00 fixture xrdp[12]: xrdp fixture entry\n")
                else XrdpJournalSnapshot(XrdpJournalState.ACCESS_LIMITED,"")
            }
            override suspend fun vncSystemUnits(): VncSystemUnits {
                check(vncSystemCheck && !rdp)
                vncUnitReads++
                val held = heldVncUnits ?: return VncSystemUnits.ACTIVE_OR_CHANGING
                return withContext(NonCancellable) { held.await() }
            }
            override suspend fun vncBootUnits(): List<VncBootUnit>? {
                check(vncBootCheck && !rdp)
                bootReads++
                val held = heldBoot ?: return listOf(VncBootUnit("tigervncserver@:8.service",false),
                    VncBootUnit("vncserver@:9.service",true))
                return withContext(NonCancellable) { held.await() }
            }
            override suspend fun vncStartReadiness(display: UByte): VncStartReadiness {
                check(vncReadiness && !rdp)
                assertEquals(expectedPort.toInt() - 5900,display.toInt())
                readinessReads++
                val held = heldReadiness ?: return VncStartReadiness.PASSWORD_METADATA
                return withContext(NonCancellable) { held.await() }
            }
            override fun prepareVncStart(display: UByte, width: UShort, height: UShort, depth: UByte): ReviewedTask? {
                check(start && !rdp)
                assertEquals(2,display.toInt())
                assertEquals(1280,width.toInt())
                assertEquals(720,height.toInt())
                assertEquals(24,depth.toInt())
                preparations.incrementAndGet()
                return object : ReviewedTask(NoHandle) {
                    override fun preview() = "TigerVNC start fixture :2 · port 5902"
                    override suspend fun run(): TaskResult {
                        starts++
                        val stdout = when (vncEvidence) {
                            VncEvidence.Confirmed -> vncReport
                            VncEvidence.Missing -> ""
                            VncEvidence.Embedded -> "unexpected fixture prefix\n$vncReport"
                        }
                        return TaskResult(stdout,vncPrivate,0u,false)
                    }
                }
            }
            override fun prepareXrdpControl(action: XrdpControl): ReviewedTask? {
                check(control && rdp)
                xrdpPrepared.add(action)
                return object : ReviewedTask(NoHandle) {
                    override fun preview() = "Fixture reviews ${action.name}"
                    override suspend fun run(): TaskResult {
                        xrdpRun.add(action)
                        heldXrdp?.let { held -> return withContext(NonCancellable) { held.await() } }
                        xrdpOverride?.let { return it }
                        if (action == XrdpControl.STOP) throw IllegalStateException("synthetic lost result")
                        return TaskResult(xrdpReport,"",0u,false)
                    }
                }
            }
            override suspend fun testRdpTransport(expectedSha256: ByteArray, security: RdpSecurity) {
                check(rdp)
                assertArrayEquals(ByteArray(32) { 0xA1.toByte() },expectedSha256)
                assertEquals(RdpSecurity.NLA,security)
                checks++
            }
            override suspend fun testVncTransport(port: UShort) {
                check(!rdp)
                assertEquals(expectedPort,port)
                checks++
                if (transportUnavailable) throw RemoteException.Offline()
            }
            override suspend fun testVncLogin(port: UShort, password: ByteArray) {
                check(login && !rdp)
                assertEquals(expectedPort,port)
                assertArrayEquals("one-pass".encodeToByteArray(),password)
                borrowedPassword = password
                logins++
                blockedLogin?.let { waited -> withContext(NonCancellable) { waited.await() } }
            }
            override suspend fun desktopServiceStatus(protocol: DesktopServiceKind, port: UShort): DesktopServiceStatus {
                assertEquals(expectedProtocol,protocol)
                assertEquals(expectedPort,port)
                reads++
                return DesktopServiceStatus(port,true,true,
                    if (rdp) xrdpState else DesktopUnitState.UNKNOWN,DesktopUnitState.UNKNOWN,
                    XfceSessionVisibility(true,false),xrdpListener,!rdp)
            }
        }
        var route: Connection? = null
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        fun text(id: Int) = activity.getString(id)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        fun press(label: String) {
            val action = ui.onNode(hasText(label) and hasClickAction())
            if (!action.isDisplayed()) action.performScrollTo()
            action.assertIsDisplayed().assertIsEnabled().performClick()
            settle()
        }
        fun tab(id: Int) {
            val tab = ui.onNode(hasText(text(id)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
            tab.assertIsDisplayed().performClick()
            settle()
            tab.assertIsSelected()
        }
        try {
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    Shell(emptyList(),linked = false,initial = initial,preferences = preferences,
                        observeConnection = { route = it })
                }
            }
            settle()
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            settle()
            ui.runOnIdle {
                val saved = checkNotNull(route)
                auth.launch { saved.load(unlocked = true) { _,_ -> ssh } }
            }
            ui.waitUntil(5_000) { route?.session === ssh }
            if (checkRelocation) {
                press(text(R.string.service_title))
                ui.onNodeWithText(text(R.string.manager_open_xrdp)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.manager_open_tigervnc)).assertDoesNotExist()
                val running = ui.onNode(hasText(text(R.string.service_running)) and hasClickAction())
                ui.waitUntil(5_000) { running.isDisplayed() }
                running.assertTextContains("24")
                val list = ui.onNode(hasScrollToIndexAction())
                list.performScrollToIndex(19)
                list.performScrollToNode(hasText("worker-23.service"))
                ui.onNodeWithText("worker-23.service").assertIsDisplayed()
                for (label in listOf(R.string.service_runtime,R.string.service_installed,
                    R.string.service_manager_check,R.string.service_manager_degraded)) {
                    ui.onNodeWithText(text(label)).assertDoesNotExist()
                }
                for (label in listOf(R.string.service_system,R.string.service_user,R.string.service_find,
                    R.string.service_failed,R.string.service_stopped,R.string.service_loaded)) {
                    val title = text(label)
                    val control = if (label == R.string.service_find) ui.onNodeWithContentDescription(title)
                        else ui.onNodeWithText(title)
                    control.assertIsDisplayed()
                }
                running.assertIsDisplayed()
                press(text(R.string.service_failed))
                ui.onNodeWithText("cancelled.service").assertIsDisplayed()
                ui.onNodeWithText("worker-23.service").assertDoesNotExist()
                tab(R.string.service_user)
                ui.onNodeWithContentDescription(text(R.string.unit_create)).assertIsEnabled().performClick()
                settle()
                ui.onNodeWithText(text(R.string.unit_run_as)).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("demo").assertIsDisplayed().assertHasNoClickAction()
                ui.onNodeWithText(text(R.string.unit_boot_option)).performScrollTo().assertIsDisplayed().assertHasNoClickAction()
                fun draft(field: Int, value: String) {
                    ui.onNode(hasContentDescription(text(field)) and hasSetTextAction())
                        .performScrollTo().performTextReplacement(value)
                }
                draft(R.string.unit_name,"fixture-worker")
                draft(R.string.unit_workdir,"/srv/fixture")
                draft(R.string.unit_program,"/usr/bin/true")
                press(text(R.string.unit_review_file))
                ui.onNodeWithText("fixture-worker.service").assertIsDisplayed()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("ExecStart=/usr/bin/true",substring = true))
                ui.onNodeWithText("ExecStart=/usr/bin/true",substring = true).assertIsDisplayed()
                ui.onNodeWithText(text(R.string.unit_step_apply)).assertHasNoClickAction()
                assertNull(shadowOf(activity).nextStartedActivity)
                repeat(3) {
                    ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
                    settle()
                }
            }
            press(text(R.string.desktop))
            if (chosenVncPort != null) {
                tab(R.string.vnc)
                ui.onNode(hasContentDescription(text(R.string.port)) and hasSetTextAction())
                    .performScrollTo().performTextReplacement(chosenVncPort.toString())
                settle()
            }
            if (!rdp) {
                val selectionNote = if (chosenVncPort == null) text(R.string.manager_vnc_default)
                    else activity.getString(R.string.manager_vnc_selected,chosenVncPort.toInt() - 5900,chosenVncPort.toInt())
                ui.onNodeWithText(selectionNote).performScrollTo().assertIsDisplayed()
            }
            press(text(if (rdp) R.string.manager_open_xrdp else R.string.manager_open_tigervnc))
            assertEquals(0,reads)
            assertEquals(0,managerReads)
            if (rdp) ui.onNodeWithText(text(R.string.manager_start_vnc)).assertDoesNotExist()
            else ui.onNodeWithText(text(R.string.service_manager_check)).assertDoesNotExist()
            if (xrdpJournal) {
                val read = text(R.string.manager_xrdp_journal_read)
                val oldMessage = "late sesman fixture entry"
                val entries = "xrdp fixture entry"
                press(text(R.string.manager_xrdp_journal_open))
                assertTrue(journalReads.isEmpty())
                press(read)
                ui.waitUntil(5_000) { ui.onAllNodesWithText(entries).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(entries).assertIsDisplayed()
                assertEquals(listOf(XrdpJournalUnit.XRDP),journalReads)
                ui.onNodeWithText(text(R.string.service_follow)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.service_save_journal)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.copy)).assertDoesNotExist()
                press(text(R.string.service_journal_raw))
                ui.onNodeWithText(entries,substring = true).assertIsDisplayed()
                ui.onNodeWithText(text(R.string.copy)).assertDoesNotExist()

                press("xrdp-sesman.service")
                ui.onNodeWithText(entries).assertDoesNotExist()
                assertEquals(1,journalReads.size)
                val pending = CompletableDeferred<XrdpJournalSnapshot>()
                ui.runOnIdle { heldJournal = pending }
                press(read)
                ui.waitUntil(5_000) { journalReads.size == 2 }
                press("xrdp.service")
                ui.runOnIdle {
                    heldJournal = null
                    pending.complete(XrdpJournalSnapshot(XrdpJournalState.ENTRIES,oldMessage))
                }
                settle()
                ui.onNodeWithText(oldMessage).assertDoesNotExist()
                press("xrdp-sesman.service")
                press(read)
                ui.onNodeWithText(text(R.string.manager_xrdp_journal_limited)).assertIsDisplayed()
                ui.onNodeWithText(text(R.string.manager_xrdp_journal_empty)).assertDoesNotExist()
                assertEquals(listOf(XrdpJournalUnit.XRDP,XrdpJournalUnit.SESMAN,XrdpJournalUnit.SESMAN),journalReads)
                assertEquals(0,reads)
                assertEquals(0,checks)
                assertTrue(xrdpPrepared.isEmpty())
                return
            }
            if (xorgBackend) {
                val check = text(R.string.manager_xrdp_xorg_check)
                val observed = text(R.string.manager_xrdp_xorg_observed)
                val manual = text(R.string.manager_xrdp_xorg_manual)
                ui.onNodeWithText(check).assertDoesNotExist()
                tab(R.string.manager_setup)
                assertEquals(0,xorgReads)
                press(check)
                ui.onNodeWithText(observed).performScrollTo().assertIsDisplayed()
                assertEquals(1,xorgReads)

                val old = CompletableDeferred<XrdpXorgBackend>()
                ui.runOnIdle { heldXorg = old }
                press(check)
                ui.waitUntil(5_000) { xorgReads == 2 }
                tab(R.string.manager_status)
                ui.onNodeWithText(text(R.string.manager_summary_not_tested)).performScrollTo().assertIsDisplayed()
                tab(R.string.manager_setup)
                ui.runOnIdle { old.complete(XrdpXorgBackend.MANUAL) }
                settle()
                ui.onNodeWithText(manual).assertDoesNotExist()
                ui.onNodeWithText(observed).assertDoesNotExist()
                assertEquals(0,unitFileReads)
                assertEquals(0,checks)
                assertTrue(xrdpPrepared.isEmpty())
                return
            }
            if (vncBootCheck) {
                val check = text(R.string.manager_vnc_boot_check)
                val persistent = activity.getString(R.string.manager_vnc_boot_enabled,"tigervncserver@:8.service")
                val runtime = activity.getString(R.string.manager_vnc_boot_runtime,"vncserver@:9.service")
                ui.onNodeWithText(check).assertDoesNotExist()
                tab(R.string.manager_setup)
                assertEquals(0,bootReads)
                assertEquals(0,vncUnitReads)
                press(check)
                ui.onNodeWithText(persistent).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText(runtime).performScrollTo().assertIsDisplayed()
                assertEquals(1,bootReads)
                val old = CompletableDeferred<List<VncBootUnit>?>()
                ui.runOnIdle { heldBoot = old }
                press(check)
                ui.waitUntil(5_000) { bootReads == 2 }
                tab(R.string.manager_host)
                tab(R.string.manager_setup)
                ui.runOnIdle { old.complete(emptyList()) }
                settle()
                ui.onNodeWithText(text(R.string.manager_vnc_boot_none)).assertDoesNotExist()
                ui.onNodeWithText(persistent).assertDoesNotExist()
                assertEquals(0,vncUnitReads)
                assertEquals(0,preparations.get())
                assertEquals(0,starts)
                return
            }
            if (vncReadiness) {
                val check = text(R.string.manager_vnc_check)
                val passwordFile = text(R.string.manager_vnc_check_password)
                val observed = text(R.string.manager_vnc_check_observed)
                ui.onNodeWithText(check).assertDoesNotExist()
                tab(R.string.manager_setup)
                assertEquals(0,readinessReads)
                ui.onNodeWithText(passwordFile).assertDoesNotExist()
                press(check)
                ui.onNodeWithText(passwordFile).performScrollTo().assertIsDisplayed()
                assertEquals(1,readinessReads)

                val old = CompletableDeferred<VncStartReadiness>()
                ui.runOnIdle { heldReadiness = old }
                press(check)
                ui.waitUntil(5_000) { readinessReads == 2 }
                tab(R.string.manager_host)
                tab(R.string.manager_setup)
                ui.runOnIdle { old.complete(VncStartReadiness.OBSERVED) }
                settle()
                ui.onNodeWithText(observed).assertDoesNotExist()
                ui.onNodeWithText(passwordFile).assertDoesNotExist()
                assertEquals(0,preparations.get())
                assertEquals(0,starts)
                return
            }
            if (vncSystemCheck) {
                val check = text(R.string.manager_vnc_units_check)
                val active = text(R.string.manager_vnc_units_active)
                val none = text(R.string.manager_vnc_units_none)
                ui.onNodeWithText(check).assertDoesNotExist()
                tab(R.string.manager_setup)
                val removal = text(R.string.manager_vnc_removal_evidence)
                val installed = text(R.string.manager_vnc_dpkg_installed)
                val unavailable = text(R.string.manager_vnc_removal_unavailable)
                ui.onNodeWithText(removal).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText(installed).assertDoesNotExist()
                ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { ui.onAllNodesWithText(installed).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(installed).performScrollTo().assertIsDisplayed()
                ui.onAllNodesWithText(installed).assertCountEquals(1)
                ui.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("Run simulation").assertDoesNotExist()
                ui.onNodeWithText("Uninstall").assertDoesNotExist()
                assertEquals(0,vncUnitReads)
                ui.onNodeWithText(active).assertDoesNotExist()
                press(check)
                ui.onNodeWithText(active).performScrollTo().assertIsDisplayed()
                assertEquals(1,vncUnitReads)

                val old = CompletableDeferred<VncSystemUnits>()
                ui.runOnIdle { heldVncUnits = old }
                press(check)
                ui.waitUntil(5_000) { vncUnitReads == 2 }
                tab(R.string.manager_host)
                tab(R.string.manager_setup)
                ui.runOnIdle { old.complete(VncSystemUnits.NONE_REPORTED) }
                settle()
                ui.onNodeWithText(none).assertDoesNotExist()
                ui.onNodeWithText(active).assertDoesNotExist()
                assertEquals(2,vncUnitReads)
                assertEquals(1,reads)
                assertEquals(0,preparations.get())
                ui.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed()
                return
            }
            if (setupOverrides) {
                val checkOverrides = text(R.string.manager_xrdp_override_check)
                val none = text(R.string.manager_xrdp_override_none_reported)
                val reported = text(R.string.manager_xrdp_override_reported)
                val unknown = text(R.string.manager_xrdp_override_unknown)
                fun waitFor(label: String) {
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
                }
                fun noResult() = listOf(none,reported,unknown).forEach { ui.onNodeWithText(it).assertDoesNotExist() }

                ui.onNodeWithText(checkOverrides).assertDoesNotExist()
                tab(R.string.manager_setup)
                noResult()
                assertEquals(0,unitFileReads)
                ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
                ui.waitUntil(5_000) { reads == 1 }
                settle()
                assertEquals(0,unitFileReads)
                press(checkOverrides)
                waitFor(none)
                assertEquals(1,unitFileReads)

                ui.runOnIdle { unitFiles = customUnit }
                press(checkOverrides)
                waitFor(reported)
                ui.onNodeWithText("/fixture/private/",substring = true).assertDoesNotExist()
                ui.onNodeWithText(none).assertDoesNotExist()
                assertEquals(2,unitFileReads)
                ui.runOnIdle { unitFiles = "DropInPaths=" }
                press(checkOverrides)
                waitFor(unknown)
                assertEquals(3,unitFileReads)

                val oldVisit = CompletableDeferred<String>()
                ui.runOnIdle { heldUnitFiles = oldVisit }
                press(checkOverrides)
                ui.waitUntil(5_000) { unitFileReads == 4 }
                tab(R.string.manager_host)
                tab(R.string.manager_setup)
                ui.runOnIdle { oldVisit.complete(customUnit); heldUnitFiles = null; unitFiles = stockUnit }
                settle()
                noResult()

                val button = ui.onNode(hasText(checkOverrides) and hasClickAction()).performScrollTo().assertIsEnabled()
                val queued = button.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                val window = Shadow.extract<ShadowViewRootImpl>(root)
                window.callWindowFocusChanged(false)
                settle()
                assertFalse(activity.window.decorView.hasWindowFocus())
                window.callWindowFocusChanged(true)
                settle()
                assertTrue(activity.window.decorView.hasWindowFocus())
                ui.runOnIdle { queued() }
                settle()
                assertEquals(4,unitFileReads)
                noResult()
                press(checkOverrides)
                waitFor(none)
                assertEquals(5,unitFileReads)

                val oldSession = CompletableDeferred<String>()
                ui.runOnIdle { heldUnitFiles = oldSession }
                press(checkOverrides)
                ui.waitUntil(5_000) { unitFileReads == 6 }
                val replacement = object : Session(NoHandle) {
                    override fun connected() = true
                    override fun retire() = Unit
                    override suspend fun summary() = Summary("Replacement fixture",1uL,null,null,1uL)
                }
                ui.runOnIdle {
                    val connection = checkNotNull(route)
                    connection.close()
                    auth.launch { connection.load(unlocked = true) { _,_ -> replacement } }
                }
                ui.waitUntil(5_000) { route?.session === replacement }
                ui.runOnIdle { oldSession.complete(customUnit) }
                settle()
                tab(R.string.manager_setup)
                noResult()
                assertEquals(6,unitFileReads)
                assertEquals(0,managerReads)
                assertEquals(0,checks)
                assertTrue(xrdpPrepared.isEmpty())
                return
            }
            if (readiness) {
                val checkManager = text(R.string.service_manager_check)
                fun waitForLabel(label: Int) {
                    val value = text(label)
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(value).performScrollTo().assertIsDisplayed()
                }
                ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
                waitForLabel(R.string.manager_service_failed)
                assertEquals(1,reads)
                assertEquals(0,managerReads)
                press(checkManager)
                waitForLabel(R.string.service_manager_unavailable)
                assertEquals(1,managerReads)
                ui.runOnIdle { managerState = ManagerReadiness.DEGRADED }
                press(checkManager)
                waitForLabel(R.string.service_manager_degraded)
                assertEquals(2,managerReads)
                ui.onNodeWithText(text(R.string.manager_service_failed)).assertExists()
                ui.onNodeWithText(text(R.string.manager_transport_rdp_ok)).assertDoesNotExist()

                val lateVisit = CompletableDeferred<ManagerReadiness>()
                ui.runOnIdle { heldManagerState = lateVisit }
                press(checkManager)
                ui.waitUntil(5_000) { managerReads == 3 }
                tab(R.string.manager_host)
                tab(R.string.manager_status)
                ui.runOnIdle { lateVisit.complete(ManagerReadiness.CLI_MISSING) }
                settle()
                ui.onNodeWithText(text(R.string.service_manager_missing)).assertDoesNotExist()
                assertEquals(3,managerReads)

                val lateOwner = CompletableDeferred<ManagerReadiness>()
                ui.runOnIdle { heldManagerState = lateOwner }
                press(checkManager)
                ui.waitUntil(5_000) { managerReads == 4 }
                var replacementReads = 0
                val replacement = object : Session(NoHandle) {
                    override fun connected() = true
                    override fun retire() = Unit
                    override suspend fun summary() = Summary("Replacement fixture",1uL,null,null,1uL)
                    override suspend fun systemdReadiness(user: Boolean): ManagerReadiness {
                        assertFalse(user)
                        replacementReads++
                        return ManagerReadiness.RUNNING
                    }
                }
                ui.runOnIdle {
                    val connection = checkNotNull(route)
                    connection.close()
                    auth.launch { connection.load(unlocked = true) { _,_ -> replacement } }
                }
                ui.waitUntil(5_000) { route?.session === replacement }
                ui.runOnIdle { lateOwner.complete(ManagerReadiness.OTHER_STATE) }
                settle()
                ui.onNodeWithText(text(R.string.service_manager_other)).assertDoesNotExist()
                assertEquals(0,replacementReads)
                press(checkManager)
                waitForLabel(R.string.service_manager_running)
                assertEquals(1,replacementReads)
                assertEquals(4,managerReads)
                assertEquals(1,reads)
                assertEquals(0,checks)
                assertEquals(0,logins)
                assertTrue(xrdpPrepared.isEmpty())
                return
            }
            if (control) {
                fun refresh(state: DesktopUnitState, listener: DesktopListenerState, headline: Int) {
                    ui.runOnIdle {
                        xrdpState = state
                        xrdpListener = listener
                    }
                    ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(text(headline)).fetchSemanticsNodes().isNotEmpty() }
                }
                fun backFromOutput() {
                    ui.onNodeWithContentDescription(text(R.string.back)).assertIsDisplayed().performClick()
                    settle()
                }
                fun review(action: XrdpControl, label: Int) {
                    press(text(label))
                    ui.waitUntil(5_000) {
                        ui.onAllNodesWithText("Fixture reviews ${action.name}").fetchSemanticsNodes().isNotEmpty()
                    }
                }
                val startLabel = R.string.manager_xrdp_start
                val restartLabel = R.string.manager_xrdp_restart
                val stopLabel = R.string.manager_xrdp_stop
                fun absent(vararg labels: Int) = labels.forEach { ui.onNodeWithText(text(it)).assertDoesNotExist() }
                val activeHistory = R.string.manager_xrdp_history_active
                val inactiveHistory = R.string.manager_xrdp_history_inactive
                val unknownHistory = R.string.manager_xrdp_history_unconfirmed
                fun history(action: Int = R.string.manager_no_changes, result: Int? = null) {
                    tab(R.string.manager_history)
                    ui.onNodeWithText(text(action)).assertIsDisplayed()
                    (listOf(startLabel,restartLabel,stopLabel,R.string.manager_no_changes) - action).forEach { absent(it) }
                    result?.let { ui.onNodeWithText(text(it)).assertIsDisplayed() }
                    (listOf(activeHistory,inactiveHistory,unknownHistory) - listOfNotNull(result)).forEach { absent(it) }
                    absent(R.string.manager_vnc_export)
                    ui.onNodeWithText(xrdpPreflight,substring = true).assertDoesNotExist()
                    ui.onNodeWithText("unexpected fixture stream",substring = true).assertDoesNotExist()
                    tab(R.string.manager_status)
                }

                absent(startLabel,restartLabel,stopLabel)
                refresh(DesktopUnitState.FAILED,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED,R.string.manager_service_failed)
                absent(startLabel,restartLabel,stopLabel)
                refresh(DesktopUnitState.INACTIVE,DesktopListenerState.NOT_OBSERVED,R.string.manager_service_inactive)
                absent(restartLabel,stopLabel)
                review(XrdpControl.START,startLabel)
                assertEquals(listOf(XrdpControl.START),xrdpPrepared.toList())
                assertTrue(xrdpRun.isEmpty())
                press(text(R.string.cancel_run))
                assertTrue(xrdpRun.isEmpty())
                history()
                review(XrdpControl.START,startLabel)
                press(text(R.string.once))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(xrdpAccepted,substring = true).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(text(R.string.manager_xrdp_unconfirmed)).assertDoesNotExist()
                assertEquals(listOf(XrdpControl.START),xrdpRun.toList())
                backFromOutput()
                absent(startLabel,restartLabel,stopLabel)
                history(startLabel,activeHistory)

                fun listenerLabel(id: Int) {
                    val label = text(id)
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
                }
                refresh(DesktopUnitState.ACTIVE,DesktopListenerState.LOOPBACK_OBSERVED,R.string.manager_service_active)
                listenerLabel(R.string.manager_xrdp_other_loopback)
                absent(startLabel,restartLabel)
                ui.onNodeWithText(text(stopLabel)).performScrollTo().assertIsEnabled()
                assertEquals(listOf(XrdpControl.START,XrdpControl.START),xrdpPrepared.toList())
                assertEquals(listOf(XrdpControl.START),xrdpRun.toList())

                refresh(DesktopUnitState.ACTIVE,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED,R.string.manager_service_active)
                listenerLabel(R.string.manager_xrdp_exact_loopback)
                absent(startLabel)
                review(XrdpControl.RESTART,restartLabel)
                val window = Shadow.extract<ShadowViewRootImpl>(root)
                window.callWindowFocusChanged(false)
                settle()
                ui.onNodeWithText(text(R.string.once)).assertIsNotEnabled()
                window.callWindowFocusChanged(true)
                settle()
                press(text(R.string.cancel_run))
                assertEquals(listOf(XrdpControl.START),xrdpRun.toList())
                absent(startLabel,restartLabel,stopLabel)
                history()

                refresh(DesktopUnitState.ACTIVE,DesktopListenerState.NON_LOOPBACK_OBSERVED,R.string.manager_service_active)
                absent(startLabel,restartLabel)
                review(XrdpControl.STOP,stopLabel)
                ui.onNodeWithText(text(R.string.manager_xrdp_review_stop)).assertExists()
                press(text(R.string.once))
                ui.waitUntil(5_000) {
                    ui.onAllNodesWithText(text(R.string.execution_unknown_detail)).fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithText(text(R.string.manager_xrdp_unconfirmed)).assertDoesNotExist()
                assertEquals(listOf(XrdpControl.START,XrdpControl.STOP),xrdpRun.toList())
                backFromOutput()
                history(stopLabel,unknownHistory)

                fun unconfirmed(action: XrdpControl, label: Int, listener: DesktopListenerState, stdout: String) {
                    val privateFixture = "unexpected fixture stream"
                    ui.runOnIdle { xrdpOverride = TaskResult(stdout,privateFixture,0u,false) }
                    refresh(DesktopUnitState.ACTIVE,listener,R.string.manager_service_active)
                    review(action,label)
                    press(text(R.string.once))
                    val issue = text(R.string.manager_xrdp_unconfirmed)
                    ui.waitUntil(5_000) { ui.onAllNodesWithText(issue).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(activity.getString(R.string.execution_exit,0)).assertIsDisplayed()
                    ui.onNodeWithText(text(R.string.execution_unknown_detail)).assertDoesNotExist()
                    ui.onNodeWithText(xrdpAccepted,substring = true).assertDoesNotExist()
                    ui.onNodeWithText(privateFixture,substring = true).assertDoesNotExist()
                    backFromOutput()
                    absent(startLabel,restartLabel,stopLabel)
                    history(label,unknownHistory)
                }
                unconfirmed(XrdpControl.RESTART,restartLabel,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED,"")
                unconfirmed(XrdpControl.STOP,stopLabel,DesktopListenerState.NON_LOOPBACK_OBSERVED,xrdpReport)
                assertEquals(listOf(XrdpControl.START,XrdpControl.STOP,XrdpControl.RESTART,XrdpControl.STOP),xrdpRun.toList())
                assertEquals(7,reads)
                val stopped = "xrdp unit confirmed inactive. No package, startup or data settings were changed."
                ui.runOnIdle { xrdpOverride = TaskResult("$xrdpPreflight\n$stopped\n","",0u,false) }
                refresh(DesktopUnitState.ACTIVE,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED,R.string.manager_service_active)
                review(XrdpControl.STOP,stopLabel)
                press(text(R.string.once))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(stopped,substring = true).fetchSemanticsNodes().isNotEmpty() }
                backFromOutput()
                history(stopLabel,inactiveHistory)

                fun heldRestart(): CompletableDeferred<TaskResult> {
                    val result = CompletableDeferred<TaskResult>()
                    ui.runOnIdle { heldXrdp = result }
                    refresh(DesktopUnitState.ACTIVE,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED,R.string.manager_service_active)
                    review(XrdpControl.RESTART,restartLabel)
                    val previousRuns = xrdpRun.size
                    press(text(R.string.once))
                    ui.waitUntil(5_000) { xrdpRun.size == previousRuns + 1 }
                    return result
                }
                val unknown = text(R.string.execution_unknown_detail)
                val stoppedWaiting = heldRestart()
                press(text(R.string.execution_leave))
                ui.onNodeWithText(unknown).assertIsDisplayed()
                backFromOutput()
                history(restartLabel,unknownHistory)
                ui.runOnIdle { stoppedWaiting.complete(TaskResult(xrdpReport,"",0u,false)) }
                settle()
                history(restartLabel,unknownHistory)

                val blurred = heldRestart()
                window.callWindowFocusChanged(false)
                settle()
                window.callWindowFocusChanged(true)
                settle()
                ui.runOnIdle { blurred.complete(TaskResult(xrdpReport,"",0u,false)) }
                ui.waitUntil(5_000) { ui.onAllNodesWithText(unknown).fetchSemanticsNodes().isNotEmpty() }
                backFromOutput()
                history()

                val replaced = heldRestart()
                val replacement = object : Session(NoHandle) {
                    override fun connected() = true
                    override fun retire() = Unit
                    override suspend fun summary() = Summary("Replacement fixture",1uL,null,null,1uL)
                }
                ui.runOnIdle {
                    val connection = checkNotNull(route)
                    connection.close()
                    auth.launch { connection.load(unlocked = true) { _,_ -> replacement } }
                }
                ui.waitUntil(5_000) { route?.session === replacement }
                ui.runOnIdle { replaced.complete(TaskResult(xrdpReport,"",0u,false)) }
                settle()
                ui.onNodeWithText(unknown).assertDoesNotExist()
                history()
                assertEquals(8,xrdpRun.size)
                assertEquals(0,checks)
                assertEquals(0,picker.launches)
                assertNull(shadowOf(activity).nextStartedActivity)
                return
            }
            if (start) {
                press(text(R.string.manager_start_vnc))
                val display = ui.onNode(hasContentDescription(text(R.string.manager_vnc_display)) and hasSetTextAction())
                display.performScrollTo().performTextReplacement("0")
                ui.onNodeWithText(text(R.string.manager_vnc_review_start)).assertIsNotEnabled()
                assertEquals(0,preparations.get())
                assertEquals(0,starts)
                display.performTextReplacement("2")
                val prepared = "TigerVNC start fixture :2 · port 5902"
                press(text(R.string.manager_vnc_review_start))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(prepared).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(1,preparations.get())
                assertEquals(0,starts)
                press(text(R.string.cancel_run))
                assertEquals(0,starts)
                press(text(R.string.manager_vnc_review_start))
                ui.waitUntil(5_000) { ui.onAllNodesWithText(prepared).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(2,preparations.get())
                press(text(R.string.once))
                val confirmed = vncEvidence == VncEvidence.Confirmed
                val reported = if (confirmed) observed else text(R.string.manager_vnc_start_unconfirmed)
                ui.waitUntil(5_000) { ui.onAllNodesWithText(reported,substring = confirmed).fetchSemanticsNodes().isNotEmpty() }
                if (!confirmed) {
                    ui.onNodeWithText(activity.getString(R.string.execution_exit,0)).assertIsDisplayed()
                    ui.onNodeWithText(observed,substring = true).assertDoesNotExist()
                    ui.onNodeWithText(vncPrivate,substring = true).assertDoesNotExist()
                }
                assertEquals(1,starts)
                val started = activity.getString(R.string.manager_vnc_open_started,2)
                val startedButton = ui.onNode(hasText(started) and hasClickAction())
                if (confirmed) startedButton.assertIsDisplayed().assertIsEnabled()
                else startedButton.assertDoesNotExist()
                if (openStarted) {
                    press(started)
                    ui.onNode(hasContentDescription(text(R.string.port)) and hasSetTextAction()).assertTextEquals("5902")
                    ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()
                    assertEquals(0,checks)
                    assertEquals(0,logins)
                    assertNull(shadowOf(activity).nextStartedActivity)
                    ui.onNodeWithContentDescription(text(R.string.back)).performClick()
                    settle()
                    press(activity.getString(R.string.manager_open_viewer,"VNC"))
                    ui.onNode(hasContentDescription(text(R.string.port)) and hasSetTextAction()).assertTextEquals(expectedPort.toString())
                    assertEquals(1,starts)
                    return
                }
                if (retireStarted) {
                    val queued = startedButton.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                    val window = Shadow.extract<ShadowViewRootImpl>(root)
                    window.callWindowFocusChanged(false)
                    settle()
                    window.callWindowFocusChanged(true)
                    settle()
                    startedButton.assertDoesNotExist()
                    ui.runOnIdle { queued() }
                    settle()
                    ui.onNodeWithText(reported,substring = true).assertIsDisplayed()
                    assertNull(shadowOf(activity).nextStartedActivity)
                }
                ui.onNodeWithContentDescription(text(R.string.back)).assertIsDisplayed().performClick()
                settle()
                tab(R.string.manager_history)
                ui.onNodeWithText(text(R.string.manager_vnc_start_this_visit)).assertIsDisplayed()
                val badge = if (confirmed) R.string.manager_history_observed else R.string.manager_history_unconfirmed
                val otherBadge = if (confirmed) R.string.manager_history_unconfirmed else R.string.manager_history_observed
                ui.onNodeWithText(text(badge)).assertIsDisplayed()
                ui.onNodeWithText(text(otherBadge)).assertDoesNotExist()
                val historyResult = if (confirmed) R.string.manager_vnc_start_confirmed else R.string.manager_vnc_start_unconfirmed
                val otherResult = if (confirmed) R.string.manager_vnc_start_unconfirmed else R.string.manager_vnc_start_confirmed
                ui.onNodeWithText(text(historyResult)).assertIsDisplayed()
                ui.onNodeWithText(text(otherResult)).assertDoesNotExist()
                ui.onNodeWithText(activity.getString(R.string.manager_port,5902)).assertIsDisplayed()
                assertEquals(0,reads)
                assertEquals(0,picker.launches)
                assertNull(shadowOf(activity).nextStartedActivity)
                if (export != null) {
                    val label = text(R.string.manager_vnc_export)
                    press(label)
                    press(label)
                    assertEquals(1,picker.launches)
                    val intent = checkNotNull(picker.intent)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT,intent.action)
                    assertEquals("text/plain",intent.type)
                    assertEquals("tiger-vnc-start-report.txt",intent.getStringExtra(Intent.EXTRA_TITLE))
                    assertEquals(setOf(Intent.EXTRA_TITLE),intent.extras?.keySet())
                    ui.runOnIdle { assertTrue(picker.dispatchResult(picker.code,Activity.RESULT_CANCELED,null)) }
                    press(label)
                    assertEquals(2,picker.launches)

                    owner.pause().stop()
                    assertNull(route?.session)
                    if (export == ExportCase.Locked) assertTrue(vault.beginClose(ticket))
                    owner.restart().start().resume().visible()
                    settle()
                    if (export == ExportCase.Replaced) {
                        val replacement = object : Session(NoHandle) {
                            override fun connected() = true
                            override fun retire() = Unit
                            override suspend fun summary() = Summary("New fixture",1uL,null,null,1uL)
                        }
                        ui.runOnIdle {
                            val saved = checkNotNull(route)
                            auth.launch { saved.load(unlocked = true) { _,_ -> replacement } }
                        }
                        ui.waitUntil(5_000) { route?.session === replacement }
                    }
                    val uri = Uri.parse("content://fixture.test/vnc-start-report")
                    val bytes = ByteArrayOutputStream()
                    val opened = AtomicInteger()
                    shadowOf(activity.contentResolver).registerOutputStreamSupplier(uri) {
                        opened.incrementAndGet()
                        bytes
                    }
                    ui.runOnIdle { assertTrue(picker.dispatchResult(picker.code,Activity.RESULT_OK,Intent().setData(uri))) }
                    if (export == ExportCase.Return) {
                        val expected = listOf(text(R.string.manager_vnc_report_title),
                            activity.getString(R.string.manager_vnc_report_port,5902),
                            text(historyResult),text(R.string.manager_vnc_report_limits), "")
                            .joinToString("\n")
                        ui.waitUntil(5_000) { bytes.size() >= expected.toByteArray().size }
                        assertEquals(expected,bytes.toString("UTF-8"))
                        assertEquals(1,opened.get())
                    } else {
                        ui.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == text(R.string.document_write_error) }
                        assertEquals(0,opened.get())
                    }
                    assertEquals(1,starts)
                    assertEquals(0,reads)
                    assertEquals(2,picker.launches)
                }
                return
            }
            assertEquals(0,checks)
            press(text(R.string.manager_transport_title))
            if (rdp) {
                assertEquals(0,checks)
                val fingerprint = ui.onNode(hasContentDescription(text(R.string.rdp_sha256)) and hasSetTextAction())
                fingerprint.performScrollTo().performTextReplacement("A1".repeat(32))
                press(text(R.string.manager_transport_confirm_pin))
            }
            val transport = text(when {
                transportUnavailable -> R.string.manager_transport_failed
                rdp -> R.string.manager_transport_rdp_ok
                else -> R.string.manager_transport_vnc_ok
            })
            ui.waitUntil(5_000) { ui.onAllNodesWithText(transport).fetchSemanticsNodes().isNotEmpty() }
            val summary = text(if (transportUnavailable) R.string.manager_summary_unavailable else R.string.manager_summary_matched)
            ui.onNodeWithText(summary).performScrollTo().assertIsDisplayed()
            assertEquals(1,checks)
            assertEquals(0,logins)
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()

            if (login) {
                val passwordSemantics = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)
                val passwordField = ui.onNode(hasContentDescription(text(R.string.vnc_password)) and
                    hasSetTextAction() and passwordSemantics)
                press(text(R.string.manager_vnc_login_test_title))
                passwordField.performScrollTo().assertIsDisplayed()
                ui.onNode(hasText(text(R.string.manager_vnc_login_test_confirm)) and hasClickAction()).assertIsNotEnabled()
                passwordField.performTextInput("one-pass")
                assertEquals(0,logins)
                ui.onNode(hasText("one-pass") and !passwordSemantics).assertDoesNotExist()
                press(text(R.string.manager_vnc_login_test_confirm))
                ui.onNodeWithText(text(R.string.manager_vnc_login_test_ok)).performScrollTo().assertIsDisplayed()
                if (transportUnavailable) {
                    ui.onNodeWithText(summary).performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText(text(R.string.manager_summary_matched)).assertDoesNotExist()
                }
                assertEquals(1,checks)
                assertEquals(1,logins)
                assertArrayEquals(ByteArray(8),borrowedPassword)
                passwordField.assertDoesNotExist()
                ui.onNodeWithText(text(R.string.vnc_private)).assertDoesNotExist()

                press(text(R.string.manager_vnc_login_test_title))
                passwordField.performScrollTo().performTextInput("one-pass")
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(false)
                settle()
                passwordField.assertDoesNotExist()
                assertEquals(1,logins)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                settle()
                press(text(R.string.manager_vnc_login_test_title))
                val confirm = ui.onNode(hasText(text(R.string.manager_vnc_login_test_confirm)) and hasClickAction())
                fun tabNode(id: Int) = ui.onNode(hasText(text(id)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
                fun queuedConfirm(): () -> Boolean {
                    confirm.assertIsNotEnabled()
                    passwordField.performScrollTo().performTextInput("one-pass")
                    settle()
                    return confirm.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                }

                val oldConfirm = queuedConfirm()
                val hostTab = tabNode(R.string.manager_host)
                val openHost = hostTab.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                ui.runOnIdle { openHost(); oldConfirm() }
                settle()
                hostTab.assertIsSelected()
                assertEquals(1,logins)
                passwordField.assertDoesNotExist()

                tab(R.string.manager_status)
                press(text(R.string.manager_vnc_login_test_title))
                val previousVisit = queuedConfirm()
                val statusTab = tabNode(R.string.manager_status)
                val leaveStatus = hostTab.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                val openStatus = statusTab.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                ui.runOnIdle { leaveStatus(); openStatus(); previousVisit() }
                settle()
                statusTab.assertIsSelected()
                assertEquals(1,logins)
                passwordField.assertDoesNotExist()

                val waitForResult = CompletableDeferred<Unit>()
                ui.runOnIdle { blockedLogin = waitForResult }
                val startAgain = text(R.string.manager_vnc_login_test_title)
                val working = text(R.string.manager_vnc_login_test_working)
                press(startAgain)
                confirm.assertIsNotEnabled()
                passwordField.performScrollTo().performTextInput("one-pass")
                press(text(R.string.manager_vnc_login_test_confirm))
                ui.waitUntil(5_000) { logins == 2 }
                ui.onNodeWithText(working).assertExists()
                val window = Shadow.extract<ShadowViewRootImpl>(root)
                window.callWindowFocusChanged(false)
                settle()
                window.callWindowFocusChanged(true)
                settle()
                ui.onNode(hasText(startAgain) and hasClickAction()).assertIsEnabled()
                ui.onNodeWithText(working).assertDoesNotExist()

                ui.runOnIdle { waitForResult.complete(Unit) }
                settle()
                ui.waitUntil(5_000) { borrowedPassword?.all { it == 0.toByte() } == true }
                ui.onNodeWithText(text(R.string.manager_vnc_login_test_ok)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.manager_vnc_login_test_failed)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.vnc_private)).assertDoesNotExist()
                passwordField.assertDoesNotExist()
                assertEquals(2,logins)
                assertEquals(1,checks)
                return
            }
            ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsEnabled().performClick()
            val headline = text(if (rdp) R.string.manager_service_failed else R.string.manager_observed)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(headline).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(headline).assertIsDisplayed()
            if (!rdp) {
                ui.onNodeWithText(text(R.string.manager_vnc_dpkg_installed)).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText(text(R.string.manager_vnc_state_unknown)).assertIsDisplayed()
                ui.onAllNodesWithText(text(R.string.manager_vnc_dpkg_installed)).assertCountEquals(1)
            } else {
                ui.onNodeWithText(text(R.string.manager_vnc_dpkg)).assertDoesNotExist()
                ui.onNodeWithText(text(R.string.manager_vnc_dpkg_installed)).assertDoesNotExist()
            }
            ui.onNodeWithText(summary).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.manager_summary_not_tested)).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.manager_readonly_hint)).performScrollTo().assertIsDisplayed()
            assertEquals(1,reads)

            tab(R.string.manager_host)
            ui.onNodeWithText("manager.test.invalid:22 · demo").assertIsDisplayed()
            tab(R.string.manager_setup)
            ui.onNodeWithText(text(if (rdp) R.string.manager_provisioning else R.string.manager_vnc_provisioning))
                .assertIsDisplayed()
            if (!rdp) ui.onNodeWithText(text(R.string.manager_xrdp_override_check)).assertDoesNotExist()
            tab(R.string.manager_manual)
            press(text(R.string.manager_manual_verify))
            ui.onNodeWithText(text(R.string.manager_manual_verify_hint)).performScrollTo().assertIsDisplayed()
            tab(R.string.manager_history)
            val visit = if (rdp) R.string.manager_xrdp_history_this_visit else R.string.manager_vnc_start_this_visit
            ui.onNodeWithText(text(visit)).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.manager_no_changes)).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.manager_history_observed)).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.manager_history_unconfirmed)).assertDoesNotExist()
            assertEquals(1,reads)

            tab(R.string.manager_status)
            ui.onNodeWithText(transport).assertDoesNotExist()
            assertEquals(1,checks)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(false)
            settle()
            ui.onNodeWithText(headline).assertDoesNotExist()
            ui.onNodeWithContentDescription(text(R.string.manager_refresh)).assertIsNotEnabled()
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            settle()
            ui.onNodeWithText(headline).assertDoesNotExist()
            assertEquals(1,reads)

            press(activity.getString(R.string.manager_open_viewer,if (rdp) "RDP" else "VNC"))
            ui.onNode(hasContentDescription(text(R.string.port)) and hasSetTextAction()).assertTextEquals(expectedPort.toString())
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertDoesNotExist()
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            heldManagerState?.complete(ManagerReadiness.OTHER_STATE)
            heldUnitFiles?.complete("")
            heldXrdp?.complete(TaskResult("","",1u,false))
            blockedLogin?.complete(Unit)
            auth.cancel()
            try { owner.pause().stop().destroy() }
            finally {
                vault.beginClose(ticket)
                vault.closed(ticket)
                previous?.let { System.setProperty(libraryOverride,it) } ?: System.clearProperty(libraryOverride)
            }
        }
    }
}
