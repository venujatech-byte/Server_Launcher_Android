package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.HostKey
import uniffi.server_launcher_core.Inspection
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.Summary

/** Synthetic identities only. No JNI credentials, file provider, socket or biometric API. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h720dp-port-mdpi")
class SshPasswordRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private val pin = "SHA256:" + "A".repeat(43)
    private val config = HostConfig("fixture", "Fixture", "test.invalid", 22u, "demo", "", true, true, 30u, true)
    private val info = Remote(config.address, 22, config.user, "", "", "", false, "", pin)
    private val host = Host(config.id, config.name, "Linux", "", false, info, config)
    private val field get() = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    private var unlock: (() -> Unit)? = null

    @Before fun setup() { owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible() }
    @After fun close() { owner.pause().stop().destroy() }

    private fun actions(connection: Connection?,
                        writeCredential: (suspend (() -> Unit) -> Boolean)? = null,
                        identity: (() -> Unit) -> Unit = { error("Unexpected import") },
                        saveTrust: (Inspection,Boolean,Boolean) -> Unit = { _,_,_ -> error("Unexpected trust") }) = Actions(
        go = {}, back = {}, panel = {}, review = {}, workspace = config.id,
        save = { error("Unexpected save") }, delete = {}, unlock = { unlock = it },
        trust = saveTrust, preview = false,
        identity = identity, connection = connection, covered = false,
        recent = emptyList(), record = {}, integration = null, servers = emptyList(),
        saveServer = { _, _, _ -> error("Unexpected save") }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}, writeCredential = writeCredential
    )

    private fun press(label: String) {
        val button = ui.onNode(hasClickAction() and hasText(label))
        if (!button.isDisplayed()) button.performScrollTo()
        button.assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitForIdle()
    }

    private fun tab(label: String) = ui.onNode(hasText(label) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun selectTab(label: String) {
        tab(label).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitForIdle()
        tab(label).assertIsSelected()
    }

    private fun enter(label: String, text: String) {
        ui.onNode(hasContentDescription(label) and hasSetTextAction())
            .performScrollTo().assertIsDisplayed().performTextReplacement(text)
    }

    @Test fun addOffersPasswordWithoutAskingForAFileOrSecretBeforeTrust() {
        val a = actions(null)
        // Model the content area of a small phone, then the remaining height with the IME open.
        var keyboard by mutableStateOf(false)
        owner.get().setContent { LauncherTheme {
            Box(Modifier.size(320.dp, if (keyboard) 268.dp else 480.dp)) { General(a, null, false) }
        } }
        tab("General").assertIsSelected()
        tab("Password").assertDoesNotExist()
        ui.runOnIdle { keyboard = true }
        enter("Host", "demo.invalid")
        selectTab("SSH")
        selectTab("Password")
        ui.onNodeWithText("Verify host").assertIsDisplayed()
        ui.onNodeWithText("Import a single-line password file").assertDoesNotExist()
        field.assertDoesNotExist()
    }

    @Test fun addThroughTrustToPassword() = addAndVerify(password = true)
    @Test fun addThroughTrustToTailscale() = addAndVerify(password = false)

    @Test @Config(fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun compactAddThroughTrustToPassword() = addAndVerify(password = true, compact = true)

    @Test @Config(fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun compactAddThroughTrustToExplicitTailscaleReview() = addAndVerify(password = false, compact = true)

    @Test @Config(fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun compactTrustCanScrollToTheLastFingerprintLine() {
        val address = List(4) { "a".repeat(60) }.joinToString(".") + ".invalid"
        val key = HostKey(pin, "ssh-ed25519", null, 7uL)
        val a = actions(null)
        owner.get().setContent { LauncherTheme {
            Trust(a, "Fixture", address, 22, "demo", pin, key)
        } }
        press("Trust & save")
        ui.onNodeWithText("I verified the fingerprint").assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        val body = ui.onNodeWithText(pin, substring = true, useUnmergedTree = true)
        body.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val text = layouts.single()
        assertFalse(text.hasVisualOverflow)
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, text.size.height.toFloat()) }
        ui.waitForIdle()
        val scroll = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(scroll.maxValue() > 0f)
        assertEquals(scroll.maxValue(), scroll.value(), 1f)
    }

    private fun addAndVerify(password: Boolean, compact: Boolean = false) {
        val target = config.copy(address = "staging-server-protected-lab-client.shared-computer-eng-integration.tailnet.invalid")
        val remote = info.copy(address = target.address)
        var attempts = 0
        var launches = 0
        var refusal: RemoteException? = null
        val blocked = object : ContextWrapper(owner.get()) {
            override fun startActivity(intent: Intent) {
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals("login.tailscale.com", intent.data?.host)
                launches++
                if (compact) throw ActivityNotFoundException() else throw SecurityException()
            }
        }
        var draft: HostConfig? = null
        var route by mutableStateOf<Connection?>(null)
        var keyboard by mutableStateOf(false)
        val inspection = object : Inspection(NoHandle) {
            override fun keyInfo() = HostKey(pin, "ssh-ed25519", null, 7uL)
        }
        val add = actions(null) { key, replace, unlock ->
            assertSame(inspection, key)
            assertFalse(replace || unlock)
            val profile = checkNotNull(draft).copy(id = config.id)
            assertTrue(showHostAfterSave(Page.Add, profile))
            route = Connection(host.copy(config = profile, info = remote))
        }
        owner.get().setContent { LauncherTheme {
            // Reserve system/navigation bars and simulate the remaining height above the IME.
            val height = if (compact) (if (keyboard) 184 else 384) else (if (keyboard) 380 else 624)
            Box(Modifier.size(if (compact) 320.dp else 360.dp, height.dp)) {
                val active = route
                if (active == null) {
                    val scope = rememberCoroutineScope()
                    val test = remember { Check(scope) { draft = it; inspection } }
                    General(add, null, false, test)
                } else CompositionLocalProvider(LocalContext provides blocked) {
                    Overview(actions(active), active.host, remote) { _, _, check ->
                        attempts++
                        refusal?.let { throw it }
                        check.requireLogin("0123456789ab")
                        awaitCancellation()
                    }
                }
            }
        } }
        val method = if (password) "Password" else "Tailscale"
        tab("General").assertIsSelected()
        tab(method).assertDoesNotExist()
        ui.runOnIdle { keyboard = true }
        enter("Display name", config.name)
        enter("Host", target.address)
        enter("User", config.user)
        selectTab("SSH")
        selectTab(method)
        if (!password) {
            selectTab("General")
            enter("Port", "2200")
            ui.onNodeWithText("Tailscale SSH needs port 22.").assertIsDisplayed()
            ui.onNodeWithText("Verify host").assertIsNotEnabled()
            ui.onNodeWithText("Save host").assertDoesNotExist()
            enter("Port", "22")
            selectTab("SSH")
            tab(method).assertIsSelected()
        }
        ui.onNodeWithText("Import a single-line password file").assertDoesNotExist()
        field.assertDoesNotExist()
        ui.onNodeWithText("Verify host").assertIsDisplayed().assertIsEnabled().performClick()
        ui.runOnIdle { keyboard = false }
        assertEquals(target.copy(id = "", unlock = false, passwordAuth = password), draft)
        assertNull(route)
        press("Trust & save")
        ui.onNodeWithText(pin, substring = true).assertIsDisplayed()
        ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
        assertNull(route)
        press("Trust & save")
        press("I verified the fingerprint")
        val active = checkNotNull(route)
        assertNull(active.host.identity)
        assertNull(active.session)
        assertEquals(0, attempts)
        if (password) {
            press("Enter SSH password")
            field.performScrollTo().assertIsDisplayed().performTextInput("discard")
            press("Cancel")
            press("Enter SSH password")
            field.assertTextEquals("")
            ui.onNodeWithText("Connect once").assertIsNotEnabled()
        } else checkTailscaleRefusals(active) { refusal = it }
        assertEquals(if (password) 0 else 2, launches)
        assertEquals(if (password) 0 else 4, attempts)
    }

    private fun checkTailscaleRefusals(active: Connection, next: (RemoteException?) -> Unit) {
        ui.onNodeWithText("Set up SSH key").assertIsDisplayed()
        fun start(error: RemoteException? = null, focused: Boolean = true) {
            next(error)
            press("Use Tailscale SSH")
            field.assertDoesNotExist()
            viewerWindowFocus(focused)
            press("Connect with Tailscale")
        }
        fun dismiss(message: Int) {
            ui.onNode(hasText(owner.get().getString(message)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            press("Back")
            assertFalse(active.busy)
            assertNull(active.session)
        }
        start(focused = false)
        press("Cancel")
        start()
        val failed = ui.onNode(hasText(owner.get().getString(R.string.tail_no_browser)) and hasAnyAncestor(isDialog()))
        failed.performScrollTo().assertIsDisplayed()
        press("Open Tailscale login")
        failed.performScrollTo().assertIsDisplayed()
        press("Cancel")
        start(RemoteException.Offline())
        dismiss(R.string.tail_unreachable)
        start(RemoteException.Trust())
        assertEquals(R.string.trust_needed, active.error)
        ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
        ui.onNodeWithText("Verify host").assertIsDisplayed()
    }

    @Test fun oneTimePasswordCreatesAUsableSessionWithoutSavingTheIdentity() {
        val target = host.copy(config = config.copy(unlock = false))
        val route = Connection(target)
        val a = actions(route)
        var retired = false
        var submitted = byteArrayOf()
        val peer = object : Session(NoHandle) {
            override fun connected() = !retired
            override fun retire() { retired = true }
            override suspend fun summary(): Summary {
                assertTrue(submitted.isNotEmpty() && submitted.all { it == 0.toByte() })
                return Summary("Test OS", 42uL, 1u, 2u, 7uL)
            }
        }
        owner.get().setContent { LauncherTheme {
            val ask = rememberSshPassword(a, true) { profile, fingerprint, secret ->
                assertEquals(target.config, profile)
                assertEquals(pin, fingerprint)
                submitted = secret
                peer
            }
            TextButton(ask) { Text("Prompt") }
        } }
        press("Prompt")
        field.performTextInput("temporary")
        press("Connect once")
        field.assertDoesNotExist()
        assertNull(unlock)
        assertSame(peer, route.session)
        assertEquals("Test OS", route.stats?.os)
        assertNull(route.host.identity)
        ui.runOnIdle { route.close() }
        assertTrue(retired)
        assertNull(route.session)
        press("Prompt")
        field.assertTextEquals("")
    }

    @Test fun onlyExplicitVaultSaveSubmitsAndItWipesThePasswordWithoutConnecting() {
        val target = host.copy(config = config.copy(unlock = false))
        val route = Connection(target)
        val a = actions(route,writeCredential = { action -> action(); true })
        var writes = 0
        var submitted = byteArrayOf()
        owner.get().setContent { LauncherTheme {
            val ask = rememberSshPassword(a,true,save = { profile, fingerprint, bytes ->
                assertEquals(target.config,profile)
                assertEquals(pin,fingerprint)
                assertArrayEquals(" fixture ".toByteArray(),bytes)
                submitted = bytes
                writes++
            }) { _,_,_ -> error("Saving must not connect") }
            TextButton(ask) { Text("Prompt") }
        } }
        press("Prompt")
        field.performTextInput("discard this")
        press("Cancel")
        assertEquals(0,writes)
        press("Prompt")
        field.assertTextEquals("")
        field.performTextInput(" fixture ")
        press("Save in encrypted vault")
        field.assertDoesNotExist()
        assertEquals(1,writes)
        assertNull(route.session)
        assertTrue(submitted.isNotEmpty() && submitted.all { it == 0.toByte() })
    }

    @Test fun forgettingLegacyPasswordIsExplicitEvenWithoutAPinAndDoesNotOpenThePicker() {
        val legacy = host.copy(config = config.copy(strict = false,passwordAuth = false),
            info = info.copy(fingerprint = ""),identity = uniffi.server_launcher_core.Identity(null,null,true))
        var approvals = 0
        val a = actions(Connection(legacy),identity = { approvals++ })
        owner.get().setContent { LauncherTheme { General(a,legacy,startSsh = true) } }
        press("Forget saved SSH password")
        assertEquals(0,approvals)
        press("Cancel")
        assertEquals(0,approvals)
        press("Forget saved SSH password")
        press("Forget password")
        assertEquals(1,approvals)
        ui.onNodeWithText("Import a single-line password file").assertDoesNotExist()
    }

    @Test fun useSavedPasswordPassesTheDisplayedVerifiedRouteWithoutPrompting() {
        val target = host.copy(config = config.copy(unlock = false),
            identity = uniffi.server_launcher_core.Identity(null,null,true))
        var signIns = 0
        val peer = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",42uL,1u,2u,7uL)
        }
        val route = Connection(target, openSaved = { reviewed, fingerprint ->
            assertEquals(target.config, reviewed)
            assertEquals(pin, fingerprint)
            signIns++
            peer
        }, openAutomatic = { _,_,_ -> error("This action must not auto-connect") })
        val a = actions(route)
        owner.get().setContent { LauncherTheme { Overview(a,target,info) } }
        ui.onNodeWithText("Use saved password").assertIsDisplayed()
        ui.onNodeWithText("Enter SSH password").assertIsDisplayed()
        assertEquals(0, signIns)
        field.assertDoesNotExist()
        press("Use saved password")
        assertEquals(1, signIns)
        assertSame(peer,route.session)
        field.assertDoesNotExist()
        ui.runOnIdle { route.close() }
    }

    @Test fun verifiedSessionWithoutOverviewShowsOnlineUntilRetired() {
        val route = Connection(host)
        val peer = object : Session(NoHandle) {
            override fun connected() = true
            override fun retire() = Unit
            override suspend fun summary(): Summary = throw RemoteException.Failed()
        }
        val a = actions(route)
        try {
            runBlocking { route.load(refresh = true, unlocked = true) { _, _ -> peer } }
            assertNull(route.stats)
            owner.get().setContent { LauncherTheme {
                val current = requireNotNull(a.displayHost(host))
                if (current.online) {
                    assertTrue(current.info?.verified == true)
                    assertEquals("–", current.detail)
                    assertEquals("–", current.info?.uptime)
                }
                HostStatus(current)
                Diagnostics(a)
            } }
            ui.onNodeWithText("Online").assertExists()
            ui.onNodeWithText("Connected").assertExists()
            ui.runOnIdle { route.close() }
            ui.onNodeWithText("Not checked").assertExists()
            ui.onNodeWithText("Disconnected").assertExists()
        } finally { route.close() }
    }

    @Test fun missingPinRequiresVerificationInsteadOfSignIn() {
        val target = host.copy(info = info.copy(fingerprint = ""))
        val a = actions(Connection(target))
        owner.get().setContent { LauncherTheme { Overview(a, target, target.info!!) } }
        ui.onNodeWithText("Verify host").assertIsDisplayed()
        ui.onNodeWithText("Enter SSH password").assertDoesNotExist()
        field.assertDoesNotExist()
    }

    @Test fun oneUseSubmissionWipesBytesAndRefusalNeedsANewUnlockAndPassword() {
        val route = Connection(host)
        val a = actions(route)
        var calls = 0
        var bytes = byteArrayOf()
        owner.get().setContent { LauncherTheme {
            val ask = rememberSshPassword(a, true) { profile, fingerprint, secret ->
                assertEquals(config, profile)
                assertEquals(pin, fingerprint)
                assertArrayEquals("  sample ".toByteArray(), secret)
                calls++
                bytes = secret
                throw RemoteException.Denied()
            }
            TextButton(ask) { Text("Prompt") }
        } }
        repeat(2) { attempt ->
            press("Prompt")
            field.assertDoesNotExist()
            ui.runOnIdle { checkNotNull(unlock).invoke(); unlock = null }
            field.assertTextEquals("")
            ui.onNodeWithText("Connect once").assertIsNotEnabled()
            field.performTextInput("  sample ")
            assertEquals(attempt, calls)
            press("Connect once")
            field.assertDoesNotExist()
            assertEquals(R.string.auth_rejected, route.error)
            assertEquals(attempt + 1, calls)
            assertTrue(bytes.isNotEmpty() && bytes.all { it == 0.toByte() })
        }
    }

    @Test fun cancellationPauseAndNavigationDiscardTheInputAndAnyLateApproval() {
        var visible by mutableStateOf(true)
        val a = actions(Connection(host))
        owner.get().setContent { LauncherTheme {
            if (visible) {
                val ask = rememberSshPassword(a, true) { _, _, _ -> error("Unexpected sign-in") }
                TextButton(ask) { Text("Prompt") }
            }
        } }
        fun type() {
            press("Prompt")
            ui.runOnIdle { checkNotNull(unlock).invoke(); unlock = null }
            field.assertTextEquals("").performTextInput("discard")
        }
        type()
        press("Cancel")
        field.assertDoesNotExist()
        type()
        owner.pause().resume()
        field.assertDoesNotExist()
        type()
        ui.runOnIdle { visible = false }
        field.assertDoesNotExist()
        ui.runOnIdle { visible = true }
        press("Prompt")
        ui.runOnIdle { visible = false }
        ui.waitForIdle()
        ui.runOnIdle { visible = true; checkNotNull(unlock).invoke() }
        field.assertDoesNotExist()
    }
}
