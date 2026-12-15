package dev.serverlauncher.ui.kit

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Only Robolectric's synthetic clipboard receives a generated fixture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ClipboardRoboTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun copiedTextIsExactAndMarkedSensitiveWithoutSilentEmptyReplacement() {
        val value = "synthetic public text\nline two"
        assertTrue(app.copySensitive("Preview", value))
        assertFalse(app.copySensitive("Empty", ""))
        val clip = requireNotNull(app.getSystemService(ClipboardManager::class.java)?.primaryClip)
        assertEquals("Preview", clip.description.label)
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        assertEquals(1, clip.itemCount)
        assertEquals(value, clip.getItemAt(0).text.toString())
        assertNull(clip.getItemAt(0).uri)
        assertNull(clip.getItemAt(0).intent)
    }

    @Test fun clipboardUnavailableOrDeniedDoesNotReportSuccess() {
        for (denied in listOf(false, true)) {
            val context = object : ContextWrapper(app) {
                override fun getSystemService(name: String): Any? {
                    if (name != Context.CLIPBOARD_SERVICE) return super.getSystemService(name)
                    if (denied) throw SecurityException("Synthetic denial")
                    return null
                }
            }
            assertFalse(context.copySensitive("Preview", "fixture"))
        }
    }
}
