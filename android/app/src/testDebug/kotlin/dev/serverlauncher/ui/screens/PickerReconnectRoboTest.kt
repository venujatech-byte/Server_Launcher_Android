package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.view.KeyEvent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.serverlauncher.MainActivity
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.LauncherTheme
import kotlinx.coroutines.*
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
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.*

/** Inert transports and local provider metadata only. Never read a file or submit an upload. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-port-mdpi")
class PickerReconnectRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val pin = "SHA256:" + "A".repeat(43)

    @Test fun oneTimePasswordNeedsAnotherExplicitPasswordAndReview() = scenario(true)
    @Test fun tailscaleOnlyCannotSwitchToSavedCredentialsOrSkipReview() = scenario(false)
    @Test fun tailscaleBrowserOnlyParksTheUnconsumedPngTicket() = scenario(false,png = true)
    @Test fun appLockDiscardsBothTicketAndChallenge() = scenario(false,locked = true)

    @Test fun protectedSavedPickerRestoresAfterAppLockButAsksOnlyOnceForTheHost() =
        protectedSavedPicker(departure = false)

    @Test fun savedPickerCannotReturnFromSettingsAfterGenuineBackNavigation() =
        protectedSavedPicker(departure = true)

    private fun protectedSavedPicker(departure: Boolean) {
        val owner = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = owner.get()
        val unlocked = mutableStateOf(true)
        var prompts = 0
        var code = 0
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                                        input: I, options: ActivityOptionsCompat?) { code = requestCode }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val cfg = HostConfig("id","Demo","host.test",22u,"demo","",true,true,30u,true)
        val info = Remote(cfg.address,22,cfg.user,"","","",true,"",pin)
        val profile = Host("id","Demo","Linux","",false,info,cfg,Identity(null,null,true))
        val gate = ViewModelProvider(activity)[SftpHandoff::class.java]
        try {
            activity.setContent {
                val holder = rememberSaveableStateHolder()
                if (unlocked.value) holder.SaveableStateProvider("workspace") {
                    val nav = rememberNavController()
                    DisposableEffect(nav) {
                        activity.keyboard = { code ->
                            (keyPages[code] == Page.Settings).also { if (it) nav.navigate("settings") }
                        }
                        onDispose { activity.keyboard = null }
                    }
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller,
                        LocalPickerNavigation provides nav) {
                        LauncherTheme {
                            NavHost(nav,"files",enterTransition = { EnterTransition.None },
                                exitTransition = { ExitTransition.None }) {
                                composable("files") {
                                    val a = remember {
                                        Actions(go = {},back = {},panel = {},review = {},workspace = "id",save = {},delete = {},
                                            unlock = { prompts++ },trust = { _,_,_ -> },preview = false,identity = {},
                                            connection = Connection(profile),covered = false,recent = emptyList(),record = {},
                                            integration = null,servers = emptyList(),saveServer = { _,_,_ -> },openServer = {},
                                            preferences = LauncherPreferences(null).apply { vaultPassword = !departure },
                                            lock = {},canRestore = false,restored = {})
                                    }
                                    val scope = rememberCoroutineScope()
                                    val state = remember { FileWorkspace(a,scope,activity.contentResolver) }
                                    val picker = rememberFilePicker(a,state)
                                    if (picker.cancelLogin != null) FrameReconnect(a)
                                    else androidx.compose.material3.TextButton({ picker(FileChoice.Upload("/srv/demo")) }) {
                                        androidx.compose.material3.Text("Pick")
                                    }
                                }
                                composable("settings") { androidx.compose.material3.Text("Fixture settings") }
                            }
                        }
                    }
                }
            }
            owner.start().resume().visible()
            ui.onNodeWithText("Pick").performClick()
            if (!departure) ui.runOnIdle { unlocked.value = false }
            ui.waitForIdle()
            owner.pause().stop()
            val result = Intent().setData(Uri.parse("content://selected.test/document/1"))
            assertTrue(registry.dispatchResult(code,Activity.RESULT_OK,result))
            owner.restart().start().resume().visible()
            if (!departure) ui.runOnIdle { unlocked.value = true }
            ui.waitForIdle()
            assertEquals(0,prompts)
            assertNotNull(gate.current?.result)
            ui.onNodeWithText("Enter SSH password").assertDoesNotExist()
            ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
            if (departure) {
                val previous = checkNotNull(gate.current).id
                ui.runOnIdle {
                    assertTrue(activity.onKeyShortcut(KeyEvent.KEYCODE_COMMA, KeyEvent(0L,0L,
                        KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_COMMA,0,KeyEvent.META_CTRL_ON)))
                }
                ui.onNodeWithText("Fixture settings").assertIsDisplayed()
                val leftBehind = gate.current
                ui.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
                ui.waitForIdle()
                assertNull(gate.current)
                assertNull(leftBehind)
                ui.onNodeWithText("Reconnect to verified SSH").assertDoesNotExist()
                ui.onNodeWithText("Pick").assertIsDisplayed().performClick()
                ui.waitForIdle()
                assertNotEquals(previous,checkNotNull(gate.current).id)
                assertNull(gate.current?.result)
                assertEquals(0,prompts)
                return
            }
            ui.onNodeWithText("Reconnect to verified SSH").performClick()
            ui.waitForIdle()
            assertEquals(1,prompts) // Withhold approval: no native login or metadata access.
            assertNotNull(gate.current?.result)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun differentWorkspacePinIdentityPrincipalOrLoginCannotAdoptTheSelection() {
        val route = FileScope("id","id","host.test",22u,"demo",pin,true,true,false,
            null,false,SshReauth.Tailscale)
        val gate = SftpHandoff()
        for (other in listOf(route.copy(workspace = "other",id = "other"),
            route.copy(pin = "SHA256:"+"B".repeat(43)),route.copy(user = "other"),
            route.copy(login = SshReauth.PasswordOnce),route.copy(hasPassword = true),
            route.copy(accountFingerprint = "SHA256:"+"C".repeat(43)))) {
            val id = gate.begin(route,FileChoice.FramePng)
            assertTrue(gate.start(id,route))
            gate.receive(id,SftpPick.FramePng,listOf(Uri.parse("content://selected.test/document/png")))
            assertNull(gate.consume(id,other))
            assertNull(gate.current)
        }
        assertFalse(route.copy(port = 2222u).permits(FileChoice.FramePng))
        assertFalse(route.copy(pin = null).permits(FileChoice.Upload("/srv/demo")))
        assertFalse(route.copy(login = SshReauth.Saved).permits(FileChoice.FramePng))
    }

    private fun scenario(password: Boolean, png: Boolean = false, locked: Boolean = false) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        Robolectric.setupContentProvider(FilePickerUiRoboTest.Docs::class.java,"selected.test")
        if (png) shadowOf(activity.packageManager).apply {
            val type = FilePickerUiRoboTest.Docs::class.java
            addOrUpdateProvider(ProviderInfo().apply {
                packageName = activity.packageName
                name = type.name
                authority = "selected.test"
                exported = true
            })
            addIntentFilterForProvider(ComponentName(activity,type),IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        }
        val cfg = HostConfig("id","Demo","host.test",22u,"demo","",true,false,30u,password)
        val info = Remote(cfg.address,22,cfg.user,"","","",true,"",pin)
        val connection = Connection(Host("id","Demo","Linux","",false,info,cfg))
        activity.lifecycle.addObserver(LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_STOP) connection.background()
            if (event == Lifecycle.Event.ON_RESUME) connection.foreground()
        })
        val ticket = ViewModelProvider(activity)[SftpHandoff::class.java]
        val approved = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var code: Int? = null
        var attempts = 0
        var secret: ByteArray? = null
        var retirements = 0
        fun session() = object : Session(NoHandle) {
            var live = true
            override fun connected() = live
            override fun retire() { live = false; retirements++ }
            override suspend fun summary() = Summary("Linux",null,null,null,1uL)
            override suspend fun listRemoteDirectory(path: String) = RemoteDirectory("/srv/demo",emptyList(),false)
        }
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>,
                                        input: I, options: ActivityOptionsCompat?) {
                val action = if (png) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
                assertEquals(action,contract.createIntent(activity,input).action)
                code = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val a = Actions(go = { error("Unexpected navigation") },back = {},panel = {},review = {},
            workspace = "id",save = {},delete = {},unlock = { error("Unexpected unlock") },trust = { _,_,_ -> },
            preview = false,identity = { error("Unexpected identity write") },connection = connection,
            covered = false,recent = emptyList(),record = {},integration = null,servers = emptyList(),
            saveServer = { _,_,_ -> },openServer = {},preferences = LauncherPreferences(null),
            lock = {},canRestore = false,restored = {})
        val vault = VaultLease.owners
        val vaultTicket = if (png || locked) 0L else vault.claim(vault.state.value).also { check(it != 0L) }
        try {
            runBlocking {
                if (password) connection.load { _,_ -> session() }
                else connection.signInTailscale(TailscaleSignIn(scope,{true},{true},{false},{false}) { _,_,_ -> session() })
            }
            val original = checkNotNull(a.verifiedSession)
            assertTrue(FileScope.current(a).permits(FileChoice.FramePng))
            fun approve(host: HostConfig, fingerprint: String): Session {
                assertEquals(cfg,host)
                assertEquals(pin,fingerprint)
                attempts++
                return session()
            }
            val reconnect: @Composable (Actions) -> Unit = { actions ->
                FrameReconnect(actions,{ host,fp,bytes ->
                    check(password)
                    secret = bytes
                    assertArrayEquals("dummy".encodeToByteArray(),bytes)
                    approve(host,fp)
                },{ host,fp,challenge ->
                    check(!password)
                    challenge.requireLogin("0123456789ab")
                    approved.await()
                    approve(host,fp)
                })
            }
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    LauncherTheme {
                        if (!png) Files(a,"Demo",reconnect)
                        else rememberFramePicker(a)?.let { picker ->
                            androidx.compose.foundation.layout.Column {
                                FramePreparation(picker)
                                if (picker.cancelLogin != null) reconnect(a)
                            }
                        }
                    }
                }
            }
            fun press(label: String) {
                ui.onNode(hasText(label) and hasClickAction()).assertIsEnabled().performClick()
                ui.waitForIdle()
            }
            if (!png) {
                // Robolectric's visible Activity is not necessarily its focused window.
                ui.waitForIdle()
                val root = checkNotNull(activity.window.decorView.parent)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(activity.window.decorView.hasWindowFocus())
            }
            press(if (png) "Prepare a PNG export" else "Browse SFTP")
            press(if (png) "Choose PNG" else "Upload")
            val id = checkNotNull(ticket.current).id
            if (!password) owner.pause().stop().restart().start().resume().visible()
            val result = Intent().setData(Uri.parse("content://selected.test/document/" + if (png) "png" else "1"))
            ui.runOnIdle { assertTrue(registry.dispatchResult(checkNotNull(code),Activity.RESULT_OK,result)) }
            ui.waitForIdle()
            assertNull(connection.session)
            assertEquals(id,ticket.current?.id)
            assertNotNull(ticket.current?.result)
            assertEquals(1,retirements)
            assertEquals(0,attempts)
            ui.onNodeWithText("Review upload").assertDoesNotExist()
            ui.onNodeWithText("Reconnect to verified SSH").assertDoesNotExist()
            if (password) {
                ui.onNodeWithText("Use Tailscale SSH").assertDoesNotExist()
                press("Enter SSH password")
                ui.onNode(hasSetTextAction()).performTextInput("dummy")
                press("Connect once")
                assertTrue(checkNotNull(secret).all { it == 0.toByte() })
            } else {
                ui.onNodeWithText("Enter SSH password").assertDoesNotExist()
                press("Use Tailscale SSH")
                assertEquals(0,attempts)
                press("Connect with Tailscale")
                a.preferences.vaultPassword = locked
                viewerWindowFocus(true)
                ui.waitForIdle()
                // A held picker stays manual even after its secure dialog is focused.
                assertNull(shadowOf(activity).nextStartedActivity)
                press("Open Tailscale login")
                assertEquals(Intent.ACTION_VIEW,shadowOf(activity).nextStartedActivity.action)
                owner.pause().stop()
                approved.complete(Unit)
                shadowOf(Looper.getMainLooper()).idle()
                assertNull(connection.session)
                if (locked) {
                    assertNull(ticket.current)
                    assertEquals(0,attempts)
                    owner.restart().start().resume().visible()
                    return
                }
                assertEquals(id,ticket.current?.id)
                owner.restart().start().resume().visible()
                ui.waitForIdle()
                assertNull(connection.session)
                assertEquals(id,ticket.current?.id)
                press("Continue")
            }
            val label = if (png) "PNG prepared" else "Review upload"
            ui.waitUntil(4_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            assertNull(ticket.current)
            assertEquals(1,attempts)
            assertNotSame(original,checkNotNull(a.verifiedSession))
            ui.onNodeWithText(if (png) "review.png" else "/srv/demo/example.txt").assertExists()
            if (!png) {
                ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("renamed.txt")
                ui.onNodeWithText("/srv/demo/renamed.txt").assertExists()
            }
            press(if (png) "Forget" else "Cancel")
            assertEquals(1,attempts)
        } finally {
            connection.close()
            scope.cancel()
            try { owner.pause().stop().destroy() }
            finally { if (vault.beginClose(vaultTicket)) vault.closed(vaultTicket) }
        }
    }
}
