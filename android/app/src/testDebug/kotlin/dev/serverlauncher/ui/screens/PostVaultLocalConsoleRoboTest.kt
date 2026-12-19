package dev.serverlauncher.ui.screens

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.ShellResult
import dev.serverlauncher.data.ShellState
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.localPtyMessage
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.Workspaces

/** Reject every platform service in the fixture, even if a fallback erroneously runs. */
class ConsoleFixtureApplication : Application() {
    var serviceCalls = 0
    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        serviceCalls++
        return false
    }
    override fun bindIsolatedService(service: Intent, flags: Int, name: String, executor: Executor,
                                     conn: ServiceConnection): Boolean {
        serviceCalls++
        return false
    }
    override fun startService(service: Intent): ComponentName? {
        serviceCalls++
        return null
    }
    override fun startForegroundService(service: Intent): ComponentName? {
        serviceCalls++
        return null
    }
}

/** Ordinary post-vault app navigation; no subprocess, real vault file, or actual isolated UID. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi", application = ConsoleFixtureApplication::class)
@OptIn(ExperimentalTestApi::class)
class PostVaultLocalConsoleRoboTest {
    @get:Rule val ui = createEmptyComposeRule(effectContext = StandardTestDispatcher())
    private val property = "uniffi.component.server_launcher_core.libraryOverride"
    private var previous: String? = null
    private lateinit var host: ActivityController<FragmentActivity>
    private val activity get() = host.get()
    private val owners = VaultLease.owners
    private var ticket = 0L
    private val lines = mutableListOf<String>()
    private val held = mutableListOf<Continuation<ShellResult>?>()
    private val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }
    private val clipboard get() = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
    private val output = "isolated fixture result"
    private val staleOutput = "late fixture must not appear"

    @Before fun setup() {
        previous = System.getProperty(property)
        val path = System.getenv("LAUNCHER_HOST_CORE")
        Assume.assumeTrue("Optional host library for the Shell activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        System.setProperty(property,library.absolutePath)
        ticket = owners.claim(owners.state.value)
        check(ticket != 0L)
        host = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        activity.enableEdgeToEdge()
        clipboard.setPrimaryClip(ClipData.newPlainText("fixture","unchanged clipboard"))
        val initial = Workspaces(hosts = emptyList(),active = "phone",recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = emptyMap())
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        val fake: suspend (String) -> ShellResult = { line ->
            // Do not cooperate with cancellation: a closed owner can still receive a late callback.
            suspendCoroutine { continuation -> lines += line; held += continuation }
        }
        activity.setContent {
            CompositionLocalProvider(LocalLocalConsoleRunner provides fake) {
                val lease = owners.state.collectAsState().value
                if (lease.phase == VaultOwners.Phase.Open) key(lease.id) {
                    Shell(emptyList(),linked = false,initial = initial,preferences = preferences)
                } else Text("Fixture vault is closed")
            }
        }
        settle()
        focusActivity()
    }

    @After fun cleanup() {
        try {
            if (::host.isInitialized) {
                ui.runOnUiThread {
                    host.pause().stop().destroy()
                    held.toList().forEachIndexed { index,callback -> if (callback != null) finish(index,null) }
                }
                shadowOf(Looper.getMainLooper()).idle()
            }
            if (ticket != 0L) {
                if (owners.current(ticket)) check(owners.beginClose(ticket))
                check(owners.closed(ticket))
            }
        } finally {
            previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
        }
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        ui.mainClock.advanceTimeBy(800)
        ui.waitForIdle()
    }
    private fun focusActivity() {
        val root = checkNotNull(activity.window.decorView.parent)
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        settle()
    }
    private fun dialogAction(label: String) =
        ui.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))
    private fun tapDialog(label: String) {
        dialogAction(label).assertIsEnabled().performClick()
        settle()
    }
    private fun marker(text: String) = ui.onNodeWithText(text,substring = true)
    private fun openConsole(fromHome: Boolean = true) {
        if (fromHome) {
            val phone = activity.getString(R.string.phone)
            ui.onNode(hasText(phone) and hasClickAction() and visible).assertIsDisplayed().performClick()
            settle()
            ui.onNode(hasText(phone) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        }
        ui.onNodeWithText("Android shell").assertDoesNotExist()
        ui.onNode(hasText("Android command console") and hasClickAction()).performScrollTo()
            .assertIsDisplayed().performClick()
        settle()
        viewerWindowFocus(true)
        settle()
        assertTrue(checkNotNull(ShadowDialog.getLatestDialog()?.window).attributes.flags and FLAG_SECURE != 0)
    }
    private val field get() = ui.onNodeWithContentDescription("Android command")
    private fun approveAction(): () -> Boolean {
        field.performTextReplacement("id")
        return reviewDraft("id")
    }
    private fun reviewDraft(exact: String): () -> Boolean {
        tapDialog(activity.getString(R.string.review))
        ui.onNodeWithText(activity.getString(R.string.local_console_review)).assertIsDisplayed()
        ui.onNode(hasText(exact) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        return dialogAction(activity.getString(R.string.once)).assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    }
    private fun start(): () -> Boolean {
        val before = lines.size
        val approved = approveAction()
        assertEquals(before,lines.size)
        ui.runOnIdle { approved(); approved() }
        settle()
        assertEquals(before + 1,lines.size)
        assertEquals("id",lines.last())
        return approved
    }
    private fun finish(index: Int, output: String?) = finish(index,
        if (output == null) ShellResult(ShellState.Unavailable) else ShellResult(ShellState.Finished,output,0))

    private fun finish(index: Int, result: ShellResult) {
        val pending = checkNotNull(held[index])
        held[index] = null
        pending.resume(result)
    }
    private fun goHome() {
        ui.onNode(hasContentDescription(activity.getString(R.string.back)) and hasClickAction() and visible)
            .performClick()
        settle()
        ui.onNode(hasText(activity.getString(R.string.app_name)) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
    }
    private fun verifyNoShareOrFallback() {
        assertEquals("unchanged clipboard",clipboard.primaryClip?.getItemAt(0)?.text)
        assertEquals(0,(activity.application as ConsoleFixtureApplication).serviceCalls)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertNull(shadowOf(activity).nextStartedService)
    }

    @Test fun reviewedCommandRunsOnceAndKeepsOutputOnlyInThisConsole() {
        openConsole()
        for (invalid in listOf("id; pwd","fixture-unknown")) {
            field.performTextReplacement(invalid)
            dialogAction("Review").assertIsNotEnabled()
            assertTrue(lines.isEmpty())
        }
        val canceled = approveAction()
        tapDialog("Cancel")
        ui.runOnIdle { canceled() }
        assertTrue(lines.isEmpty())
        start()
        ui.runOnIdle { finish(0,output) }
        settle()
        marker(output).assertIsDisplayed()
        ui.onNode(hasText("Copy",substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
            .assertDoesNotExist()
        tapDialog("Close")
        marker(output).assertDoesNotExist()
        goHome()
        openConsole()
        marker(output).assertDoesNotExist()
        start()
        ui.runOnIdle { finish(1,null) }
        settle()
        ui.onNodeWithText("unavailable",substring = true,ignoreCase = true).assertIsDisplayed()
        assertEquals(listOf("id","id"),lines)
        verifyNoShareOrFallback()
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h520dp-port-mdpi")
    fun phoneDiagnosticChoicesOnlyFillTheDraftUntilEachExplicitReview() {
        openConsole()
        val pipe = R.string.local_console_pipe to "pipe-check"
        val pty = R.string.local_console_pty to "pty-check"
        fun choose(option: Pair<Int,String>) {
            val (label,exact) = option
            val before = lines.toList()
            val text = activity.getString(label)
            ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
                .performScrollToNode(hasText(text) and hasClickAction())
            dialogAction(text).assertIsDisplayed().assertIsEnabled().performClick()
            settle()
            field.assertTextEquals(exact)
            dialogAction(activity.getString(R.string.once)).assertDoesNotExist()
            assertEquals(before,lines)
        }

        choose(pipe)
        val canceled = reviewDraft(pipe.second)
        tapDialog(activity.getString(R.string.cancel_run))
        ui.runOnIdle { canceled() }
        assertTrue(lines.isEmpty())

        choose(pty)
        val retired = reviewDraft(pty.second)
        viewerWindowFocus(false)
        settle()
        assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
        ui.runOnIdle { retired() }
        assertTrue(lines.isEmpty())
        field.assertDoesNotExist()

        focusActivity()
        openConsole(fromHome = false)
        dialogAction(activity.getString(R.string.review)).assertIsNotEnabled()
        listOf(pipe,pty).forEachIndexed { index, option ->
            choose(option)
            val approved = reviewDraft(option.second)
            assertEquals(index,lines.size)
            ui.runOnIdle { approved(); approved() }
            settle()
            assertEquals(index + 1,lines.size)
            assertEquals(option.second,lines.last())
            val expected = if (option == pipe) ShellResult(ShellState.Finished,
                "The isolated Android shell received two test inputs and returned the expected response over pipes. No interactive shell was opened.",0)
            else ShellResult(ShellState.Finished,localPtyMessage(2),1)
            ui.runOnIdle { finish(index,expected) }
            settle()
            ui.onNodeWithText(activity.getString(R.string.local_console_output)).assertIsDisplayed()
            marker(expected.text).assertIsDisplayed()
            ui.onNodeWithText(activity.getString(R.string.local_console_exit,expected.exitCode)).assertIsDisplayed()
            assertEquals(index + 1,lines.size)
        }
        assertEquals(listOf(pipe.second,pty.second),lines)
        verifyNoShareOrFallback()
    }

    @Test fun reviewedPtyCheckDistinguishesNativeLinkageFromNoServiceReply() {
        openConsole()
        val native = R.string.local_console_pty_native_unavailable
        val timeout = R.string.local_console_reply_timeout
        listOf(ShellState.PtyNativeUnavailable to native,ShellState.ResponseDeadline to timeout)
            .forEachIndexed { index, (state,label) ->
                field.performTextReplacement("pty-check")
                val approve = reviewDraft("pty-check")
                assertEquals(index,lines.size)
                ui.runOnIdle { approve(); approve() }
                settle()
                assertEquals(List(index + 1) { "pty-check" },lines)
                ui.runOnIdle { finish(index,ShellResult(state)) }
                settle()
                marker(activity.getString(label)).assertIsDisplayed()
                marker(activity.getString(if (label == native) timeout else native)).assertDoesNotExist()
                marker(activity.getString(R.string.local_console_tool_unavailable)).assertDoesNotExist()
            }
        verifyNoShareOrFallback()
    }

    @Test fun waitingTimedOutStoppedAndEmptyResultAreDistinctAfterIdReview() {
        openConsole()
        start()
        marker("Waiting for the isolated command").assertIsDisplayed()
        ui.runOnIdle { finish(0,ShellResult(ShellState.ToolDeadline)) }
        settle()
        marker("Stopping it was requested").assertIsDisplayed()

        start()
        tapDialog("Stop waiting")
        marker("Stopped waiting. Cleanup was requested.").assertIsDisplayed()
        ui.runOnIdle { finish(1,output) }
        settle()
        marker(output).assertDoesNotExist()

        start()
        ui.runOnIdle { finish(2,ShellResult(ShellState.Finished,exitCode = 0)) }
        settle()
        ui.onNodeWithText("Exit 0").assertIsDisplayed()
        ui.onNodeWithText("This command returned no output.").assertIsDisplayed()
        assertEquals(3,lines.size)
        verifyNoShareOrFallback()
    }

    @Test fun oldStopCannotCancelANewerRunInTheSameFocusedConsole() {
        openConsole()
        start()
        val stop = activity.getString(R.string.local_console_stop)
        val staleStop = dialogAction(stop).assertIsDisplayed().assertIsEnabled()
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle { finish(0,"first fixture result") }
        settle()
        marker("first fixture result").assertIsDisplayed()

        val second = approveAction()
        ui.runOnIdle {
            second()
            // Deliver the old action after admission but before recomposition.
            staleStop()
        }
        settle()
        marker("Waiting for the isolated command").assertIsDisplayed()
        ui.runOnIdle { staleStop() }
        settle()
        marker("Waiting for the isolated command").assertIsDisplayed()
        marker("Stopped waiting. Cleanup was requested.").assertDoesNotExist()
        ui.runOnIdle { finish(1,output) }
        settle()
        marker(output).assertIsDisplayed()

        start()
        tapDialog(stop)
        marker("Stopped waiting. Cleanup was requested.").assertIsDisplayed()
        ui.runOnIdle { finish(2,staleOutput) }
        settle()
        marker(staleOutput).assertDoesNotExist()
        assertEquals(listOf("id","id","id"),lines)
        verifyNoShareOrFallback()
    }

    @Test fun losingWindowFocusRouteOrVaultOwnerRejectsLateResults() {
        openConsole()
        val focusedApproval = start()
        viewerWindowFocus(false)
        settle()
        assertEquals(Lifecycle.State.RESUMED,activity.lifecycle.currentState)
        focusActivity()
        ui.runOnIdle { finish(0,staleOutput); focusedApproval() }
        settle()
        marker(staleOutput).assertDoesNotExist()
        ui.onNodeWithContentDescription("Android command").assertDoesNotExist()
        assertEquals(1,lines.size)

        openConsole(fromHome = false)
        val routeApproval = start()
        tapDialog("Stop waiting")
        goHome()
        ui.runOnIdle { finish(1,staleOutput); routeApproval() }
        settle()
        marker(staleOutput).assertDoesNotExist()
        assertEquals(2,lines.size)

        openConsole()
        val previousApproval = start()
        ui.runOnIdle { assertTrue(owners.beginClose(ticket)) }
        settle()
        ui.onNodeWithText("Fixture vault is closed").assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(owners.closed(ticket))
            ticket = owners.claim(owners.state.value)
            assertNotEquals(0L,ticket)
            finish(2,staleOutput)
            previousApproval()
        }
        settle()
        focusActivity()
        openConsole()
        marker(staleOutput).assertDoesNotExist()
        assertEquals(3,lines.size)
        verifyNoShareOrFallback()
    }
}
