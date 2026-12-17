package dev.serverlauncher.ui.screens

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LauncherPreferences
import dev.serverlauncher.ui.theme.LauncherTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A fake Android launcher captures the intent. No app, host inspection or authentication runs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], fontScale = 1.5f, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
class AddTailscaleAppRoboTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun compactAddOpensOnlyTheAppBeforeTrust() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = owner.get()
        val launches = mutableListOf<Intent>()
        val fake = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val preferences = LauncherPreferences(null).apply { vaultPassword = true }
        val a = Actions(go = {}, back = {}, panel = {}, review = {}, workspace = "phone",
            save = { error("Unexpected save") }, delete = {}, unlock = { error("Unexpected unlock") },
            trust = { _, _, _ -> error("Unexpected trust") }, preview = false, identity = {},
            connection = null, covered = false, recent = emptyList(), record = {}, integration = null,
            servers = emptyList(), saveServer = { _, _, _ -> }, openServer = {}, preferences = preferences,
            lock = {}, canRestore = false, restored = {})
        var keyboard by mutableStateOf(false)
        fun button(id: Int) = ui.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun press(id: Int) {
            button(id).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitForIdle()
        }
        try {
            activity.setContent { LauncherTheme {
                CompositionLocalProvider(LocalContext provides fake) {
                    Box(Modifier.size(320.dp, if (keyboard) 184.dp else 384.dp)) {
                        val scope = rememberCoroutineScope()
                        val check = remember { Check(scope) { error("Unexpected SSH key inspection") } }
                        General(a, null, false, check)
                    }
                }
            } }
            button(R.string.tail_app).assertDoesNotExist()
            button(R.string.tail_method).assertDoesNotExist()
            button(R.string.ssh_key).assertDoesNotExist()
            button(R.string.password).assertDoesNotExist()
            ui.onNode(hasContentDescription(activity.getString(R.string.hostname)) and hasSetTextAction())
                .performScrollTo().performTextReplacement("tail-fixture.invalid")
            press(R.string.ssh)
            press(R.string.tail_method)
            ui.runOnIdle { keyboard = true }
            ui.onNodeWithText(activity.getString(R.string.tail_add_lock)).performScrollTo().assertIsDisplayed()
            ui.runOnIdle { assertTrue(launches.isEmpty()) }
            press(R.string.tail_app)
            val intent = ui.runOnIdle { launches.single() }
            assertEquals(Intent.ACTION_MAIN, intent.action)
            assertEquals(ComponentName("com.tailscale.ipn","com.tailscale.ipn.MainActivity"), intent.component)
            assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
            assertNull(intent.data)
            assertNull(intent.extras)
            assertNull(intent.clipData)
            button(R.string.verify_host).assertIsDisplayed()
            button(R.string.tail_open).assertDoesNotExist()
            ui.runOnIdle { keyboard = false }
            ui.onNodeWithText(activity.getString(R.string.keep_private)).assertDoesNotExist()
            press(R.string.general)
            button(R.string.tail_method).assertDoesNotExist()
            button(R.string.verify_host).assertIsDisplayed()
            press(R.string.ssh)
            button(R.string.tail_method).assertIsSelected()
            press(R.string.password)
            button(R.string.tail_app).assertDoesNotExist()
            ui.runOnIdle { assertEquals(1, launches.size) }
        } finally { owner.pause().stop().destroy() }
    }
}
