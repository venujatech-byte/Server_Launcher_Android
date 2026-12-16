package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.HostConfig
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

    private fun actions(connection: Connection?) = Actions(
        go = {}, back = {}, panel = {}, review = {}, workspace = config.id,
        save = { error("Unexpected save") }, delete = {}, unlock = { unlock = it },
        trust = { _, _, _ -> error("Unexpected trust") }, preview = false,
        identity = { error("Unexpected import") }, connection = connection, covered = false,
        recent = emptyList(), record = {}, integration = null, servers = emptyList(),
        saveServer = { _, _, _ -> error("Unexpected save") }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
    )

    private fun press(label: String) {
        ui.onNode(hasClickAction() and hasText(label)).performClick()
        ui.waitForIdle()
    }

    @Test fun addOffersPasswordWithoutAskingForAFileOrSecretBeforeTrust() {
        val a = actions(null)
        // Model the content area of a small phone, then the remaining height with the IME open.
        var keyboard by mutableStateOf(false)
        owner.get().setContent { LauncherTheme {
            Box(Modifier.size(320.dp, if (keyboard) 268.dp else 480.dp)) { General(a, null, false) }
        } }
        ui.onNodeWithText("Password").assertIsDisplayed().performClick()
        ui.onNodeWithText("Password").assertIsSelected()
        ui.runOnIdle { keyboard = true }
        ui.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("demo.invalid")
        ui.onNodeWithText("Verify host").assertIsDisplayed()
        ui.onNodeWithText("Import a single-line password file").assertDoesNotExist()
        field.assertDoesNotExist()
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
