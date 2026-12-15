package dev.serverlauncher

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.kit.SecureWindow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecureWindowRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun leavingOnePrivatePageCannotExposeTheOther() = verify(false)
    @Test fun anExistingWindowPolicyIsPreserved() = verify(true)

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
