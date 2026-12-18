package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Identity

/** Synthetic credentials and vault lease only. No native vault open, SSH or sudo calls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
class SudoPasswordEditorRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var activity: ActivityController<FragmentActivity>
    private val owner = VaultLease.owners
    private var ticket = 0L
    private val pin = "SHA256:" + "A".repeat(43)
    private val config = HostConfig("sudo-fixture","Saved SSH host","sudo.test.invalid",
        2222u,"demo","",true,false,30u,false)
    private val pinPrompt = hasText(pin) and hasAnyAncestor(isDialog())
    private val password get() = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    private val reads = AtomicInteger()
    private val stored = AtomicBoolean()
    private val writes = mutableListOf<Pair<Boolean,ByteArray?>>()

    @Before fun setup() {
        ticket = owner.claim(owner.state.value).also { check(it != 0L) }
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
    }

    @After fun close() {
        try { if (::activity.isInitialized) activity.pause().stop().destroy() }
        finally { owner.beginClose(ticket); owner.closed(ticket) }
    }

    private fun host(passwordAuth: Boolean) = Host(config.id,config.name,"Linux","",false,
        Remote(config.address,config.port.toInt(),config.user,"","","",true,"",pin),
        config.copy(passwordAuth = passwordAuth),Identity(null,null,passwordAuth))

    private fun actions(host: Host) = Actions(
        go = { error("unexpected navigation") }, back = {}, panel = {}, review = { error("unexpected privilege review") },
        workspace = host.id, save = { error("unexpected SSH change") }, delete = {},
        unlock = { error("unexpected device prompt") }, trust = { _,_,_ -> error("unexpected trust change") },
        preview = false, identity = { error("unexpected SSH credential change") }, connection = Connection(host),
        covered = false, recent = emptyList(), record = {}, integration = null, servers = emptyList(),
        saveServer = { _,_,_ -> error("unexpected save") }, openServer = {},
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {},
        writeCredential = { change -> change(); true }
    )

    private fun text(id: Int) = activity.get().getString(id)
    private fun focusPage() {
        val root = checkNotNull(activity.get().window.decorView.parent)
        Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun mount(passwordAuth: Boolean, realEditor: Boolean = false) {
        val host = host(passwordAuth)
        val a = actions(host)
        activity.get().setContent {
            LauncherTheme {
                key(passwordAuth,realEditor) {
                    if (realEditor) General(a,host,false)
                    else Column {
                        SudoPasswordEditor(a,host,
                            remembered = { target, key ->
                                assertEquals(host.config,target)
                                assertEquals(pin,key)
                                reads.incrementAndGet()
                                stored.get()
                            },
                            store = { target, key, bytes, expected ->
                                assertEquals(host.config,target)
                                assertEquals(pin,key)
                                assertEquals(stored.get(),expected)
                                if (bytes != null) {
                                    val known = if (expected) "replacement-fixture" else "  initial-fixture  "
                                    assertArrayEquals(known.toByteArray(),bytes)
                                }
                                writes += Pair(expected,bytes)
                                stored.set(bytes != null)
                            })
                    }
                }
            }
        }
        ui.waitForIdle()
        focusPage()
    }

    private fun press(id: Int, insideDialog: Boolean = false) {
        val title = hasClickAction() and hasText(text(id))
        val control = ui.onNode(if (insideDialog) title and hasAnyAncestor(isDialog()) else title)
        if (!control.isDisplayed()) control.performScrollTo()
        control.assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitForIdle()
    }

    private fun review() {
        focusPage()
        press(R.string.sudo_password_manage)
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(pinPrompt).fetchSemanticsNodes().isNotEmpty()
        }
        viewerWindowFocus(true)
        ui.onNode(pinPrompt).assertIsDisplayed()
        ui.onNode(hasText("sudo.test.invalid:2222 · demo") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test fun bothVerifiedAuthModesReachSudoOnlyThroughTheSshEditor() {
        for (mode in listOf(false,true)) {
            mount(mode,realEditor = true)
            ui.onNodeWithText(text(R.string.sudo_password_manage)).assertDoesNotExist()
            press(R.string.ssh)
            ui.onNodeWithText(text(R.string.sudo_password_manage)).performScrollTo().assertIsDisplayed()
            password.assertDoesNotExist()
        }
        assertEquals(0,reads.get())
        assertTrue(writes.isEmpty())
    }

    @Test fun saveReplaceAndForgetRequireSeparateReviewAndWipeSubmittedBytes() {
        mount(false)
        assertEquals(0,reads.get())
        review()
        password.assertDoesNotExist()
        press(R.string.sudo_password_remember,insideDialog = true)
        password.performScrollTo().assertIsDisplayed().performTextInput("discard")
        ui.onNode(hasText("discard") and !SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .assertDoesNotExist()
        press(R.string.cancel_run,insideDialog = true)
        assertTrue(writes.isEmpty())

        review()
        password.assertDoesNotExist()
        press(R.string.sudo_password_remember,insideDialog = true)
        password.performScrollTo().assertIsDisplayed().assertTextEquals("").performTextInput("  initial-fixture  ")
        assertTrue(writes.isEmpty())
        press(R.string.sudo_password_save,insideDialog = true)
        assertEquals(1,writes.size)
        assertFalse(writes[0].first)
        assertTrue(checkNotNull(writes[0].second).all { it == 0.toByte() })

        review()
        password.performScrollTo().assertIsDisplayed().assertTextEquals("").performTextInput("replacement-fixture")
        press(R.string.sudo_password_replace,insideDialog = true)
        assertEquals(2,writes.size)
        assertTrue(writes[1].first)
        assertTrue(checkNotNull(writes[1].second).all { it == 0.toByte() })

        review()
        press(R.string.sudo_password_remember,insideDialog = true)
        password.assertDoesNotExist()
        assertEquals(2,writes.size)
        press(R.string.sudo_password_confirm_forget,insideDialog = true)
        assertEquals(3,writes.size)
        assertEquals(true to null,writes[2])
        assertFalse(stored.get())
    }

    @Test fun focusLossAndVaultRetirementNeverCommitPendingInput() {
        mount(true)
        review()
        password.assertDoesNotExist()
        press(R.string.sudo_password_remember,insideDialog = true)
        password.performScrollTo().assertIsDisplayed().performTextInput("discard")
        viewerWindowFocus(false)
        ui.waitForIdle()
        password.assertDoesNotExist()
        assertTrue(writes.isEmpty())

        review()
        password.assertDoesNotExist()
        press(R.string.sudo_password_remember,insideDialog = true)
        password.performScrollTo().assertIsDisplayed().assertTextEquals("").performTextInput("discard-again")
        ui.runOnIdle { assertTrue(owner.beginClose(ticket)) }
        ui.waitForIdle()
        password.assertDoesNotExist()
        ui.onNodeWithText(text(R.string.sudo_password_manage)).assertDoesNotExist()
        assertTrue(writes.isEmpty())
    }
}
