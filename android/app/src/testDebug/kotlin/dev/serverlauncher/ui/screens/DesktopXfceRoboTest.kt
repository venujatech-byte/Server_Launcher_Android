package dev.serverlauncher.ui.screens

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.Closeable
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesktopXfceRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : Session(NoHandle) {
        var reads = 0
        var otherReads = 0
        private var pending: Continuation<XfceSessionVisibility>? = null
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Fixture Linux", 0uL, null, null, 1uL)
        override suspend fun listeners(): List<SocketRow> { otherReads++; return emptyList() }
        override suspend fun units(user: Boolean): List<ServiceRow> { otherReads++; return emptyList() }
        override suspend fun xfceSessionVisibility(): XfceSessionVisibility {
            reads++
            // Synthetic native completion deliberately ignores Kotlin's cancellation.
            return suspendCoroutine { check(pending == null); pending = it }
        }
        fun reply(result: Result<XfceSessionVisibility>) {
            val resume = checkNotNull(pending)
            pending = null
            resume.resumeWith(result)
        }
        fun visible(entry: Boolean, launcher: Boolean) = reply(Result.success(XfceSessionVisibility(entry, launcher)))
        fun discard() { if (pending != null) visible(false, false) }
    }

    private inner class Scene(mismatch: Boolean = false, protocol: ViewerProtocol = ViewerProtocol.RDP) : Closeable {
        private val host = HostConfig("xfce-fixture", "Fixture host", "xfce.invalid", 22u, "tester", "",
            true, false, 30u, true)
        private val info = Remote(host.address, 22, host.user, "", "", "", true, "", "SHA256:" + "A".repeat(43))
        private fun route(peer: Peer) = Connection(Host(host.id, host.name, "", "", false, info, host)).also {
            runBlocking { it.load(refresh = true) { _, _ -> peer } }
        }
        val ticket = VaultLease.owners.claim(VaultLease.owners.state.value).also { check(it != 0L) }
        val first = Peer()
        val second = Peer()
        val original = route(first)
        val replacement = route(second)
        fun actions(connection: Connection) = Actions(go = {}, back = {}, panel = {},
            review = { error("Unexpected execution review") }, workspace = host.id, save = {}, delete = {},
            unlock = { error("Unexpected unlock") }, trust = { _, _, _ -> error("Unexpected trust") },
            preview = false, identity = {}, connection = connection, covered = false, recent = emptyList(),
            record = {}, integration = null, servers = emptyList(), saveServer = { _, _, _ -> },
            openServer = {}, preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {})
        val current = mutableStateOf(actions(original))
        private val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val scan get() = ui.onNode(hasText("Check XFCE session files") and hasAnyAncestor(isDialog()))
        private val entry = "XFCE X11 session entry"
        private val launcher = "XFCE session launcher"

        init {
            activity.setContent {
                LauncherTheme {
                    ScreenScaffold("Desktop", host.name, {}) {
                        DesktopForm(current.value, protocol, if (mismatch) "other.invalid" else host.address)
                    }
                }
            }
            ui.waitForIdle()
        }

        fun open() {
            ui.onNode(hasText("Host setup and services") and hasClickAction()).performScrollTo().performClick()
            ui.waitForIdle()
            focus(true)
        }

        fun focus(focused: Boolean) { viewerWindowFocus(focused); ui.waitForIdle() }

        fun sample() {
            scan.performScrollTo().assertIsEnabled().performClick()
            ui.waitForIdle()
            scan.assertIsNotEnabled()
        }

        fun marker(name: String, value: String) {
            ui.onNode(hasText(name) and hasText(value)).performScrollTo().assertIsDisplayed()
        }

        fun sessionMarkers(entry: String, launcher: String) {
            marker(this.entry, entry)
            marker(this.launcher, launcher)
        }

        fun noMarkers() {
            ui.onNodeWithText(entry).assertDoesNotExist()
            ui.onNodeWithText(launcher).assertDoesNotExist()
        }

        fun dismiss() {
            ui.onNode(hasText("Back") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
            ui.waitForIdle()
        }

        override fun close() {
            controller.pause().stop().destroy()
            first.discard()
            second.discard()
            original.close()
            replacement.close()
            assertEquals(0, first.otherReads + second.otherReads)
            assertNull(shadowOf(activity).nextStartedActivity)
            val owner = VaultLease.owners
            if (owner.current(ticket)) check(owner.beginClose(ticket))
            check(owner.closed(ticket))
        }
    }

    @Test fun oneExplicitRdpReadDistinguishesVisibleMarkersFromMissingOrFailure() = Scene().use { scene ->
        scene.open()
        assertEquals(0, scene.first.reads)
        scene.noMarkers()
        scene.sample()
        ui.runOnIdle { scene.first.visible(true, false) }
        scene.sessionMarkers("Visible", "Not visible to this SSH account")
        scene.sample()
        ui.runOnIdle { scene.first.visible(false, false) }
        scene.sessionMarkers("Not visible to this SSH account", "Not visible to this SSH account")
        scene.sample()
        ui.runOnIdle { scene.first.reply(Result.failure(RemoteException.Permission())) }
        ui.onNodeWithText("Could not read the XFCE markers on this SSH host.").performScrollTo().assertIsDisplayed()
        scene.noMarkers()
        assertEquals(3, scene.first.reads)
    }

    @Test fun vncDialogRejectsOldTapAndDoesNotAdoptLateFocusDismissOwnerOrLockReplies() =
        Scene(protocol = ViewerProtocol.VNC).use { scene ->
            scene.open()
            val stale = scene.scan.performScrollTo().assertIsEnabled().fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action!!
            scene.focus(false)
            scene.scan.assertIsNotEnabled()
            ui.runOnIdle { stale() }
            assertEquals(0, scene.first.reads)
            scene.focus(true)
            scene.scan.assertIsEnabled()
            ui.runOnIdle { stale() }
            assertEquals(0, scene.first.reads)

            scene.sample()
            assertEquals(1, scene.first.reads)
            scene.focus(false)
            scene.focus(true)
            ui.runOnIdle { scene.first.visible(true, true) }
            scene.noMarkers()

            scene.sample()
            scene.dismiss()
            ui.runOnIdle { scene.first.visible(true, true) }
            scene.open()
            scene.noMarkers()

            scene.sample()
            ui.runOnIdle { scene.current.value = scene.actions(scene.replacement) }
            ui.runOnIdle { scene.first.visible(true, true) }
            scene.noMarkers()
            assertEquals(0, scene.second.reads)
            scene.sample()
            ui.runOnIdle {
                check(VaultLease.owners.beginClose(scene.ticket))
                scene.second.visible(true, true)
            }
            scene.noMarkers()
            scene.scan.assertDoesNotExist()
            assertEquals(3, scene.first.reads)
            assertEquals(1, scene.second.reads)
        }

    @Test fun otherAddressCannotBorrowTheVerifiedOwnersMarkerProbe() = Scene(mismatch = true).use { scene ->
        scene.open()
        ui.onNodeWithText("This profile targets a different address.", substring = true).assertExists()
        scene.scan.assertDoesNotExist()
        assertEquals(0, scene.first.reads)
    }
}
