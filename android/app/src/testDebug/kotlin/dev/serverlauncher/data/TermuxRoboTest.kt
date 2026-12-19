package dev.serverlauncher.data
import android.app.*
import android.content.*
import android.content.pm.*
import android.os.Bundle
import android.os.Looper
import java.io.File
import java.time.Duration
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowLooper

private const val PKG = "com.termux"
private const val RUN = PKG + ".RUN_COMMAND"
private val SERVICE = ComponentName(PKG, "com.termux.app.RunCommandService")
internal class CapturingTermuxContext(app: Context) : ContextWrapper(app) {
    var granted = true
    var reject = false
    var denyForeground = false
    var startReply: ((Intent) -> ComponentName?)? = null
    var starts = 0
    val sent = mutableListOf<Intent>()
    val activityStarts = mutableListOf<ComponentName>()
    override fun startActivity(intent: Intent) { activityStarts += requireNotNull(intent.component) }
    override fun checkSelfPermission(permission: String): Int {
        check(permission == PERMISSION)
        return if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    }
    override fun startService(service: Intent): ComponentName = throw AssertionError("No background fallback")
    override fun startForegroundService(service: Intent): ComponentName? {
        starts++
        if (denyForeground) throw IllegalStateException("Synthetic foreground service denial")
        if (reject) throw SecurityException("Synthetic denied")
        val expected = requireNotNull(service.component)
        val reply = startReply
        val result = if (reply != null) reply(service) else expected
        if (result == expected) sent.add(service)
        return result
    }
}
internal abstract class TermuxFixture {
    protected lateinit var fake: CapturingTermuxContext
    protected lateinit var integration: Termux
    protected var visible = true
    @Suppress("DEPRECATION") // The shadow only needs a synthetic permission record.
    protected fun install(owner: String = PKG, exposure: Boolean = true, time: Long = 22,
                        permission: Int = PermissionInfo.PROTECTION_DANGEROUS, suspended: Boolean = false) {
        val manager = shadowOf(fake.packageManager)
        val ai = ApplicationInfo().also {
            it.name = PKG; it.packageName = PKG; it.uid = 20123; it.enabled = true; it.targetSdkVersion = 28
            if (suspended) it.flags = it.flags or ApplicationInfo.FLAG_SUSPENDED
        }
        manager.installPackage(PackageInfo().apply {
            packageName = PKG; applicationInfo = ai; versionName = "0.118.3"
            firstInstallTime = 11; lastUpdateTime = time
            services = arrayOf(ServiceInfo().also {
                it.packageName = PKG; it.name = SERVICE.className; it.applicationInfo = ai
                it.enabled = true; it.exported = exposure; it.permission = PERMISSION
            })
        })
        manager.addPermissionInfo(PermissionInfo().also {
            it.name = PERMISSION; it.packageName = owner; it.protectionLevel = permission
        })
    }
    @Before fun setup() {
        fake = CapturingTermuxContext(RuntimeEnvironment.getApplication())
        install()
        fake.getSharedPreferences("integration", 0).edit().putString("linkedInstall", "20123:11:22").commit()
        integration = Termux(fake) { visible }
        integration.refresh()
        assertTrue("installed", integration.installed)
        assertTrue("permission", integration.allowed)
        assertTrue("link", integration.linked)
    }
    @After fun finish() { integration.retire() }
    protected fun data(out: String = "hello\n", code: Int = 0) = Bundle().apply {
        putInt("err", -1); putInt("exitCode", code); putString("stdout", out); putString("stderr", "")
        putString("stdout_original_length", out.length.toString()); putString("stderr_original_length", "0")
    }
    protected fun receipt(index: Int = fake.sent.lastIndex) =
        requireNotNull(fake.sent[index].getParcelableExtra(RUN + "_PENDING_INTENT", PendingIntent::class.java))
    protected fun deliver(bundle: Bundle, index: Int = fake.sent.lastIndex) {
        val intent = Intent(shadowOf(receipt(index)).savedIntent).putExtra("result", bundle)
        CommandResult().onReceive(fake, intent)
        ShadowLooper.idleMainLooper()
    }
    protected fun respond(reply: Bundle) {
        val callback = receipt()
        // AGP's isolated test-host manifest omits app components. Exercise the actual receiver,
        // real one-shot PendingIntent and framework fill-in Bundle, not a direct callback stub.
        val receiver = CommandResult()
        val filter = IntentFilter(requireNotNull(shadowOf(callback).savedIntent.action))
        fake.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        try {
            callback.send(fake, Activity.RESULT_OK, Intent().putExtra("result", reply))
            ShadowLooper.idleMainLooper()
        } finally { fake.unregisterReceiver(receiver) }
    }
    protected val policy = "RunCommandService requires `allow-external-apps` property to be set to `true` in `~/.termux/termux.properties` file."
    protected fun refusal() = data("").apply {
        putInt("err", 2); remove("exitCode"); putString("errmsg", "Error 2\nError: $policy")
    }

    protected fun withHostCore(block: () -> Unit) {
        // Only optional JNI tests need this. Point LAUNCHER_HOST_CORE at a trusted local host build
        // of the same revision, not the Android .so. Never start a real Termux service.
        val host = System.getenv("LAUNCHER_HOST_CORE")
        Assume.assumeTrue("Optional host UniFFI test", !host.isNullOrBlank())
        val library = File(requireNotNull(host))
        require(library.isAbsolute && library.isFile && library.name == System.mapLibraryName("server_launcher_core"))
        val key = "uniffi.component.server_launcher_core.libraryOverride"
        val original = System.setProperty(key, library.absolutePath)
        try { block() } finally {
            if (original == null) System.clearProperty(key) else System.setProperty(key, original)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
internal class TermuxRoboTest : TermuxFixture() {
    private fun CoroutineScope.run(request: TermuxRequest, timeout: Long = 60000L) =
        async(start = CoroutineStart.UNDISPATCHED) { integration.executeReviewed(request, timeout) }

    @Test fun productionReceiverIsPrivate() {
        // AGP's debugUnitTest manifest is a test host; validate the actual app declaration too.
        val source = listOf("src/main", "app/src/main", "android/app/src/main")
            .map { File(it, "AndroidManifest.xml") }.first { it.isFile }
        val parser = android.util.Xml.newPullParser()
        val ns = "http://schemas.android.com/apk/res/android"
        val names = setOf(".data.CommandResult", CommandResult::class.java.name)
        var count = 0
        source.inputStream().use {
            parser.setInput(it, "UTF-8")
            while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG &&
                    parser.name == "receiver" && parser.getAttributeValue(ns, "name") in names) {
                    assertEquals("false", parser.getAttributeValue(ns, "exported"))
                    count++
                }
            }
        }
        assertEquals(1, count)
    }

    @Test fun realBundleAndOneShotIntent() = runBlocking {
        val req = TermuxRequest("echo", listOf("a,b", "some text", "東京"))
        val result = run(req)
        val sent = fake.sent.single()
        assertEquals(RUN, sent.action); assertEquals(SERVICE, sent.component)
        assertEquals(TERMUX_BIN + "echo", sent.getStringExtra(RUN + "_PATH"))
        assertEquals(TERMUX_HOME, sent.getStringExtra(RUN + "_WORKDIR"))
        assertEquals(req.arguments, sent.getStringArrayExtra(RUN + "_ARGUMENTS")!!.toList())
        assertTrue(sent.getBooleanExtra(RUN + "_BACKGROUND", false))
        val callback = receipt()
        assertEquals(CommandResult::class.java.name, shadowOf(callback).savedIntent.component!!.className)
        assertFalse(callback.isImmutable)
        respond(data())
        yield()
        assertTrue("Android delivered the pending intent to CommandResult", result.isCompleted)
        assertEquals("hello\n", result.await().stdout)
        assertFalse(integration.executeReviewed(req).successful)
        assertEquals(1, fake.sent.size)
        assertThrows(PendingIntent.CanceledException::class.java) { callback.send() }
        Unit
    }
    @Test fun interactivePackageHandoffDoesNotRequestATerminalTranscript() = runBlocking {
        val plan = localPackageRequest("apt", AppOperation.INSTALL, "example", null)
        val submitted = run(plan)
        try {
            val intent = fake.sent.single()
            assertFalse(intent.getBooleanExtra(RUN + "_BACKGROUND", true))
            assertFalse(intent.hasExtra(RUN + "_PENDING_INTENT"))
            assertEquals(listOf("install", "example"), intent.getStringArrayExtra(RUN + "_ARGUMENTS")!!.toList())
            assertTrue(submitted.isCompleted)
            val result = submitted.await()
            assertNull(result.exitCode)
            assertFalse(result.successful)
            assertTrue(result.message.orEmpty().contains("Sent to Termux"))
            integration.executeReviewed(plan)
            assertEquals(1, fake.sent.size)
            fake.reject = true
            val denied = integration.executeReviewed(localPackageRequest("apt", AppOperation.DOWNLOAD, "example", null))
            assertFalse(denied.message.orEmpty().contains("Sent to Termux"))
            assertNull(denied.exitCode)
        } finally { submitted.cancel() }
    }

    @Test fun malformedResultFailsClosedAndOutOfOrderResultsAreCorrelated() = runBlocking {
        val first = run(TermuxRequest("id")); val second = run(TermuxRequest("echo"))
        assertNotEquals(shadowOf(receipt(0)).savedIntent.action, shadowOf(receipt(1)).savedIntent.action)
        deliver(data("second", 2), 1)
        assertFalse(first.isCompleted)
        assertEquals(2, second.await().exitCode)
        deliver(data().apply { putString("exitCode", "0") }, 0)
        deliver(data(), 0)
        assertFalse(first.await().successful)
    }
    @Test fun backgroundAndAndroidDenialDoNotLaunch() = runBlocking {
        visible = false; assertFalse(integration.executeReviewed(TermuxRequest("ls")).successful)
        visible = true; fake.reject = true
        assertFalse(integration.executeReviewed(TermuxRequest("ls")).successful)
        assertTrue(fake.sent.isEmpty())
    }
    @Test fun unavailableServiceOrForegroundDenialNeverFallsBack() = runBlocking {
        assertEquals("0.118.3", (integration.serviceState as TermuxBinding.Ready).version)
        fake.denyForeground = true
        assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
        assertEquals(1, fake.starts)
        fake.denyForeground = false
        install(suspended = true); integration.refresh()
        assertEquals(TermuxBinding.Disabled, integration.serviceState)
        assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
        install(exposure = false); integration.refresh()
        assertEquals(TermuxBinding.Unsupported, integration.serviceState)
        assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
        assertEquals(1, fake.starts)
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun actual1183BundleShapeAndPolicyError() = runBlocking {
        val success = run(TermuxRequest("echo", listOf("launcher-ok")))
        deliver(data("launcher-ok\n").apply { putString("errmsg", null) })
        assertTrue(success.await().verifiesLink())
        val malformed = run(TermuxRequest("echo"))
        deliver(data().apply { putInt("stdout_original_length", 6) })
        assertFalse(malformed.await().successful)
        val missing = run(TermuxRequest("allow-external-apps"))
        deliver(refusal().apply {
            putInt("err", 150)
            putString("errmsg", "Missing executable: PRIVATE/allow-external-apps")
        })
        val error = missing.await()
        assertFalse(error.successful || error.policyDenied)
        assertTrue(error.fileMissing)
        assertTrue(error.message.orEmpty().startsWith("Termux error 150."))
        assertFalse(error.message.orEmpty().contains("PRIVATE"))
        assertTrue(integration.linked)
        val blocked = run(TermuxRequest("echo"))
        deliver(refusal())
        val denial = blocked.await()
        assertTrue(denial.policyDenied)
        assertTrue(denial.message.orEmpty().contains("termux-reload-settings"))
        assertFalse(integration.linked)
    }

    @Test fun confirmedPolicyDenialRetiresOnlyTheActiveLinkWithoutRetry() = runBlocking {
        val prefs = fake.getSharedPreferences("integration", 0)
        prefs.edit().putString("unrelated", "kept").commit()
        integration.directory = "projects"
        val request = run(TermuxRequest("echo"))
        deliver(refusal())
        assertTrue(request.await().policyDenied)
        integration.refresh()
        assertTrue(integration.allowed)
        assertFalse(integration.linked)
        assertFalse(prefs.contains("linkedInstall"))
        assertEquals("kept", prefs.getString("unrelated", null))
        assertEquals("projects", integration.directory)
        assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
        assertEquals(1, fake.starts)
    }

    @Test fun staleMalformedAndProcessRepliesCannotRevokeConsent() = runBlocking {
        for (bundle in listOf(
            data("", 1).apply { putString("stderr", policy); putString("stderr_original_length", policy.length.toString()) },
            refusal().apply { putString("errmsg", "A path mentioned allow-external-apps") },
            refusal().apply { putInt("err", 1) },
            refusal().apply { putString("exitCode", "0") },
            refusal().apply { putInt("exitCode", 1) },
            refusal().apply { remove("stdout_original_length") },
        )) {
            val request = run(TermuxRequest("echo"))
            deliver(bundle)
            assertFalse(request.await().policyDenied)
            integration.refresh()
            assertTrue(integration.linked)
        }
        val late = run(TermuxRequest("echo"))
        late.cancelAndJoin()
        deliver(refusal())
        integration.refresh()
        assertTrue(integration.linked)
    }

    @Test fun permissionAndPackageIdentityFence() {
        fake.granted = false; integration.refresh()
        assertFalse(integration.allowed); assertFalse(integration.linked)
        fake.granted = true; integration.refresh()
        assertTrue(integration.allowed); assertFalse(integration.linked)
        install(owner = "invalid.owner"); integration.refresh()
        assertFalse(integration.installed)
        install(exposure = false); integration.refresh()
        assertFalse(integration.installed)
    }
    @Test fun commandPermissionMustRequireExplicitAndroidConsent() = runBlocking {
        install(permission = PermissionInfo.PROTECTION_NORMAL)
        integration.refresh()
        assertFalse(integration.installed)
        assertFalse(integration.allowed)
        assertFalse(integration.linked)
        assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun consentProbeAndProfilesUseActualRustPlans() = withHostCore {
        runBlocking { verifyPlans() }
    }
    private suspend fun CoroutineScope.verifyPlans() {
        integration.disconnect()
        val linked = async(start = CoroutineStart.UNDISPATCHED) { integration.verify() }
        assertEquals(TERMUX_BIN + "echo", fake.sent.single().getStringExtra(RUN + "_PATH"))
        deliver(data("launcher-ok\n")); assertTrue(linked.await())
        val loaded = async(start = CoroutineStart.UNDISPATCHED) { integration.refreshProfiles() }
        assertEquals(listOf("list", "--quiet"), fake.sent.last().getStringArrayExtra(RUN + "_ARGUMENTS")!!.toList())
        val blocked = "a".repeat(251)
        val deferred = TermuxRequest("sh", distro = blocked)
        deliver(data("debian\nubuntu\n$blocked\n")); loaded.await()
        assertEquals(listOf("debian", "ubuntu"), integration.profiles)
        val starts = fake.starts
        integration.selectProfile(blocked)
        assertNull(integration.selectedProfile)
        assertFalse(integration.executeReviewed(deferred).successful)
        val plan = requireNotNull(uniffi.server_launcher_core.distroShell("ubuntu"))
        assertFalse(integration.foreground(plan.copy(arguments = listOf("login", blocked, "--user", "root"))))
        assertFalse(integration.executeReviewed(TermuxRequest("sh", distro="not-installed")).successful)
        assertEquals(starts, fake.starts)
        val run = run(TermuxRequest("sh", distro="debian", stdin="echo hi\n"))
        assertEquals("echo hi\n", fake.sent.last().getStringExtra(RUN + "_STDIN"))
        deliver(data("hi\n")); assertTrue(run.await().successful)
        integration.selectProfile("debian")
        assertEquals("debian", integration.selectedProfile)
        val refreshed = async(start = CoroutineStart.UNDISPATCHED) { integration.refreshProfiles() }
        deliver(data("ubuntu\n"))
        refreshed.await()
        assertEquals(listOf("ubuntu"), integration.profiles)
        assertNull("A missing selection must not switch to a different guest", integration.selectedProfile)
        val linux = requireNotNull(uniffi.server_launcher_core.distroShell("ubuntu"))
        val before = fake.sent.size
        assertFalse(integration.foreground(linux))
        assertEquals(before, fake.sent.size)
        integration.selectProfile("ubuntu")
        assertTrue(integration.foreground(linux))
        assertEquals(before + 1, fake.sent.size)
        assertEquals(listOf("login", "ubuntu", "--user", "root"),
            fake.sent.last().getStringArrayExtra(RUN + "_ARGUMENTS")!!.toList())
        assertFalse(fake.sent.last().getBooleanExtra(RUN + "_BACKGROUND", true))
        verifyGuestFolder()
        val pending = run(TermuxRequest("echo"))
        val old = fake.sent.lastIndex
        val recheck = async(start = CoroutineStart.UNDISPATCHED) { integration.verify() }
        deliver(data("launcher-ok\n"))
        assertTrue(recheck.await())
        deliver(refusal(), old)
        assertTrue(pending.await().policyDenied)
        assertTrue(integration.linked)
        val denied = async(start = CoroutineStart.UNDISPATCHED) { integration.refreshProfiles() }
        deliver(refusal())
        denied.await()
        assertFalse(integration.linked)
        assertEquals(listOf("ubuntu"), integration.profiles)
        assertEquals("ubuntu", integration.selectedProfile)
        integration.disconnect()
        val hidden = async(start = CoroutineStart.UNDISPATCHED) { integration.verify() }
        visible = false
        deliver(data("launcher-ok\n"))
        assertFalse("A setup probe cannot link after losing foreground", hidden.await())
        visible = true
        var current = true
        val covered = async(start = CoroutineStart.UNDISPATCHED) { integration.verify { current } }
        current = false
        deliver(data("launcher-ok\n"))
        assertFalse(covered.await())
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { integration.verify() }
        cancelled.cancelAndJoin()
        assertThrows(PendingIntent.CanceledException::class.java) { receipt().send() }
        deliver(data("launcher-ok\n"))
        integration.refresh()
        assertFalse(integration.linked)
    }
    private fun verifyGuestFolder() {
        val project = uniffi.server_launcher_core.SavedServer("Example", 8080u, "apps/web", "npm start")
        val current = listOf(project)
        val alternate = project.copy(port = 8081u, cwd = "apps/other")
        assertEquals(alternate, (current + alternate).savedProjectIn(alternate.cwd))
        assertNull(current.savedProjectIn(alternate.cwd))
        assertNull(current.savedProjectIn("apps/Web"))
        assertNull(guestPath(""))
        assertEquals("/root/apps/web", guestPath(project.cwd))
        val spec = requireNotNull(guestShell("ubuntu", project.cwd, current))
        assertNull(guestShell("ubuntu", project.cwd, emptyList()))
        assertNull(guestShell("ubuntu", "../outside", listOf(project.copy(cwd = "../outside"))))
        assertNull(guestShell("-invalid", project.cwd, current))
        assertEquals(guestShell("ubuntu", "", current), uniffi.server_launcher_core.distroShell("ubuntu"))
        assertTrue(integration.foreground(spec))
        val call = fake.sent.last()
        assertEquals(listOf("login", "ubuntu", "--user", "root", "--", "/bin/sh", "-c",
            "cd -P \"\$0\" && exec \"\$@\"", "/root/apps/web", "/bin/sh", "-i"),
            call.getStringArrayExtra(RUN + "_ARGUMENTS")!!.toList())
        assertFalse(call.hasExtra(RUN + "_PENDING_INTENT"))
        assertFalse(call.getBooleanExtra(RUN + "_BACKGROUND", true))
        assertEquals("2", call.getStringExtra(RUN + "_SESSION_ACTION"))
        assertTrue(fake.activityStarts.isEmpty())
    }

    @Test fun changingPackagesOrRevokingPermissionRetiresResults() = runBlocking {
        val first = run(TermuxRequest("echo"))
        fake.granted = false
        integration.refresh()
        assertFalse(first.await().successful)
        assertFalse(integration.linked)
        assertThrows(PendingIntent.CanceledException::class.java) { receipt().send() }
        fake.granted = true
        fake.getSharedPreferences("integration", 0).edit().putString("linkedInstall", "20123:11:22").commit()
        integration.refresh()
        val second = run(TermuxRequest("echo"))
        install(time = 23)
        deliver(data("result from previous installation"))
        val answer = second.await()
        assertFalse(answer.successful)
        assertEquals("", answer.stdout)
        assertFalse(integration.linked)
    }

    @Test fun stoppedSessionCannotResumeOrDisconnectNewSession() = runBlocking {
        val first = run(TermuxRequest("echo"))
        integration.retire()
        assertFalse(first.await().successful)
        assertThrows(PendingIntent.CanceledException::class.java) { receipt().send() }
        val replacement = Termux(fake) { true }
        try {
            integration.refresh()
            assertFalse(integration.linked)
            assertFalse(integration.executeReviewed(TermuxRequest("echo")).successful)
            integration.disconnect()
            replacement.refresh()
            assertTrue(replacement.linked)
            assertEquals(1, fake.sent.size)
        } finally { replacement.retire() }
    }

    @Test fun userDisconnectDoesNotCancelTheReviewCoroutine() = runBlocking {
        val child = run(TermuxRequest("echo"))
        integration.disconnect()
        assertTrue(child.await().message.orEmpty().contains("still be running"))
        assertFalse(child.isCancelled)
        deliver(data("late reply"))
        integration.refresh()
        assertFalse(integration.linked)
    }

    @Test fun clientCancellationRetiresCapability() = runBlocking {
        val result = run(TermuxRequest("echo"))
        val callback = receipt()
        result.cancelAndJoin()
        assertTrue(result.isCancelled)
        assertThrows(PendingIntent.CanceledException::class.java) { callback.send() }
        deliver(data())
    }
    @Test fun timeoutDoesNotClaimItStoppedTermux() = runBlocking {
        val result = run(TermuxRequest("echo"), 100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(151))
        assertTrue(result.await().message.orEmpty().contains("still be running"))
        assertThrows(PendingIntent.CanceledException::class.java) { receipt().send() }
        Unit
    }
}
