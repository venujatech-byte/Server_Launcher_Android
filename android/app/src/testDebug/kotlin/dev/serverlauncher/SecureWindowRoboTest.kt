package dev.serverlauncher

import android.content.Context
import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.kit.latchRecoveryCapture
import dev.serverlauncher.ui.kit.reviewCaptureEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w390dp-h820dp-port-mdpi")
class SecureWindowRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun leavingOnePrivatePageCannotExposeTheOther() = verify(false)
    @Test fun anExistingWindowPolicyIsPreserved() = verify(true)

    @Test fun ordinaryLauncherUsesTheDefaultUntilCaptureProtectionIsExplicitlySaved() {
        // With no debug extras, MainActivity uses the same LiveLauncher as release.
        // A synthetic other-window lease avoids opening a real Keystore.
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("launcher.options", Context.MODE_PRIVATE)
        assertFalse(reviewCaptureEnabled)
        assertFalse(prefs.contains("private"))
        val owners = VaultLease.owners
        val ticket = owners.claim(owners.state.value)
        assertNotEquals(0L, ticket)
        try {
            fun check(blocked: Boolean) {
                launch().use { owner ->
                    owner.setup().visible()
                    ui.onNodeWithText(app.getString(R.string.guard_other_window)).assertIsDisplayed()
                    ui.runOnIdle { assertEquals(blocked, owner.get().window.attributes.flags and FLAG_SECURE != 0) }
                }
            }
            check(false)
            assertTrue(prefs.edit().putBoolean("private", true).commit())
            check(true)
            assertTrue(prefs.edit().putBoolean("private", false).commit())
            check(false)
        } finally {
            owners.beginClose(ticket)
            owners.closed(ticket)
        }
    }

    @Test fun appLockScreenRemainsSecureWithoutBlanketCaptureProtection() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("launcher.options", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("protection", true).putBoolean("private", false).commit())
        launch().use { owner ->
            owner.setup().visible()
            ui.onNodeWithText(app.getString(R.string.guard_locked)).assertIsDisplayed()
            ui.runOnIdle { assertTrue(owner.get().window.attributes.flags and FLAG_SECURE != 0) }
        }
    }

    @Test fun leavingRecoveryCannotClearItsWindowLatch() {
        Robolectric.buildActivity(FragmentActivity::class.java).use { owner ->
            val activity = owner.setup().visible().get()
            val window = activity.window
            var reviewing by mutableStateOf(true)
            activity.setContent { if (reviewing) SecureWindow() }
            ui.runOnIdle {
                assertTrue(window.attributes.flags and FLAG_SECURE != 0)
                window.latchRecoveryCapture()
                reviewing = false
            }
            ui.runOnIdle { assertTrue(window.attributes.flags and FLAG_SECURE != 0) }
        }
        Robolectric.buildActivity(FragmentActivity::class.java).use { fresh ->
            assertEquals(0, fresh.setup().visible().get().window.attributes.flags and FLAG_SECURE)
        }
    }

    private fun launch() = Robolectric.buildActivity(MainActivity::class.java,
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(RuntimeEnvironment.getApplication(), MainActivity::class.java))

    private fun verify(inherited: Boolean) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            val window = owner.get().window
            fun secure() = window.attributes.flags and FLAG_SECURE != 0
            if (inherited) window.addFlags(FLAG_SECURE)
            var first by mutableStateOf(true)
            var second by mutableStateOf(false)
            owner.get().setContent {
                if (first) SecureWindow()
                if (second) SecureWindow()
            }
            ui.runOnIdle { check(secure()); second = true }
            ui.runOnIdle { check(secure()); first = false }
            ui.runOnIdle { check(secure()); second = false }
            ui.runOnIdle { check(secure() == inherited) }
        } finally { owner.pause().stop().destroy() }
    }
}
