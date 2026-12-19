package dev.serverlauncher.ui.screens

import android.app.Activity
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Shell
import java.io.ByteArrayOutputStream
import java.io.File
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

/** Real Servers tab, a synthetic saved host and the actual CreateDocument contract. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36],qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class ProjectDockerizeRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    private enum class Return { SameVisit, Replacement, RetiredReplacement, ExplicitDisconnect }
    @Test fun chosenProjectPreviewsAndSavesOneGeneratedFileWithoutAnSshWrite() = exercise(Return.SameVisit)
    @Test fun chooserReturnCannotSaveUnderAReplacementVerifiedSession() = exercise(Return.Replacement)
    @Test fun chooserReturnCannotSaveAfterReplacementAlsoDisconnects() = exercise(Return.RetiredReplacement)
    @Test fun chooserReturnCannotSaveAfterExplicitDisconnect() = exercise(Return.ExplicitDisconnect)

    private fun exercise(scenario: Return) {
        val property = "uniffi.component.server_launcher_core.libraryOverride"
        val path = System.getenv("LAUNCHER_HOST_CORE")
        assumeTrue("Optional host UniFFI library",!path.isNullOrBlank())
        val library = File(requireNotNull(path))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val previous = System.getProperty(property)
        System.setProperty(property,library.absolutePath)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val vault = VaultLease.owners
        val ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val config = HostConfig("recipe-host","Recipe host","recipe.fixture.invalid",22u,"demo","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val saved = SavedServer("Fixture storefront",5173u,"/srv/storefront","npm run dev")
        val initial = Workspaces(hosts = listOf(config),active = config.id,recent = emptyList(),
            servers = listOf(saved),identities = emptyMap(),pins = mapOf(config.id to pin))
        val preferences = LauncherPreferences(null).apply { startup(Page.Home,connect = false,check = false) }
        val auth = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var route: Connection? = null
        val prepares = AtomicInteger()
        fun peer() = object : Session(NoHandle) {
            override fun connected() = !uniffiIsDestroyed
            override fun retire() = Unit
            override suspend fun summary() = Summary("Fixture",null,null,null,1uL)
            override fun metrics(listener: MetricListener): MetricsStream {
                listener.ended()
                return MetricsStream(NoHandle)
            }
            override suspend fun listeners(): List<SocketRow> = emptyList()
            override suspend fun unitDetails(user: Boolean,name: String,view: UnitView) = ""
            override fun prepareDockerRecipe(directory: String,image: String,port: UShort,development: Boolean): ReviewedTask? {
                prepares.incrementAndGet()
                error("A project template preview must not prepare SSH publication")
            }
        }
        var chooser: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I,O> onLaunch(requestCode: Int,contract: ActivityResultContract<I,O>,input: I,
                                        options: ActivityOptionsCompat?) {
                check(chooser == null)
                val generated = contract.createIntent(activity,input)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT,generated.action)
                assertEquals("text/plain",generated.type)
                assertEquals("compose.yaml",generated.getStringExtra(Intent.EXTRA_TITLE))
                assertEquals(setOf(Intent.EXTRA_TITLE),generated.extras?.keySet())
                chooser = requestCode
            }
        }
        val caller = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(800)
            ui.waitForIdle()
        }
        fun focus() {
            Shadow.extract<ShadowViewRootImpl>(checkNotNull(activity.window.decorView.parent)).callWindowFocusChanged(true)
            settle()
        }
        fun signIn(session: Session) {
            val owner = checkNotNull(route)
            ui.runOnIdle { auth.launch { owner.load(unlocked = true) { reviewed,expected ->
                assertEquals(config,reviewed)
                assertEquals(pin,expected)
                session
            } } }
            ui.waitUntil(5_000) { route?.session === session }
            settle()
        }
        fun action(label: Int) = ui.onNode(hasText(activity.getString(label)) and hasClickAction())

        try {
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides caller) {
                    Shell(emptyList(),linked = false,initial = initial,preferences = preferences,
                        observeConnection = { route = it })
                }
            }
            settle()
            focus()
            val servers = activity.resources.getStringArray(R.array.nav)[1]
            ui.onNode(hasText(servers) and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
                .assertIsDisplayed().performClick()
            settle()
            ui.onNode(hasText(saved.name) and hasClickAction()).assertIsDisplayed().performClick()
            settle()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(activity.getString(R.string.project_overview_folder)).fetchSemanticsNodes().isNotEmpty()
            }
            action(R.string.recipe_project_title).assertDoesNotExist()
            val first = peer()
            signIn(first)
            action(R.string.recipe_project_title).performScrollTo().assertIsDisplayed().performClick()
            ui.onNode(hasContentDescription(activity.getString(R.string.recipe_port)) and hasSetTextAction())
                .performScrollTo().assertTextEquals("5173")
            assertNull(chooser)
            action(R.string.recipe_preview).assertIsDisplayed().performClick()
            ui.onNode(hasText("compose.yaml") and hasClickAction()).performScrollTo().performClick()
            ui.onNodeWithText("127.0.0.1:5173:80",substring = true).assertExists()
            action(R.string.recipe_write).assertDoesNotExist()
            assertNull(chooser)
            assertEquals(0,prepares.get())

            action(R.string.recipe_save).assertIsDisplayed().performClick()
            val request = checkNotNull(chooser)
            action(R.string.recipe_save).assertIsDisplayed().performClick()
            assertEquals(request,chooser)
            val sameOwner = route
            controller.pause().stop()
            assertNull(route?.session)
            controller.restart().start().resume().visible()
            settle()
            if (scenario == Return.Replacement || scenario == Return.RetiredReplacement) signIn(peer())
            if (scenario == Return.RetiredReplacement) {
                controller.pause().stop()
                controller.restart().start().resume().visible()
                settle()
                assertNull(route?.session)
            } else if (scenario == Return.ExplicitDisconnect) {
                ui.runOnIdle { checkNotNull(route).close() }
            }
            assertSame(sameOwner,route)
            ui.onNodeWithText("127.0.0.1:5173:80",substring = true).assertDoesNotExist()
            val uri = Uri.parse("content://recipe.fixture/selected-compose")
            val bytes = ByteArrayOutputStream()
            val opened = AtomicInteger()
            shadowOf(activity.contentResolver).registerOutputStreamSupplier(uri) {
                opened.incrementAndGet()
                bytes
            }
            ui.runOnIdle { assertTrue(registry.dispatchResult(request,Activity.RESULT_OK,Intent().setData(uri))) }
            if (scenario != Return.SameVisit) {
                ui.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == activity.getString(R.string.document_write_error) }
                assertEquals(0,opened.get())
            } else {
                val expected = checkNotNull(dockerRecipe("web:local",5173u,false)).compose
                ui.waitUntil(5_000) { bytes.size() >= expected.toByteArray().size }
                assertEquals(expected,bytes.toString("UTF-8"))
                assertEquals(1,opened.get())
            }
            assertEquals(0,prepares.get())
        } finally {
            auth.cancel()
            try { controller.pause().stop().destroy() }
            finally {
                if (vault.beginClose(ticket)) vault.closed(ticket)
                previous?.let { System.setProperty(property,it) } ?: System.clearProperty(property)
            }
        }
    }
}
