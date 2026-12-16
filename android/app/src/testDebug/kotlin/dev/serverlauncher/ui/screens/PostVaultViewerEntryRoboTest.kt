package dev.serverlauncher.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Shell
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** Real post-vault navigation and secure viewer controls, with no network or installed viewer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class PostVaultViewerEntryRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer : DesktopViewer(NoHandle) {
        var retired = false
        private var first = true
        override fun width(): UShort = 640u
        override fun height(): UShort = 480u
        override fun connected() = !retired
        override fun disconnect() { retired = true }
        override suspend fun nextFrame(): List<DesktopRect> {
            if (!first) awaitCancellation()
            first = false
            return listOf(DesktopRect(0u,0u,1u,1u,byteArrayOf(1,2,3,-1)))
        }
    }

    private class Owner : Session(NoHandle) {
        val peer = Peer()
        var calls = 0
        var rdp = false
        private var retired = false
        override fun connected() = !retired
        override fun retire() { retired = true }
        override suspend fun summary() = Summary("Linux",null,null,null,1uL)
        override fun metrics(listener: MetricListener): MetricsStream {
            listener.ended()
            return MetricsStream(NoHandle)
        }

        override suspend fun openVnc(
            port: UShort, password: ByteArray, interactive: Boolean, clipboard: Boolean,
        ): DesktopViewer {
            check(port.toInt() == 5900 && !interactive && !clipboard && password.size == 4)
            calls++
            return peer
        }

        override suspend fun openRdp(
            expectedSha256: ByteArray, user: String, password: ByteArray, width: UShort,
            height: UShort, interactive: Boolean, security: RdpSecurity, clipboard: Boolean, audio: Boolean,
            sharedFile: ByteArray?, imageMode: RdpImageMode,
        ): DesktopViewer {
            check(imageMode == RdpImageMode.OFF)
            check(expectedSha256.contentEquals(ByteArray(32) { 0x12 }) && user == "demo" && password.size == 4)
            check(width.toInt() == 1024 && height.toInt() == 768 && security == RdpSecurity.NLA)
            check(!interactive && !clipboard && !audio && sharedFile == null)
            rdp = true
            calls++
            return peer
        }
    }

    @Test fun overviewOpensBuiltInRdpWithoutExternalViewer() = exercise(rdp = true)
    @Test fun overviewOpensBuiltInVncWithoutExternalViewer() = exercise(rdp = false)

    private fun exercise(rdp: Boolean) {
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host library for the Shell's activity journal", !path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(key)
        System.setProperty(key,library.absolutePath)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val cfg = HostConfig("fixture","Saved host fixture","host.test.invalid",22u,"demo","",true,true,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val workspaces = Workspaces(hosts = listOf(cfg),active = cfg.id,recent = emptyList(),
            servers = emptyList(),identities = emptyMap(),pins = mapOf(cfg.id to pin))
        var route: Connection? = null
        val transport = Owner()
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun action(label: String) = ui.onNode(hasText(label) and hasClickAction())
        fun press(label: String) {
            action(label).performScrollTo().assertIsDisplayed().performClick()
            settle()
        }
        fun press(id: Int) = press(activity.getString(id))
        try {
            activity.enableEdgeToEdge()
            val protocol = if (rdp) "rdp" else "vnc"
            val external = Intent(Intent.ACTION_VIEW,Uri.parse("$protocol://host.test.invalid"))
            assertNull(external.resolveActivity(activity.packageManager))
            val preferences = LauncherPreferences(null)
            activity.setContent {
                Shell(emptyList(),linked = false,initial = workspaces,preferences = preferences,
                    observeConnection = { route = it })
            }
            settle()
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }
            ui.onNode(hasText(cfg.name) and hasClickAction() and visible).assertIsDisplayed().performClick()
            settle()
            ui.onNode(hasText(cfg.name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            ui.runOnIdle {
                val current = checkNotNull(route)
                assertNull(current.session)
                auth.launch {
                    current.load(unlocked = true) { reviewed, fingerprint ->
                        assertEquals(cfg,reviewed)
                        assertEquals(pin,fingerprint)
                        transport
                    }
                }
            }
            ui.waitUntil(5_000) { route?.session === transport }
            press(R.string.desktop)
            if (!rdp) press(R.string.vnc)
            press(activity.getString(R.string.viewer_builtin_open,activity.getString(if (rdp) R.string.rdp else R.string.vnc)))
            viewerWindowFocus(true)
            val credentials = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password) and
                hasAnyAncestor(isDialog()))
            if (rdp) {
                ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("12".repeat(32))
                press(R.string.rdp_confirm_pin)
                credentials[0].performTextInput("demo")
            }
            credentials[if (rdp) 1 else 0].performTextInput("test")
            press(R.string.vnc_start_view)
            val display = activity.getString(if (rdp) R.string.rdp_display else R.string.vnc_display)
            ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(display).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(display).assertIsDisplayed()
            assertEquals(1,transport.calls)
            assertEquals(rdp,transport.rdp)
            assertNull(shadowOf(activity).nextStartedActivity)
            action(activity.getString(R.string.vnc_disconnect)).performClick()
            settle()
            assertTrue(transport.peer.retired)
            assertSame(transport,route?.session)
        } finally {
            auth.cancel()
            try { owner.pause().stop().destroy() }
            finally { previous?.let { System.setProperty(key,it) } ?: System.clearProperty(key) }
        }
    }
}
