package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.text.SpannableString
import dev.serverlauncher.data.phoneText
import dev.serverlauncher.data.plainClip
import dev.serverlauncher.data.remoteText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardContentRoboTest {
    private fun plain(value: CharSequence) = ClipData.newPlainText("fixture",value)

    @Test fun neverCoercesMarkedRichMixedOrMultipleClips() {
        val marked = plain("marked")
        marked.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)
        }
        assertFalse(plainClip(marked.description))
        val uri = Uri.parse("content://fixture/a")
        val mime = arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)
        for (clip in listOf(null,marked,plain(SpannableString("styled")),
            plain("one").apply { addItem(ClipData.Item("two")) },
            ClipData.newHtmlText("fixture","plain","<b>bold</b>"),
            ClipData.newRawUri("fixture",uri),ClipData.newIntent("fixture",Intent()),
            ClipData("fixture",mime,ClipData.Item("also text",null,null,uri)),
            ClipData("fixture",mime,ClipData.Item("also text",null,Intent(),null)),
            plain("  content://fixture/a"),plain("FILE:///fixture"),plain("intent://fixture"))) {
            assertNull(phoneText(clip,false))
        }
    }

    @Test fun rejectsMalformedOverlongAndLossyTextInEitherDirection() {
        for (value in listOf("", "x\n", "\t", "\ud800", "a\u202eb", "x".repeat(4097)))
            assertNull(phoneText(plain(value),false))
        assertNull(remoteText(byteArrayOf(0xc3.toByte(),0x28),false))
        assertNull(remoteText(ByteArray(16_385),false))
        for (value in listOf(" ", "café", "é".repeat(4096))) {
            val bytes = checkNotNull(phoneText(plain(value),true))
            assertEquals(value,remoteText(bytes,true))
        }
        val wide = "🚲".repeat(4096)
        val bytes = checkNotNull(phoneText(plain(wide),false))
        assertEquals(wide,remoteText(bytes,false))
        assertNull(phoneText(plain(wide),true))
        assertNull(remoteText(bytes,true))
    }
}
