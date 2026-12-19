package dev.serverlauncher.ui.screens

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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

/** No network, auth UI or native sudo. The sessions and credentials below are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36],qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockerSudoPasswordRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private class Peer(private val remembered: Boolean,private val protect: Boolean) : Session(NoHandle) {
        val engineReads = AtomicInteger()
        val savedReviews = AtomicInteger()
        val savedRuns = AtomicInteger()
        val planPreparations = AtomicInteger()
        val planRuns = AtomicInteger()
        var planReply: CompletableDeferred<TaskResult>? = null
        lateinit var expectedConfig: HostConfig
        lateinit var expectedPin: String
        var readFailure: RemoteException = RemoteException.Permission()
        var passwordless = 0
        var sudoFailure: RemoteException = RemoteException.Permission()
        var validatedVersion: String? = null
        private var rememberedProbe = false
        val submitted = mutableListOf<ByteArray?>()
        val beforeWipe = mutableListOf<String?>()
        var wait: CompletableDeferred<DockerSudoProbe>? = null
        override fun connected() = true
        override fun retire() = Unit
        override suspend fun summary() = Summary("Fixture",0uL,null,null,1uL)
        override fun dockerReadSudoRemembered() = remembered || rememberedProbe
        override suspend fun approveDockerReadSudo(): Boolean {
            passwordless++
            if (validatedVersion == null) throw sudoFailure
            rememberedProbe = true
            return true
        }
        override fun forgetDockerReadSudo() = error("Unexpected change to Docker access")
        override suspend fun panel(panel: RemotePanel,target: String): List<PanelRow> {
            assertEquals(RemotePanel.ENGINE,panel)
            assertEquals("",target)
            engineReads.incrementAndGet()
            val version = validatedVersion
            if (rememberedProbe && version != null) return listOf(PanelRow("Version","Version",version,"",""))
            throw readFailure
        }
        override fun prepareDockerPlan(
            action: DockerPlan, target: String, value: String, options: ContainerOptions?,
        ): ReviewedTask {
            assertEquals(DockerPlan.CREATE_CONTAINER,action)
            assertEquals("alpine:3.20",target)
            assertEquals("focus-fixture",value)
            assertEquals("",checkNotNull(options).ports)
            planPreparations.incrementAndGet()
            return object : ReviewedTask(NoHandle) {
                override fun preview() = "Fixture container-create command"
                override fun enableDockerProgress() = false
                override suspend fun run(): TaskResult {
                    planRuns.incrementAndGet()
                    return checkNotNull(planReply).await()
                }
            }
        }
        override fun prepareSavedDockerSudoTest(config: HostConfig, fingerprint: String): SavedDockerSudoTest? {
            assertEquals(expectedConfig,config)
            assertEquals(expectedPin,fingerprint)
            savedReviews.incrementAndGet()
            return if (protect) object : SavedDockerSudoTest(NoHandle) {
                override suspend fun run(): DockerSudoProbe {
                    assertEquals(1,savedRuns.incrementAndGet())
                    return DockerSudoProbe.WITH_PASSWORD
                }
            } else null
        }
        override suspend fun testDockerSudoPassword(password: ByteArray?): DockerSudoProbe {
            checkNotNull(password)
            submitted += password
            beforeWipe += password?.toString(Charsets.UTF_8)
            val delayed = wait
            return if (delayed == null) DockerSudoProbe.WITH_PASSWORD
                else withContext(NonCancellable) { delayed.await() }
        }
    }

    @Test fun realDockerOverviewNeedsExactDenialAndSeparatesPasswordlessApprovalFromOneTest() =
        exercise(realDocker = true) { scene ->
            val peer = scene.peer
            ui.waitUntil(5_000) { peer.engineReads.get() == 1 }
            val generic = ui.onNodeWithText(scene.text(R.string.engine_client))
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_client)).fetchSemanticsNodes().isNotEmpty()
            }
            generic.assertIsDisplayed()
            ui.onNodeWithText("No elevated privileges are requested",substring = true).assertDoesNotExist()
            ui.onNodeWithText(scene.text(R.string.engine_try_sudo)).assertDoesNotExist()
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_review)).assertDoesNotExist()
            assertEquals(0,peer.passwordless)
            ui.runOnIdle {
                peer.readFailure = RemoteException.DockerSocketDenied()
                peer.sudoFailure = RemoteException.DockerSudoPasswordRequired()
            }
            ui.onNodeWithContentDescription(scene.text(R.string.engine_refresh)).assertIsDisplayed().performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_try_sudo)).fetchSemanticsNodes().isNotEmpty()
            }
            val deniedBounds = ui.onNodeWithText(scene.text(R.string.engine_docker_socket_denied))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val reviewBounds = ui.onNode(hasText(scene.text(R.string.engine_try_sudo)) and hasClickAction())
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(deniedBounds.bottom <= reviewBounds.top)
            ui.onNodeWithText(scene.text(R.string.engine_socket_access)).assertIsDisplayed()
            ui.onNodeWithText(scene.text(R.string.project_ssh_status)).assertDoesNotExist()
            generic.assertDoesNotExist()
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_review)).assertDoesNotExist()
            assertEquals(0,peer.passwordless)
            ui.onNodeWithText(scene.text(R.string.engine_review_sudo_title)).assertIsDisplayed()
            ui.onNode(isDialog()).assertDoesNotExist()
            scene.press(R.string.engine_try_sudo)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_sudo_password_review)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(scene.text(R.string.engine_docker_sudo_password_required)).assertExists()
            ui.onNodeWithText(scene.text(R.string.engine_try_sudo)).assertDoesNotExist()
            assertEquals(1,peer.passwordless)
            assertTrue(peer.submitted.isEmpty())
            val reads = peer.engineReads.get()
            scene.open()
            ui.onNode(hasText(scene.pin) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            scene.password.assertTextEquals("").performTextInput("  temporary-fixture  ")
            ui.onNode(hasText("  temporary-fixture  ") and !scene.masked).assertDoesNotExist()
            assertTrue(peer.submitted.isEmpty())
            scene.press(R.string.engine_sudo_password_test,dialog = true)
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_confirmed)).assertIsDisplayed()
            assertEquals(listOf("  temporary-fixture  "),peer.beforeWipe)
            assertTrue(checkNotNull(peer.submitted.single()).all { it == 0.toByte() })
            assertEquals(reads,peer.engineReads.get())
            assertEquals(1,peer.passwordless)
        }

    @Test fun oneInlineApprovalRefreshesOnlyAfterTheReadOnlyProbeSucceeds() = exercise(realDocker = true) { scene ->
        val peer = scene.peer
        ui.waitUntil(5_000) { peer.engineReads.get() == 1 }
        ui.runOnIdle {
            peer.readFailure = RemoteException.DockerSocketDenied()
            peer.validatedVersion = "29.1.2-fixture"
        }
        ui.onNodeWithContentDescription(scene.text(R.string.engine_refresh)).performClick()
        val approval = ui.onNodeWithText(scene.text(R.string.engine_try_sudo))
        ui.waitUntil(5_000) { approval.isDisplayed() }
        assertEquals(2,peer.engineReads.get())
        assertEquals(0,peer.passwordless)
        ui.onNode(isDialog()).assertDoesNotExist()
        scene.press(R.string.engine_try_sudo)
        ui.waitUntil(5_000) { peer.engineReads.get() == 3 }
        ui.waitForIdle()
        ui.onNodeWithText(scene.text(R.string.engine_remembered_sudo)).assertExists()
        approval.assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("29.1.2-fixture"))
        ui.onNodeWithText("29.1.2-fixture").assertIsDisplayed()
        assertEquals(3,peer.engineReads.get())
        assertEquals(1,peer.passwordless)
        assertTrue(peer.submitted.isEmpty())
        assertEquals(0,peer.planPreparations.get())
        assertEquals(0,peer.planRuns.get())
    }

    @Test fun rememberedSudoOnlyOffersPasswordTestForTheExactTypedPasswordRequirement() =
        exercise(realDocker = true,remembered = true) { scene ->
            val peer = scene.peer
            fun passwordTest() = ui.onNodeWithText(scene.text(R.string.engine_sudo_password_review))
            val refresh = ui.onNodeWithContentDescription(scene.text(R.string.engine_refresh))
            ui.waitUntil(5_000) { peer.engineReads.get() == 1 }
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_forget_sudo)).fetchSemanticsNodes().isNotEmpty()
            }
            passwordTest().assertDoesNotExist()

            ui.runOnIdle { peer.readFailure = RemoteException.Failed() }
            refresh.performClick()
            ui.waitUntil(5_000) { peer.engineReads.get() == 2 }
            passwordTest().assertDoesNotExist()

            ui.runOnIdle { peer.readFailure = RemoteException.DockerSudoPasswordRequired() }
            refresh.performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_sudo_password_review)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(scene.text(R.string.engine_docker_sudo_password_required)).assertExists()
            ui.onNodeWithText(scene.text(R.string.engine_forget_sudo)).assertExists()
            ui.onNodeWithText(scene.text(R.string.engine_try_sudo)).assertDoesNotExist()
            assertTrue(peer.submitted.isEmpty())
            assertEquals(0,peer.passwordless)
            assertEquals(3,peer.engineReads.get())

            scene.open()
            scene.password.performTextInput("one-test-only")
            scene.press(R.string.engine_sudo_password_test,dialog = true)
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_confirmed)).assertIsDisplayed()
            assertEquals(listOf("one-test-only"),peer.beforeWipe)
            assertTrue(checkNotNull(peer.submitted.single()).all { it == 0.toByte() })
            assertEquals(0,peer.passwordless)
            assertEquals(3,peer.engineReads.get())
        }

    @Test fun passwordlessDisclosureCannotBeReplayedAfterDismissalOrARefreshBeforeComposition() =
        exercise(realDocker = true) { scene ->
            val peer = scene.peer
            val refresh = ui.onNodeWithContentDescription(scene.text(R.string.engine_refresh))
            ui.waitUntil(5_000) { peer.engineReads.get() == 1 }
            ui.runOnIdle { peer.readFailure = RemoteException.DockerSocketDenied() }
            refresh.performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_try_sudo)).fetchSemanticsNodes().isNotEmpty()
            }

            fun inlineAction(id: Int) = ui.onNode(hasClickAction() and hasText(scene.text(id)))
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            val approval = ui.onNodeWithText(scene.text(R.string.engine_try_sudo))
            val old = inlineAction(R.string.engine_try_sudo)
            val dismiss = inlineAction(R.string.cancel_run)
            ui.runOnIdle { dismiss(); old() }
            ui.waitForIdle()
            approval.assertDoesNotExist()
            assertEquals(0,peer.passwordless)

            val startNewRead = refresh.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            refresh.performClick()
            ui.waitUntil(5_000) { approval.isDisplayed() }
            val stale = inlineAction(R.string.engine_try_sudo)
            ui.runOnIdle { startNewRead(); stale() }
            ui.waitUntil(5_000) { peer.engineReads.get() == 4 && approval.isDisplayed() }
            ui.onNode(isDialog()).assertDoesNotExist()
            assertEquals(0,peer.passwordless)
            assertTrue(peer.submitted.isEmpty())

            val unfocused = inlineAction(R.string.engine_try_sudo)
            scene.focus(false)
            ui.runOnIdle { unfocused() }
            assertEquals(0,peer.passwordless)
            scene.focus()
            scene.press(R.string.engine_try_sudo)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_sudo_unavailable)).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1,peer.passwordless)
            assertEquals(4,peer.engineReads.get())
            assertTrue(peer.submitted.isEmpty())
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_review)).assertDoesNotExist()

            // The next ordinary read must not inherit this review's failure or try sudo again.
            ui.runOnIdle { peer.readFailure = RemoteException.Failed() }
            refresh.performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_client)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(scene.text(R.string.engine_sudo_unavailable)).assertDoesNotExist()
            ui.onNodeWithText(scene.text(R.string.engine_try_sudo)).assertDoesNotExist()
            assertEquals(5,peer.engineReads.get())
            assertEquals(1,peer.passwordless)
            assertTrue(peer.submitted.isEmpty())
        }

    @Test fun aNewDockerReadCannotReuseThePreviousTypedPasswordOffer() =
        exercise(realDocker = true) { scene ->
            val peer = scene.peer
            val startNewRead = ui.onNodeWithContentDescription(scene.text(R.string.engine_refresh))
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            ui.waitUntil(5_000) { peer.engineReads.get() == 1 }
            ui.runOnIdle {
                peer.readFailure = RemoteException.DockerSocketDenied()
                peer.sudoFailure = RemoteException.DockerSudoPasswordRequired()
                startNewRead()
            }
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_try_sudo)).fetchSemanticsNodes().isNotEmpty()
            }
            scene.press(R.string.engine_try_sudo)
            val diagnostic = ui.onNode(hasClickAction() and hasText(scene.text(R.string.engine_sudo_password_review)))
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(scene.text(R.string.engine_sudo_password_review)).fetchSemanticsNodes().isNotEmpty()
            }
            val stale = diagnostic.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            scene.focus()
            ui.runOnIdle { startNewRead(); stale() }
            ui.waitUntil(5_000) { peer.engineReads.get() == 3 }
            ui.onNode(isDialog()).assertDoesNotExist()
            diagnostic.assertDoesNotExist()
            assertEquals(1,peer.passwordless)
            assertEquals(0,peer.savedReviews.get())
            assertTrue(peer.submitted.isEmpty())
        }

    @Test fun protectedSavedModeNeedsDeviceApprovalAndNeverUsesTemporaryDraft() =
        exercise(realDocker = false,protect = true) { scene ->
            scene.press(R.string.engine_sudo_password_review)
            ui.onNode(isDialog()).assertDoesNotExist()
            assertEquals(0,scene.presence.get())
            assertTrue(scene.peer.submitted.isEmpty())
            ui.runOnIdle { scene.approve() }
            viewerWindowFocus(true)
            val saved = scene.text(R.string.engine_sudo_password_saved)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(saved).fetchSemanticsNodes().isNotEmpty() }
            scene.password.performTextInput("discard-temporary-fixture")
            scene.press(R.string.engine_sudo_password_saved,dialog = true)
            scene.password.assertDoesNotExist()
            scene.press(R.string.engine_sudo_password_test,dialog = true)
            ui.onNodeWithText(scene.text(R.string.engine_sudo_password_confirmed)).assertIsDisplayed()
            assertEquals(1,scene.presence.get())
            assertEquals(1,scene.peer.savedRuns.get())
            assertTrue(scene.peer.submitted.isEmpty())
            assertTrue(scene.peer.beforeWipe.isEmpty())
            assertEquals(0,scene.peer.passwordless)
        }

    @Test fun focusLossRetiresInFlightTestAndWipesTemporaryBytesBeforeLateResult() =
        exercise(realDocker = false) { scene ->
            val late = CompletableDeferred<DockerSudoProbe>()
            val peer = scene.peer
            peer.wait = late
            try {
                scene.open()
                scene.password.performTextInput("discard-in-flight-fixture")
                scene.press(R.string.engine_sudo_password_test,dialog = true)
                assertEquals(1,peer.submitted.size)
                ui.onNodeWithText(scene.text(R.string.engine_sudo_password_test)).assertDoesNotExist()
                viewerWindowFocus(false)
                ui.onNode(isDialog()).assertDoesNotExist()
                assertTrue(checkNotNull(peer.submitted.single()).all { it == 0.toByte() })
                late.complete(DockerSudoProbe.WITH_PASSWORD)
                ui.waitForIdle()
                ui.onNodeWithText(scene.text(R.string.engine_sudo_password_confirmed)).assertDoesNotExist()
                scene.open()
                scene.password.assertTextEquals("")
                assertEquals(1,peer.submitted.size)
            } finally { late.complete(DockerSudoProbe.DIRECT) }
        }

    @Test fun dockerCreateRequiresFreshConfirmationAfterWindowFocusLossWithoutPause() =
        exercise(realDocker = true) { scene ->
            val peer = scene.peer
            val reply = CompletableDeferred<TaskResult>()
            val success = TaskResult("Fixture container created","",0u,false)
            ui.runOnIdle { peer.planReply = reply }
            try {
                ui.onNodeWithContentDescription(scene.text(R.string.engine_actions)).performClick()
                scene.press(R.string.engine_create_container)
                fun enter(label: Int, value: String) {
                    val field = ui.onNode(hasContentDescription(scene.text(label)) and hasSetTextAction())
                    field.performScrollTo().performTextInput(value)
                }
                enter(R.string.engine_image_name,"alpine:3.20")
                enter(R.string.engine_name,"focus-fixture")
                val run = ui.onNode(hasText(scene.text(R.string.once)) and hasClickAction())
                fun review(): () -> Boolean {
                    scene.press(R.string.engine_review)
                    ui.waitUntil(5_000) {
                        ui.onAllNodesWithText("Fixture container-create command").fetchSemanticsNodes().isNotEmpty()
                    }
                    return run.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                }

                val staleRun = review()
                assertEquals(1,peer.planPreparations.get())
                scene.focus(false)
                ui.runOnIdle {
                    assertEquals(Lifecycle.State.RESUMED,scene.activity.lifecycle.currentState)
                    assertFalse(scene.activity.window.decorView.hasWindowFocus())
                    staleRun()
                }
                run.assertIsNotEnabled()
                ui.onNodeWithText(scene.text(R.string.execution_expired)).assertExists()
                assertEquals(0,peer.planRuns.get())

                scene.focus()
                ui.runOnIdle {
                    assertTrue(scene.activity.window.decorView.hasWindowFocus())
                    staleRun()
                }
                run.assertIsNotEnabled()
                assertEquals(0,peer.planRuns.get())

                scene.press(R.string.cancel_run)
                val confirmed = review()
                assertEquals(2,peer.planPreparations.get())
                ui.runOnIdle { confirmed() }
                ui.waitUntil(5_000) { peer.planRuns.get() == 1 }
                scene.focus(false)
                ui.runOnIdle {
                    assertEquals(Lifecycle.State.RESUMED,scene.activity.lifecycle.currentState)
                    reply.complete(success)
                }
                scene.focus()
                ui.waitUntil(5_000) {
                    ui.onAllNodesWithText(scene.text(R.string.engine_command_ok)).fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(1,peer.planRuns.get())
                assertTrue(peer.submitted.isEmpty())
                assertEquals(0,peer.passwordless)
            } finally { reply.complete(success) }
        }

    private inner class Scene(val activity: FragmentActivity,val peer: Peer,val pin: String) {
        val presence get() = peer.savedReviews
        var approval: (() -> Unit)? = null
        val masked = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)
        val password get() = ui.onNode(masked)
        fun text(id: Int) = activity.getString(id)
        fun approve() { checkNotNull(approval).invoke(); approval = null }
        fun focus(focused: Boolean = true) {
            val root = checkNotNull(activity.window.decorView.parent)
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(focused)
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        fun press(id: Int,dialog: Boolean = false) {
            val matcher = hasClickAction() and hasText(text(id))
            val node = ui.onNode(if (dialog) matcher and hasAnyAncestor(isDialog()) else matcher)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitForIdle()
        }
        fun open() {
            focus()
            press(R.string.engine_sudo_password_review)
            ui.onNode(isDialog()).assertExists()
            viewerWindowFocus(true)
        }
    }

    private fun exercise(realDocker: Boolean,protect: Boolean = false,remembered: Boolean = false,run: (Scene) -> Unit) {
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Use the exact host fixture library",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(key)
        System.setProperty(key,library.absolutePath)
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val peer = Peer(remembered,protect)
        val pin = "SHA256:" + "A".repeat(43)
        val scene = Scene(host.get(),peer,pin)
        val config = HostConfig("one-docker","Docker fixture","docker.test.invalid",22u,"demo","",true,protect,30u,true)
        peer.expectedConfig = config
        peer.expectedPin = pin
        val info = Remote(config.address,22,config.user,"","","",true,"",pin)
        val connection = Connection(Host(config.id,config.name,"Linux","",false,info,config,Identity(null,null,true)))
        val actions = Actions(go = { error("Unexpected navigation") },back = {},panel = {},review = {},
            workspace = config.id,save = { error("Unexpected save") },delete = {},
            unlock = { approve -> assertTrue(protect); check(scene.approval == null); scene.approval = approve },
            trust = { _,_,_ -> },preview = false,identity = { error("Unexpected identity access") },connection = connection,
            covered = false,recent = emptyList(),record = {},integration = null,servers = emptyList(),
            saveServer = { _,_,_ -> error("Unexpected save") },openServer = {},preferences = LauncherPreferences(null),
            lock = {},canRestore = false,restored = {})
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        try {
            runBlocking { connection.load(refresh = true,unlocked = true) { _,_ -> peer } }
            scene.activity.setContent {
                LauncherTheme {
                    if (realDocker) Docker(actions,config.name)
                    else Column { DockerSudoPasswordTest(actions,peer,true) }
                }
            }
            scene.focus()
            run(scene)
        } finally {
            connection.close()
            try { host.pause().stop().destroy() }
            finally {
                vault.beginClose(ticket)
                vault.closed(ticket)
                previous?.let { System.setProperty(key,it) } ?: System.clearProperty(key)
            }
        }
    }
}
