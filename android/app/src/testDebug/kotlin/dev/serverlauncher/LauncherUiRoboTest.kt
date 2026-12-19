package dev.serverlauncher

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.EngineChange
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.ProjectBook
import dev.serverlauncher.data.ProjectLink
import dev.serverlauncher.data.ProjectOptions
import dev.serverlauncher.data.StartPolicy
import dev.serverlauncher.data.Snippet
import dev.serverlauncher.data.QuickHit
import dev.serverlauncher.data.SnippetBook
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.screens.*
import dev.serverlauncher.ui.theme.LauncherTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import uniffi.server_launcher_core.DockerProgress
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.InstalledUnit
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.Remote
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.Summary

/** Debug fixtures only. No real launch, native calls, permissions, network or Termux process. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w412dp-h892dp-port-mdpi")
class LauncherUiRoboTest {
    @get:Rule val ui = createEmptyComposeRule()
    private lateinit var owner: ActivityController<FragmentActivity>
    private val host get() = owner.get()
    private val visible = SemanticsMatcher("visible bounds") { !it.boundsInRoot.isEmpty }

    @Before fun setup() {
        owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        host.enableEdgeToEdge()
    }

    @After fun close() {
        if (::owner.isInitialized) owner.pause().stop().destroy()
    }

    private fun button(label: String) = ui.onNode(hasText(label) and visible and hasClickAction())
    private fun press(label: String) {
        button(label).assertIsEnabled().performClick()
        ui.waitForIdle()
    }
    private fun expect(label: String) {
        ui.onAllNodes(hasText(label) and visible).onFirst().assertIsDisplayed()
    }

    @Test fun previewInventoryReflectsTheFixtureWithoutStartingAProbe() {
        host.setContent { Fixtures(Page.Servers) }
        expect("Storefront")
        expect("Listening · 2")
        expect("No listener · 1")
        ui.onNodeWithContentDescription("Find a server, group, port or path").performTextReplacement("3030")
        expect("Inventory")
        ui.onNodeWithText("Storefront").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear search").performClick()
        press("Storefront")
        expect("Overview")
        expect("Configured port")
        expect("5173")
        ui.onNodeWithText("CPU time · total").assertDoesNotExist()
        press("Actions")
        expect("Commands")
    }

    @Test fun dashboardToProjectsRejectsAnEmptyDraft() {
        host.setContent { Fixtures() }
        expect("Atlas")
        press("Servers")
        press("Add server")
        press("Save server")
        expect("Check project settings")
        press("Cancel")
        expect("Add server")
    }

    @Test fun addServerKeepsDraftAcrossRealEditorTabsAndDoesNotOfferUnsavedOptions() {
        host.setContent { Fixtures(Page.Servers) }
        press("Add server")
        ui.onNode(hasContentDescription("Display name") and hasSetTextAction()).performTextReplacement("Fixture draft")
        press("Options")
        expect("Save the server before editing its project options.")
        ui.onNodeWithText("Save server").assertDoesNotExist()
        ui.onNodeWithText("Restart on failure").assertDoesNotExist()
        press("Back to Basics")
        ui.onNode(hasContentDescription("Display name") and hasSetTextAction()).assertTextEquals("Fixture draft")
        press("Launch")
        expect("Launch settings")
        ui.onNode(hasContentDescription("Command to send") and hasSetTextAction()).assertTextEquals("npm run dev")
        press("Cancel")
        ui.onNodeWithText("Fixture draft").assertDoesNotExist()
        expect("Add server")
    }

    @Test fun editingPortRetargetsLoopbackButNotASelectedNodeFile() {
        host.setContent { Fixtures(Page.Servers) }
        press("Add server")
        fun port(text: String) = ui.onNode(hasContentDescription("Port") and hasSetTextAction())
            .performTextReplacement(text)
        fun launch() = ui.onAllNodes(hasText("Launch") and hasClickAction()).onFirst().performClick()
        fun command() = ui.onNode(hasContentDescription("Command to send") and hasSetTextAction())
        port("8080")
        launch()
        button("Python · loopback only").performScrollTo().performClick()
        command().assertTextEquals("python3 -m http.server 8080 --bind 127.0.0.1")
        button("Basics").performScrollTo().performClick()
        port("")
        port("3000")
        launch()
        command().assertTextEquals("python3 -m http.server 3000 --bind 127.0.0.1")
        button("Node.js").performScrollTo().performClick()
        button("Basics").performScrollTo().performClick()
        port("4000")
        launch()
        command().assertTextEquals("node index.js")
        press("Cancel")
    }

    @Test fun remoteHomeRoutesToManagedPortsAndFullListeners() {
        host.setContent { Fixtures(Page.Home) }
        expect("Host controls")
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        press("Ports")
        ui.onNode(hasText("Home") and tab).assertIsSelected()
        ui.onNode(hasText("Managed") and tab).assertIsSelected()
        press("Storefront")
        expect("Port 5173")
        ui.onNode(hasContentDescription("Back") and visible).performClick()
        expect("Ports")
        press("Home")
        press("Listeners")
        expect("Listening ports")
        ui.onNode(hasText("All ports") and tab).assertIsSelected()
        press("Home")
        press("systemd")
        expect("systemd")
        press("Home")
        ui.onNode(hasText("Activity logs") and hasClickAction()).performScrollTo().performClick()
        expect("Activity logs")
    }

    @Test fun installedFilesSeparateStartupFromPresetAndDoNotLaunchTemplates() {
        var selected: String? = null
        host.setContent {
            LauncherTheme {
                androidx.compose.foundation.layout.Column {
                    InstalledServiceRow(InstalledUnit("worker@.service", "static", null)) { selected = it }
                    InstalledServiceRow(InstalledUnit("notes.service", "disabled", "enabled")) { selected = it }
                }
            }
        }
        expect("Startup: disabled · Preset: enabled")
        ui.onNodeWithText("worker@.service").assertHasNoClickAction()
        press("notes.service")
        check(selected == "notes.service")
    }

    @Test fun sensitiveRoutesReachTheirRealContent() {
        var page by mutableStateOf(Page.Security)
        host.setContent { key(page) { Fixtures(page) } }
        listOf(Page.Security to "App lock", Page.Files to "Transfers", Page.Apps to "Apps",
            Page.Http to "HTTP requests", Page.Desktop to "Remote desktop",
            Page.Console to "Commands", Page.Settings to "Appearance").forEach { (route, expected) ->
            ui.runOnIdle { page = route }
            expect(expected)
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
    fun compactLightWithLargeTextKeepsPrimaryActionsReachable() {
        val prefs = LauncherPreferences(null).apply { appearance(Appearance(theme = 1, size = 2)) }
        host.setContent { Shell(emptyList(), linked = false, preferences = prefs) }
        press("Servers")
        press("Add server")
        button("Save server").assertIsDisplayed()
        press("Cancel")
        press("Home")
        expect("systemd")
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.onAllNodes(tab).assertCountEquals(6)
        listOf("Home", "Servers", "Console", "Docker", "Sensors", "Apps").forEach {
            ui.onNode(tab and hasText(it)).assertIsDisplayed()
        }
        press("Apps")
        ui.onNode(hasText("Apps") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun desktopThemeChoicesStayReachableWithoutRenumberingSavedAppearance() {
        val prefs = LauncherPreferences(null).apply { appearance(Appearance(theme = 1,accent = 1,size = 2)) }
        host.setContent { Shell(emptyList(),linked = false,start = Page.Appearance,preferences = prefs) }
        ui.onNodeWithText("Light").performScrollTo().assertIsSelected()
        ui.onNodeWithText("Nord").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Theme accent").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Jade").performScrollTo().assertIsSelected()
        check(prefs.appearance == Appearance(theme = 7,accent = 1,size = 2))
        ui.onNodeWithText("Catppuccin Latte").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Catppuccin Latte").performScrollTo().assertIsSelected()
        check(prefs.appearance == Appearance(theme = 5,accent = 1,size = 2))
        press("Reset defaults")
        ui.onNodeWithText("Midnight").performScrollTo().assertIsSelected()
        check(prefs.appearance == Appearance())
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
    fun customAccentPreviewIsNotSavedAndResetRestoresPreviousPreset() {
        val saved = host.getSharedPreferences("accent-fixture",android.content.Context.MODE_PRIVATE)
        saved.edit().putInt("theme",5).putInt("accent",1).putString("accentRgb","invalid type").commit()
        val prefs = LauncherPreferences(saved)
        check(prefs.appearance == Appearance(theme = 5,accent = 1))
        host.setContent { Shell(emptyList(),linked = false,start = Page.Appearance,preferences = prefs) }
        val entry = ui.onNodeWithContentDescription("Hex color")
        entry.performScrollTo().performTextReplacement("#ff102030")
        val use = ui.onNode(hasText("Use custom accent") and hasClickAction())
        use.performScrollTo().assertIsNotEnabled()
        entry.performScrollTo().performTextReplacement("#102030")
        ui.onNodeWithText("Preview #102030").performScrollTo().assertIsDisplayed()
        check(prefs.appearance.customAccent == null)
        check(LauncherPreferences(saved).appearance == Appearance(theme = 5,accent = 1))
        use.performScrollTo().assertIsEnabled().performClick()
        ui.waitForIdle()
        check(LauncherPreferences(saved).appearance == Appearance(theme = 5,accent = 1,customAccent = 0x102030))
        ui.onNode(hasText("Use preset accent") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("Jade").performScrollTo().assertIsSelected()
        check(!saved.contains("accentRgb"))
        check(LauncherPreferences(saved).appearance == Appearance(theme = 5,accent = 1))
    }

    @Test @Config(qualifiers = "en-rUS-w940dp-h500dp-land-mdpi")
    fun landscapeRemoteHomeOpensToolsDrawerAndProjects() {
        host.setContent { Fixtures() }
        val remoteHome = ui.onNode(hasText("Atlas") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        remoteHome.assertIsDisplayed()
        ui.onNode(hasText("Listeners") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        expect("Listening ports")
        press("Home")
        remoteHome.assertIsDisplayed()

        ui.onNode(hasContentDescription("Workspaces") and visible).assertIsDisplayed().performClick()
        val drawer = ui.onNodeWithText("Choose where actions run")
        drawer.assertIsDisplayed()
        ui.onNode(hasContentDescription("Back") and visible).assertIsDisplayed().performClick()
        drawer.assertIsNotDisplayed()
        remoteHome.assertIsDisplayed()

        press("Servers")
        expect("Add server")
        ui.onNode(hasText("Storefront") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        expect("Overview")
    }

    private fun reviewActions(
        workspace: String = "fixture", preview: Boolean = false, servers: List<SavedServer> = emptyList(),
        review: (Int) -> Unit = {}, open: (Int) -> Unit = {}, record: (String) -> Unit = {},
        peer: Connection? = null,
    ) = Actions(
        go = {}, back = {}, panel = {}, review = review, workspace = workspace,
        save = { error("Unexpected save") }, delete = { error("Unexpected delete") },
        unlock = {}, trust = { _, _, _ -> error("Unexpected trust") }, preview = preview,
        identity = {}, connection = peer, covered = false, recent = emptyList(),
        record = record, integration = null, servers = servers,
        saveServer = { _, _, _ -> error("Unexpected save") }, openServer = open,
        preferences = LauncherPreferences(null), lock = {}, canRestore = false, restored = {}
    )

    @Test fun quickRoutesLocalAndSshProjectsWithoutExposingPlansInPreview() {
        val plans = listOf(SavedServer("Design guide", 8080u, "private", "npm run package"))
        var route = ""
        var workspace by mutableStateOf("fixture")
        val history = mutableListOf<String>()
        host.setContent {
            val a = reviewActions(workspace, workspace == "preview", plans,
                { route = "local:$it" }, { route = "ssh:$it" }, { history += it })
            LauncherTheme { Quick(a, "Test", null) }
        }
        ui.onNode(hasText("npm run package", substring = true)).assertDoesNotExist()
        check(route.isEmpty())
        press("Design guide")
        check(route == "ssh:8080" && history.isEmpty())
        ui.runOnIdle { workspace = "phone" }
        press("Design guide")
        check(route == "local:8080" && history == listOf("run_phone_8080"))
        ui.runOnIdle { workspace = "preview" }
        ui.onNode(hasSetTextAction()).performTextReplacement("Design")
        expect("No matching projects, commands, scripts or tools.")
        ui.onNode(hasText("Design guide")).assertDoesNotExist()
    }

    @Test fun quickSnippetRowsPassOnlyTheChosenIdentityAndKindToReview() {
        val script = QuickHit("same", "Build image", "Build")
        val command = QuickHit("same", "Build web", "Build")
        val picked = mutableListOf<Pair<QuickHit, Boolean>>()
        host.setContent {
            LauncherTheme {
                LazyColumn {
                    quickSection(listOf(command), false, "Review") { hit, type -> picked.add(hit to type) }
                    quickSection(listOf(script), true, "Review") { hit, type -> picked.add(hit to type) }
                }
            }
        }
        expect("Build web")
        check(picked.isEmpty())
        press("Build image")
        press("Build web")
        check(picked == listOf(script to true, command to false))
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
    fun savedCommandEditorCopiesTheWholeCurrentDraftWithoutSavingOrRunning() = checkCommandCopy(false)

    @Test @Config(qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
    fun heldCommandCopyCannotOutliveFocusVaultOrTheExactSshSession() = checkCommandCopy(true)

    private fun checkCommandCopy(retire: Boolean) {
        val config = HostConfig("fixture","Test","ssh.invalid",22u,"tester","",true,false,30u,true)
        val pin = "SHA256:" + "A".repeat(43)
        val info = Remote(config.address,22,config.user,"","","",true,"",pin)
        val route = Connection(Host(config.id,config.name,"Linux","",false,info,config))
        fun peer() = object : Session(NoHandle) {
            private var live = true
            override fun connected() = live
            override fun retire() { live = false }
            override suspend fun summary() = Summary("Test",null,null,null,1uL)
        }
        fun adopt(replacement: Session) = runBlocking {
            route.load { reviewed,key ->
                check(reviewed == config && key == pin)
                replacement
            }
        }
        val actions = if (retire) reviewActions(peer = route) else reviewActions()
        val book = SnippetBook(null,emptyList())
        var draft by mutableStateOf(Snippet("edit","Build",source = ""))
        val vault = VaultLease.owners
        var ticket = vault.claim(vault.state.value).also { check(it != 0L) }
        val clipboard = requireNotNull(host.getSystemService(ClipboardManager::class.java))
        fun focus(value: Boolean) {
            ui.runOnIdle {
                val root = checkNotNull(host.window.decorView.parent)
                Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(value)
            }
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
        }
        fun clip() = clipboard.primaryClip?.getItemAt(0)?.text.toString()
        fun sentinel() = clipboard.setPrimaryClip(ClipData.newPlainText("fixture","untouched"))
        try {
            if (retire) adopt(peer())
            ui.runOnUiThread { sentinel() }
            host.setContent {
                LauncherTheme {
                    SnippetEditor(actions,"Test",book,"commands",false,draft,0,true,
                        { draft = it },{ error("Copy must not save or close the editor") },
                        { error("Copy must not review or run the command") })
                }
            }
            ui.waitForIdle()
            focus(true)
            val copy = ui.onNodeWithContentDescription("Copy command")
            fun held() = checkNotNull(copy.assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            copy.performScrollTo().assertIsNotEnabled()
            val editor = ui.onNode(hasContentDescription("Command to send") and hasSetTextAction())
            val full = "  printf %s " + "0123456789".repeat(120) + " tail  "
            editor.performScrollTo().performTextReplacement(full)
            check(clip() == "untouched")
            copy.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            check(clip() == full)
            check(clipboard.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            val next = "  changed current value  "
            editor.performTextReplacement(next)
            copy.performScrollTo()
            if (retire) {
                val blurred = held()
                ui.runOnIdle { sentinel() }
                focus(false)
                ui.runOnIdle {
                    check(host.lifecycle.currentState == Lifecycle.State.RESUMED)
                    check(!host.window.decorView.hasWindowFocus())
                    blurred()
                }
                focus(true)
                ui.runOnIdle { blurred() }
                check(clip() == "untouched")

                val paused = held()
                owner.pause()
                check(host.lifecycle.currentState == Lifecycle.State.STARTED)
                ui.runOnIdle { paused() }
                owner.resume().visible()
                focus(true)
                ui.runOnIdle { paused() }
                check(clip() == "untouched")

                val oldPeer = held()
                ui.runOnIdle {
                    val previous = checkNotNull(route.session)
                    val replacement = peer()
                    route.close()
                    adopt(replacement)
                    check(route.session === replacement && route.session !== previous)
                    oldPeer()
                }
                ui.waitForIdle()
                check(clip() == "untouched")

                val oldVault = held()
                ui.runOnIdle {
                    check(vault.beginClose(ticket) && vault.closed(ticket))
                    ticket = vault.claim(vault.state.value).also { check(it != 0L) }
                    oldVault()
                }
                ui.waitForIdle()
                check(clip() == "untouched")
            }
            copy.assertIsEnabled().performClick()
            check(clip() == next)
            editor.assertTextEquals(next)
            check(draft.source == next && shadowOf(host).nextStartedActivity == null)
        } finally {
            route.close()
            if (vault.beginClose(ticket)) vault.closed(ticket)
        }
    }

    @Test fun folderEditorLocksTheWorkingDirectoryAndOnlyRequestsReview() {
        val actions = reviewActions()
        val book = SnippetBook(null, emptyList())
        val draft = Snippet("edit", "Build", directory = "apps/demo", source = "npm run build")
        var requested: Snippet? = null
        host.setContent {
            LauncherTheme {
                SnippetEditor(actions, "Test", book, "commands", false, draft, 0, true,
                    { error("Unexpected edit") }, {}, { requested = it }, fixedFolder = true)
            }
        }
        expect("apps/demo")
        ui.onNode(hasText("apps/demo") and hasSetTextAction()).assertDoesNotExist()
        check(requested == null)
        press("Review command")
        check(requested == draft)
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h570dp-port-mdpi")
    fun journalKeepsControlsVisibleAndSavesOnlyTheReviewedSnapshot() {
        val actions = reviewActions()
        val original = (0 until 400).joinToString("\n") { "Service event $it" }
        var content by mutableStateOf(original)
        var saved: String? = null
        val feed = JournalFollow()
        host.setContent {
            LauncherTheme(Appearance(theme = 1, size = 2)) {
                JournalOutput(actions, RemoteRead(content), feed, { saved = it })
            }
        }
        ui.onNode(hasContentDescription("Refresh interval · 5 s")).performClick()
        press("30 s")
        check(feed.seconds == 30 && !feed.enabled)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(13)
        expect("Follow output")
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("Follow output", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        check(layout.lineCount <= 2 && (0 until layout.lineCount).none(layout::isLineEllipsized))
        ui.onNode(hasContentDescription("Save visible journal")).assertIsDisplayed().performClick()
        expect("Save visible journal")
        ui.runOnIdle { content = "A later entry must not leak into an approved snapshot" }
        check(saved == null)
        press("Save")
        check(saved == original)
    }

    @Test fun savedProjectLinksRequireReviewBeforeAnyHandoff() {
        val docs = ProjectLink("Docs", "https://docs.example.org/v1/")
        host.setContent { LauncherTheme { SavedProjectLinks(listOf(docs)) } }
        expect("Docs")
        check(shadowOf(host).nextStartedActivity == null)
        press("Docs")
        expect("Open on this phone?")
        ui.onNode(hasText(docs.url, substring = true) and hasText("SSH connection", substring = true))
            .assertIsDisplayed()
        press("Cancel")
        check(shadowOf(host).nextStartedActivity == null)
    }

    @Test fun projectLinksSaveOnlyAfterExplicitValidationAndPreserveOtherSettings() {
        val id = "a".repeat(32)
        val server = SavedServer("Demo", 8080u, "apps/demo", "npm start")
        val options = ProjectOptions(policy = StartPolicy(true, 5, 30), observePort = true, group = "Demos")
        var book by mutableStateOf(ProjectBook.decode(ProjectBook.decode(null).replacement(id, options)))
        var writes = 0
        var editing by mutableStateOf(false)
        host.setContent {
            LauncherTheme {
                val record = ProjectRecord(id, book)
                if (!editing) SavedProjectLinks(record.options.links, edit = { editing = true })
                else ProjectLinksEditor(reviewActions(), server, record, "Fixture", close = { editing = false },
                    persist = { changed ->
                        check(changed.copy(links = emptyList()) == options)
                        book = ProjectBook.decode(book.replacement(id, changed))
                        writes++
                    })
            }
        }
        press("Edit links")
        expect("No links saved for this project.")
        press("Add link")
        ui.onNode(hasContentDescription("Title")).performTextReplacement("Docs")
        val address = ui.onNode(hasContentDescription("HTTPS URL"))
        address.performTextReplacement("https://guest@example.org")
        press("Save links")
        expect("Give each link a title and a unique public HTTPS address.")
        check(writes == 0)
        address.performTextReplacement("https://docs.example.org/v1/")
        press("Save links")
        expect("Docs")
        check(writes == 1 && shadowOf(host).nextStartedActivity == null)
        press("Edit links")
        address.assertTextEquals("https://docs.example.org/v1/")
        address.performTextReplacement("https://elsewhere.example.org/")
        press("Cancel")
        expect("Discard link changes?")
        press("Keep editing")
        address.assertTextEquals("https://elsewhere.example.org/")
        press("Cancel")
        press("Discard")
        press("Edit links")
        address.assertTextEquals("https://docs.example.org/v1/")
        ui.onNodeWithContentDescription("Remove link 1").performClick()
        press("Save links")
        expect("No links saved for this project.")
        check(writes == 2 && shadowOf(host).nextStartedActivity == null)
    }

    @Test fun doubleSubmissionRunsOnlyOnce() = checkReview(interrupted = false)

    @Test fun resultSearchTreatsPunctuationLiterallyAndKeepsBothStreamsDistinct() {
        val result = ExecutionOutput("alpha\nout [x]", "beta\nerr [X]", 3)
        host.setContent { LauncherTheme { ExecutionResult("Demo", result) {} } }
        expect("Exit code 3")
        val search = ui.onNode(hasSetTextAction())
        search.performTextReplacement("[X]")
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText("Filtered view · matching lines only").fetchSemanticsNodes().isNotEmpty()
        }
        expect("Standard output")
        expect("out [x]")
        expect("Standard error")
        expect("err [X]")
        search.performTextReplacement(".*")
        ui.waitUntil(5_000) { ui.onAllNodesWithText("No matching lines").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("out [x]").assertDoesNotExist()
        search.performTextClearance()
        expect("alpha\nout [x]")
    }

    @Test fun returningFromBackgroundRequiresFreshReview() = checkReview(interrupted = true)
    @Test fun stoppingWaitDoesNotReleaseInFlightTaskOrAcceptItsLateReply() =
        checkReview(interrupted = false, stop = true)

    @Test fun stoppingADockerWatchFromLogsKeepsCapturedOutputWithoutClaimingCancellation() {
        val reply = CompletableDeferred<Unit>()
        val capture = DockerProgress(2uL, "Docker output already captured", "warning already captured", true)
        val capturedText = capture.stdout + "\n" + capture.stderr
        var released = 0
        var invoked = 0
        var delivered = 0
        var completed by mutableStateOf<ExecutionOutput?>(null)
        val request = WorkRequest("fixture", ActivityKind.Docker, R.string.project_warning, { true }) {
            PreparedWork("Synthetic Docker preview", { released++ },
                progress = { revision -> capture.takeIf { it.revision > revision } }) {
                invoked++
                withContext(NonCancellable) { reply.await() }
                ExecutionOutput("A later successful reply", exitCode = 0L)
            }
        }
        val actions = reviewActions()
        host.setContent {
            LauncherTheme {
                val result = completed
                if (result == null) WorkReview(actions, "Test", request, docker = EngineChange.Pull) {
                    delivered++
                    completed = it
                } else DockerJobDetails("Test", EngineJob(EngineChange.Pull,1,result)) {}
            }
        }
        try {
            ui.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                ui.onAllNodesWithText("Synthetic Docker preview").fetchSemanticsNodes().isNotEmpty()
            }
            press("Run once")
            press("Logs")
            ui.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idleFor(800, TimeUnit.MILLISECONDS)
                ui.onAllNodesWithText(capturedText).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Cancel job").assertDoesNotExist()
            val stop = button("Stop waiting").assertIsDisplayed().fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action!!
            ui.runOnIdle { stop(); stop() }
            expect("Outcome unknown")
            expect("Receipt recorded")
            ui.onNodeWithText("Finished").assertDoesNotExist()
            press("Open captured output")
            expect(capturedText)
            check(completed == ExecutionOutput(capture.stdout,capture.stderr,truncated = true))
            check(released == 0 && invoked == 1 && delivered == 1)
        } finally { reply.complete(Unit) }
        ui.waitUntil(15_000) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            released == 1
        }
        check(released == 1 && invoked == 1 && delivered == 1 && completed?.exitCode == null)
        expect(capturedText)
        ui.onNodeWithText("A later successful reply").assertDoesNotExist()
    }

    private fun checkReview(interrupted: Boolean, stop: Boolean = false) {
        var released = 0
        var invoked = 0
        var delivered = 0
        val reply = CompletableDeferred<Unit>()
        var completed by mutableStateOf<ExecutionOutput?>(null)
        val loadingFrame = CountDownLatch(1)
        val request = WorkRequest("fixture", ActivityKind.Command, R.string.project_warning, { true }) {
            check(loadingFrame.await(15, TimeUnit.SECONDS))
            PreparedWork("Synthetic preview", { released++ }) {
                invoked++
                if (stop) withContext(NonCancellable) { reply.await() }
                ExecutionOutput("Synthetic success", exitCode = 0L)
            }
        }
        val actions = reviewActions()
        host.setContent {
            LauncherTheme {
                val result = completed
                if (result == null) WorkReview(actions, "Test", request) { delivered++; completed = it }
                else ExecutionResult("Test", result) {}
            }
        }
        // Exercise loading and ready as distinct frames; never submit while preparation is pending.
        try {
            expect("Preparing exact command…")
            button("Run once").assertIsNotEnabled()
        } finally {
            loadingFrame.countDown()
        }
        ui.waitUntil(15_000) {
            // A dispatcher handoff may queue an Android frame after preparation.
            // A plain idle() cannot process a frame scheduled for a future vsync.
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            ui.onAllNodes(hasText("Synthetic preview")).fetchSemanticsNodes().isNotEmpty()
        }
        val run = button("Run once").assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        check(invoked == 0)
        if (interrupted) {
            owner.pause().resume()
            expect("Run not available")
            // Even a queued pre-pause callback must not submit the now-stale action.
            ui.runOnIdle { run() }
            check(invoked == 0 && released == 1)
        } else if (stop) {
            try {
                ui.runOnIdle { run() }
                val leave = button("Stop waiting").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                ui.runOnIdle { leave(); leave() }
                expect("Result unknown")
                check(released == 0 && invoked == 1 && delivered == 1)
            } finally {
                reply.complete(Unit)
            }
            ui.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                released == 1
            }
            check(released == 1 && delivered == 1 && completed?.exitCode == null)
            expect("Result unknown")
        } else {
            ui.runOnIdle { run(); run() }
            expect("Synthetic success")
            check(invoked == 1 && released == 1)
        }
    }
}
