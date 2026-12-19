package dev.serverlauncher

import android.os.Build
import android.os.Process
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Stock OS smoke test: production activity, approval, Binder and library; no injected runner. */
class LocalConsoleDeviceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun text(id: Int) = context.getString(id)
    private fun dialogButton(id: Int) = hasText(text(id)) and hasClickAction() and hasAnyAncestor(isDialog())
    private fun exists(matcher: SemanticsMatcher) = ui.onAllNodes(matcher)
        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    @Test fun reviewedStockDiagnosticsReachTheirRealIsolatedRuntime() {
        assertEquals("Use an explicitly authorized disposable stock Android image", "true",
            InstrumentationRegistry.getArguments().getString("disposableLocalConsole"))
        assertTrue("Use only the separate debug package on Android 9+",
            context.packageName == "dev.serverlauncher.debug" && Build.VERSION.SDK_INT >= 28)
        assertFalse("Refusing to open a previously initialized app. Use a new disposable image.",
            File(context.noBackupFilesDir,"vault").exists() ||
                File(context.applicationInfo.dataDir,"shared_prefs/launcher.options.xml").exists())

        val receipt = linkedMapOf("startup" to "not-run", "uid" to "not-run",
            "pty" to "not-run", "pipe" to "not-run")
        try {
            checkProductionPath(receipt)
        } finally {
            val result = receipt.entries.joinToString(" ") { (key, value) -> "$key=$value" }
            Log.i("LocalConsoleDeviceTest", "local-console-v1 api=${Build.VERSION.SDK_INT} $result")
        }
    }

    private fun checkProductionPath(receipt: MutableMap<String, String>) {
        receipt["startup"] = "flow-interrupted"
        ActivityScenario.launch(MainActivity::class.java).use {
            val phone = hasText(text(R.string.phone)) and hasClickAction()
            val vaultBlocked = hasText(text(R.string.storage_error)) or
                hasText(text(R.string.startup_component_unavailable)) or hasText(text(R.string.vault_locked))
            ui.waitUntil(30_000) { exists(phone) || exists(vaultBlocked) }
            if (exists(vaultBlocked)) {
                receipt["startup"] = "vault-blocked"
                throw AssertionError("The stock image could not open the production vault. Local diagnostics were not run.")
            }
            ui.onNode(phone).assertIsDisplayed().performClick()
            ui.onNode(hasText(text(R.string.local_console_title)) and hasClickAction())
                .performScrollTo().assertIsDisplayed().performClick()
            val field = ui.onNodeWithContentDescription(text(R.string.local_console_input))
            field.assertIsDisplayed()
            receipt["startup"] = "ready"
            val review = ui.onNode(dialogButton(R.string.review))
            val approve = ui.onNode(dialogButton(R.string.once))
            val stdout = hasText(text(R.string.local_console_output)) and hasAnyAncestor(isDialog())
            val list = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
            val uidShape = Regex("uid=([0-9]+) gid=[0-9]+(?: egid=[0-9]+)?")
            val peerUid = SemanticsMatcher("numeric non-root UID different from the app") { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { value ->
                    val uid = uidShape.matchEntire(value.text)?.groupValues?.get(1)?.toIntOrNull()
                    uid != null && uid > 0 && uid != Process.myUid()
                }
            }
            val exitOk = context.getString(R.string.local_console_exit,0)
            val blockers = linkedMapOf(
                "bind-refused" to R.string.local_console_bind_refused,
                "service-lost" to R.string.local_console_connection_lost,
                "bind-deadline" to R.string.local_console_bind_timeout,
                "reply-deadline" to R.string.local_console_reply_timeout,
                "tool-unavailable" to R.string.local_console_tool_unavailable,
                "tool-failed" to R.string.local_console_tool_failed,
                "tool-deadline" to R.string.local_console_tool_timeout,
                "native-pty-unavailable" to R.string.local_console_pty_native_unavailable,
                "console-unavailable" to R.string.local_console_failed,
                "no-exit-status" to R.string.local_console_no_exit,
                "stopped" to R.string.local_console_stopped,
            )
            fun checkProbe(command: String, exact: SemanticsMatcher): String {
                field.performTextReplacement(command)
                review.assertIsEnabled().performClick()
                ui.onNodeWithText(text(R.string.local_console_review)).assertIsDisplayed()
                ui.onNode(hasText(command) and hasAnyAncestor(isDialog())).assertIsDisplayed()
                assertFalse("A diagnostic result appeared before Run once",exists(stdout))
                approve.assertIsEnabled().performClick()
                ui.waitUntil(12_000) { exists(stdout) }
                val status = if (exists(hasText(exitOk))) {
                    try {
                        list.performScrollToNode(exact)
                        ui.onNode(exact).assertIsDisplayed()
                        "passed"
                    } catch (_: AssertionError) { "unexpected-success-output" }
                } else {
                    blockers.entries.firstOrNull { (_, label) -> exists(hasText(text(label))) }?.key
                        ?: if (exists(hasText(context.getString(R.string.local_console_exit,1))))
                            "probe-reported-failure" else "unexpected-result"
                }
                list.performScrollToNode(hasText(text(R.string.local_console_clear)) and hasClickAction())
                ui.onNode(dialogButton(R.string.local_console_clear)).assertIsEnabled().performClick()
                assertFalse("Diagnostic output was not cleared",exists(stdout))
                return status
            }
            fun record(capability: String, command: String, exact: SemanticsMatcher) {
                receipt[capability] = "flow-interrupted"
                receipt[capability] = checkProbe(command, exact)
            }
            record("uid", "id", peerUid)
            record("pty", "pty-check", hasText(
                "The isolated process sent bytes through the PTY in both directions. No shell or package runtime was started."))
            record("pipe", "pipe-check", hasText(
                "The isolated Android shell received two test inputs and returned the expected response over pipes. No interactive shell was opened."))
            assertTrue("Local console smoke test did not pass: $receipt",
                listOf("uid", "pty", "pipe").all { receipt[it] == "passed" })
        }
    }
}
