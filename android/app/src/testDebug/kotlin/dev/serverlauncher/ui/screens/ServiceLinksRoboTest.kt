package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipboardManager

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

private const val KEEP_LINE = "2026-12-05T01:30:00+02:00 box systemd[1]: keep this journal line"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServiceLinksRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer(private val allowStartup: Boolean = false, private val allowReload: Boolean = false) : Session(NoHandle) {
        val status = mutableListOf<Boolean>()
        val prepared = CopyOnWriteArrayList<Pair<Boolean,UnitAction>>()
        val ran = CopyOnWriteArrayList<Pair<Boolean,UnitAction>>()
        val managerPrepared = CopyOnWriteArrayList<Boolean>()
        val managerReloads = CopyOnWriteArrayList<Boolean>()
        @Volatile var fileState = "disabled"
        private var pending: Continuation<String>? = null
        override fun connected() = !uniffiIsDestroyed
        override fun retire() = Unit
        override suspend fun summary() = Summary("Fixture", 0uL, null, null, 1uL)
        override suspend fun units(user: Boolean) =
            listOf(ServiceRow("app.service", "loaded", "active", "running", "Fixture service"))
        override suspend fun unitDetails(user: Boolean, name: String, view: UnitView): String = when {
            name == "app.service" && view == UnitView.DEPENDENCIES ->
                "Id=app.service\nLoadState=loaded\nRequires=backend.service network.target worker@.service\n"
            name == "app.service" && view == UnitView.STATUS ->
                "Id=app.service\nLoadState=loaded\nActiveState=active\nSubState=running\n" +
                    "CPUUsageNSec=300000000\nMemoryCurrent=18874368\nMainPID=1742\nUnitFileState=$fileState\n"
            name == "app.service" && view == UnitView.FILES ->
                "FragmentPath=/fixture/app.service\nSourcePath=\nDropInPaths=/fixture/override.conf\n"
            name == "app.service" && view == UnitView.JOURNAL -> syntheticJournal()
            name == "backend.service" && view == UnitView.STATUS -> {
                status += user
                // Return a deliberately non-cooperative reply after cancellation.
                suspendCoroutine { check(pending == null); pending = it }
            }
            else -> error("Unexpected unit read: $name $view")
        }

        override fun prepareUnit(user: Boolean, name: String, action: UnitAction): ReviewedTask? {
            check(allowStartup && user && name == "app.service")
            check(action == UnitAction.ENABLE || action == UnitAction.DISABLE)
            prepared.add(user to action)
            return object : ReviewedTask(NoHandle) {
                override fun preview() = "Fixture reviews ${action.name}"
                override suspend fun run(): TaskResult {
                    ran.add(user to action)
                    fileState = if (action == UnitAction.ENABLE) "enabled" else "disabled"
                    return TaskResult("","",0u,false)
                }
            }
        }

        override fun prepareUnitManagerReload(user: Boolean): ReviewedTask {
            check(allowReload)
            managerPrepared += user
            return object : ReviewedTask(NoHandle) {
                override fun preview() = "Fixture reviews ${if (user) "user" else "system"} manager reload"
                override suspend fun run(): TaskResult {
                    managerReloads += user
                    return if (user) TaskResult("","",0u,false)
                    else TaskResult("","Failed to reload daemon: Interactive authentication required.",1u,false)
                }
            }
        }

        fun finish(name: String = "backend.service", substate: String = "running") {
            val reply = checkNotNull(pending)
            pending = null
            reply.resume("Id=$name\nLoadState=loaded\nActiveState=active\nSubState=$substate\n")
        }

        private fun syntheticJournal(): String = buildString {
            appendLine(KEEP_LINE)
            repeat(35) { index -> appendLine("2026-12-05T02:00:00Z box worker[7]: unrelated journal row $index") }
            appendLine("hide unrelated line")
        }

        fun discard() { if (pending != null) finish() }
    }

    private inner class Scene(allowStartup: Boolean = false, allowReload: Boolean = false) : Closeable {
        private val host = HostConfig("service-links", "Fixture host", "service.invalid", 22u, "tester", "",
            true, false, 30u, true)
        private val info = Remote(host.address, 22, host.user, "", "", "", true, "", "SHA256:" + "A".repeat(43))
        private fun route(peer: Peer) = Connection(Host(host.id, host.name, "", "", false, info, host)).also {
            runBlocking { it.load(refresh = true) { _, _ -> peer } }
        }
        val ticket = VaultLease.owners.claim(VaultLease.owners.state.value).also { check(it != 0L) }
        val first = Peer(allowStartup,allowReload)
        val second = Peer()
        val original = route(first)
        val replacement = route(second)
        fun actions(connection: Connection, covered: Boolean = false) = Actions(go = {}, back = {},
            panel = {}, review = { error("No action review") }, workspace = host.id, save = {}, delete = {},
            unlock = { error("Unexpected unlock") }, trust = { _, _, _ -> error("Unexpected trust") },
            preview = false, identity = {}, connection = connection, covered = covered, recent = emptyList(),
            record = {}, integration = null, servers = emptyList(), saveServer = { _, _, _ -> },
            openServer = {}, preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {})
        val current = mutableStateOf(actions(original))
        private val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        private val activity = controller.get()
        val clipboard get() = requireNotNull(activity.getSystemService(ClipboardManager::class.java))
        private val list get() = ui.onNode(hasScrollToIndexAction())

        init {
            activity.setContent { LauncherTheme { Services(current.value, host.name) } }
            focus(true)
        }

        fun focus(focused: Boolean) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        fun focusCopyDialog() {
            val root = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView?.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }

        fun press(label: String) {
            val matcher = hasText(label) and hasClickAction()
            val action = ui.onNode(matcher)
            if (!action.isDisplayed()) list.performScrollToNode(matcher)
            action.assertIsDisplayed().performClick()
            ui.waitForIdle()
        }

        fun open(user: Boolean) {
            if (user) press("User")
            press("app.service")
            press("Links")
        }

        fun inert(label: String) {
            list.performScrollToNode(hasText(label))
            ui.onNodeWithText(label).assertIsDisplayed().assertHasNoClickAction()
            assertTrue(ui.onAllNodesWithText("Reference only").fetchSemanticsNodes().isNotEmpty())
        }

        fun back() {
            ui.onNodeWithContentDescription("Back").performClick()
            ui.waitForIdle()
        }

        override fun close() {
            controller.pause().stop().destroy()
            first.discard()
            second.discard()
            original.close()
            replacement.close()
            val owner = VaultLease.owners
            if (owner.current(ticket)) check(owner.beginClose(ticket))
            check(owner.closed(ticket))
        }
    }

    @Test fun reportsRealCumulativeMetricsAndOnlyReadOnlyUnitPaths() = Scene().use { scene ->
        scene.press("app.service")
        ui.onNodeWithText("300 ms").assertIsDisplayed()
        ui.onNodeWithText("18 MiB").assertIsDisplayed()
        ui.onNodeWithText("1742").assertIsDisplayed()
        ui.onNodeWithText("Restart service").assertIsDisplayed()
        scene.press("Files")
        ui.onNodeWithText("Unit files and drop-ins").assertIsDisplayed()
        ui.onNodeWithText("/fixture/app.service").assertIsDisplayed()
        ui.onNodeWithText("/fixture/override.conf").assertIsDisplayed()
        ui.onNodeWithText("Open file location").assertDoesNotExist()
        ui.onNodeWithText("Restart service").assertDoesNotExist()
        assertTrue(scene.first.status.isEmpty())
    }

    @Test fun startupUsesObservedStateAndRunsOnlyAfterItsSeparateReview() = Scene(allowStartup = true).use { scene ->
        scene.press("User")
        scene.press("app.service")
        fun awaitText(text: String) = ui.waitUntil(5_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("Reload daemon")
        ui.onNodeWithText("Stop service").assertIsDisplayed()
        ui.onNodeWithText("Restart service").assertIsDisplayed()
        ui.onNode(hasText("Reload daemon") and hasClickAction()).performScrollTo().assertIsDisplayed()
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Switch)).assertDoesNotExist()
        fun startup(label: String) = ui.onNode(hasText(label) and hasClickAction())
        fun review(label: String, action: UnitAction) {
            awaitText(label)
            startup(label).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            val preview = ui.onNodeWithText("Fixture reviews ${action.name}")
            ui.waitUntil(5_000) { preview.isDisplayed() }
            ui.onNodeWithText("No password is sent.",substring = true).assertIsDisplayed()
        }
        assertTrue(scene.first.prepared.isEmpty())
        review("Enable",UnitAction.ENABLE)
        assertEquals(listOf(true to UnitAction.ENABLE),scene.first.prepared)
        assertTrue(scene.first.ran.isEmpty())
        scene.press("Cancel")
        assertTrue(scene.first.ran.isEmpty())

        fun runAndReturn() {
            scene.press("Run once")
            val result = ui.onNodeWithText("Exit code 0")
            ui.waitUntil(5_000) { result.isDisplayed() }
            scene.back()
        }
        review("Enable",UnitAction.ENABLE)
        runAndReturn()
        assertEquals(listOf(true to UnitAction.ENABLE),scene.first.ran)
        review("Disable",UnitAction.DISABLE)
        runAndReturn()
        assertEquals(listOf(true to UnitAction.ENABLE,true to UnitAction.DISABLE),scene.first.ran)

        ui.runOnIdle { scene.first.fileState = "static" }
        ui.onNodeWithContentDescription("Refresh").performClick()
        val unavailable = "Startup changes require a unit reported as enabled or disabled."
        awaitText(unavailable)
        ui.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed().assertHasNoClickAction()
        ui.onNodeWithText("Enable").assertDoesNotExist()
        ui.onNodeWithText("Disable").assertDoesNotExist()
        assertEquals(3,scene.first.prepared.size)
    }

    @Test fun managerReloadIsSeparateFromServiceActionsAndNeverRetriesARefusal() = Scene(allowReload = true).use { scene ->
        fun review(manager: String) {
            scene.press("Reload daemon")
            ui.waitUntil(5_000) { ui.onNodeWithText("Fixture reviews $manager manager reload").isDisplayed() }
            ui.onNodeWithText("reruns its generators",substring = true).assertIsDisplayed()
        }

        scene.press("app.service")
        review("system")
        assertTrue(scene.first.managerReloads.isEmpty())
        scene.focus(false)
        scene.focus(true)
        ui.onNodeWithText("Run once").assertIsNotEnabled()
        scene.press("Cancel")
        assertTrue(scene.first.managerReloads.isEmpty())

        review("system")
        scene.press("Run once")
        ui.waitUntil(5_000) { ui.onNodeWithText("Exit code 1").isDisplayed() }
        ui.onNodeWithText("Interactive authentication required.",substring = true).assertIsDisplayed()
        assertEquals(listOf(false),scene.first.managerReloads)
        scene.back()
        scene.back()

        scene.press("User")
        scene.press("app.service")
        review("user")
        scene.press("Run once")
        ui.waitUntil(5_000) { ui.onNodeWithText("Exit code 0").isDisplayed() }
        assertEquals(listOf(false,false,true),scene.first.managerPrepared)
        assertEquals(listOf(false,true),scene.first.managerReloads)
        assertTrue(scene.first.prepared.isEmpty() && scene.first.ran.isEmpty())
    }

    @Test fun journalCopyUsesOnlyMatchingOutputAndRequiresAStillCurrentReview() = Scene().use { scene ->
        scene.press("app.service")
        scene.press("Journal")
        ui.waitUntil(5_000) { ui.onNodeWithText("04 Dec 2026").isDisplayed() }
        ui.onNodeWithText("23:30:00").assertIsDisplayed()
        ui.onNodeWithText("systemd[1]").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        ui.onNodeWithContentDescription("Filter journal entries").assertIsDisplayed()
        ui.onNodeWithText("Formatted").assertIsDisplayed()
        ui.onNodeWithText("Follow output").assertIsDisplayed()
        ui.onNodeWithContentDescription("Refresh interval · 5 s").assertIsDisplayed()
        ui.onNodeWithText("Save visible journal").assertIsDisplayed()
        scene.press("Formatted")
        scene.press("Raw")
        scene.focus(true)
        ui.onNodeWithContentDescription("Filter journal entries").assertIsDisplayed().performTextReplacement("keep")
        ui.waitUntil(5_000) { ui.onNodeWithText(KEEP_LINE).isDisplayed() }
        ui.runOnIdle { scene.clipboard.setPrimaryClip(ClipData.newPlainText("fixture","previous clipboard")) }
        fun clipboardText() = scene.clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        val confirmation = ui.onNode(hasText("Copy") and hasClickAction() and hasAnyAncestor(isDialog()))
        scene.press("Copy")
        ui.onNodeWithText("Copy shown journal?").assertIsDisplayed()
        assertEquals("previous clipboard",clipboardText())
        scene.press("Cancel")
        assertEquals("previous clipboard",clipboardText())
        scene.focus(true)
        scene.press("Copy")
        scene.focusCopyDialog()
        confirmation.assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(KEEP_LINE,clipboardText())
        scene.focus(true)
        scene.press("Copy")
        ui.runOnIdle { scene.current.value = scene.actions(scene.replacement) }
        ui.onNodeWithText("Copy shown journal?").assertDoesNotExist()
        assertEquals(KEEP_LINE,clipboardText())
    }

    @Test fun canonicalDirectServiceIsReadOnlyOnceInEachScope() = Scene().use { scene ->
        scene.open(user = false)
        assertTrue(scene.first.status.isEmpty())
        scene.inert("network.target")
        scene.inert("worker@.service")
        scene.press("backend.service")
        assertEquals(listOf(false), scene.first.status)
        ui.runOnIdle { scene.first.finish() }
        ui.onNode(hasText("Substate") and hasText("running")).assertIsDisplayed()
        ui.onNodeWithText("Restart service").assertDoesNotExist()
        scene.back()
        scene.open(user = true)
        assertEquals(listOf(false), scene.first.status)
        scene.press("backend.service")
        assertEquals(listOf(false, true), scene.first.status)
        ui.runOnIdle { scene.first.finish(name = "canonical-other.service") }
        ui.onNodeWithText("Linked service status unavailable.", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Substate").assertDoesNotExist()
    }

    @Test fun focusCoverOwnerAndVaultLossDropLateResultsWithoutRetry() = Scene().use { scene ->
        scene.open(user = false)
        scene.press("backend.service")
        scene.focus(false)
        scene.focus(true)
        ui.runOnIdle { scene.first.finish(substate = "late-focus") }
        ui.onNodeWithText("late-focus").assertDoesNotExist()
        scene.press("backend.service")
        ui.runOnIdle { scene.current.value = scene.actions(scene.original, covered = true) }
        ui.onNodeWithText("Substate").assertDoesNotExist()
        ui.runOnIdle { scene.first.finish(substate = "late-cover") }
        ui.runOnIdle { scene.current.value = scene.actions(scene.original) }
        ui.onNodeWithText("late-cover").assertDoesNotExist()
        scene.press("backend.service")
        ui.runOnIdle { scene.current.value = scene.actions(scene.replacement) }
        ui.runOnIdle { scene.first.finish(substate = "old-peer") }
        ui.onNodeWithText("old-peer").assertDoesNotExist()
        assertTrue(scene.second.status.isEmpty())
        scene.press("backend.service")
        ui.runOnIdle {
            check(VaultLease.owners.beginClose(scene.ticket))
            scene.second.finish(substate = "locked-result")
        }
        ui.onNodeWithText("locked-result").assertDoesNotExist()
        assertEquals(listOf(false, false, false), scene.first.status)
        assertEquals(listOf(false), scene.second.status)
    }
}
