package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayOutputStream
import android.os.Looper
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class DevicesHandoffRoboTest {
    private val source = Uri.parse("content://selected/doc/1")
    private val destination = Uri.parse("content://selected/doc/2")

    @Test fun receiptBindsWorkspaceKindAndSourceAndCannotReplay() {
        val gate = DeviceHandoff()
        val id = gate.begin("phone", DevicePick.COPY, source)
        gate.receive(id, DevicePick.DOCUMENT, listOf(destination))
        assertNull(gate.current?.result)
        gate.receive(id, DevicePick.COPY, listOf(destination))
        gate.receive(id, DevicePick.COPY, listOf(source))
        val approved = gate.consume(id, "phone")!!
        assertEquals(source, approved.source)
        assertEquals(listOf(destination), approved.result)
        assertNull(gate.current)
        assertNull(gate.consume(id, "phone"))
        assertThrows(IllegalArgumentException::class.java) { gate.begin("phone", DevicePick.COPY, null) }
    }

    @Test fun staleRelaunchAndWrongWorkspaceCannotConsume() {
        val gate = DeviceHandoff()
        val first = gate.begin("phone", DevicePick.PHOTO, null)
        val second = gate.begin("phone", DevicePick.COPY, source)
        gate.receive(first, DevicePick.PHOTO, listOf(source))
        assertNull(gate.consume(first, "phone"))
        assertNull(gate.current?.result)
        gate.receive(second, DevicePick.COPY, listOf(destination))
        assertNull(gate.consume(second, "other"))
        assertNull(gate.consume(second, "phone"))
        assertNull(DeviceHandoff().consume(second, "phone"))
    }

    @Test fun noFileUriAndNoRetentionBeyondTheReturnWindow() {
        val gate = DeviceHandoff()
        val first = gate.begin("phone", DevicePick.DOCUMENT, null)
        gate.receive(first, DevicePick.DOCUMENT, listOf(Uri.parse("file:///unapproved")))
        assertNull(gate.current)
        val second = gate.begin("phone", DevicePick.COPY, source)
        gate.receive(second, DevicePick.COPY, listOf(destination))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(6))
        assertNull(gate.current)
        assertNull(gate.consume(second, "phone"))
    }

    @Test fun galleryLimitIsEnforcedEvenOnTheDocumentPickerFallback() {
        val gate = DeviceHandoff()
        val photos = (0..GALLERY_LIMIT).map { Uri.parse("content://photos/item/$it") }
        val first = gate.begin("phone", DevicePick.PHOTO, null)
        gate.receive(first, DevicePick.PHOTO, photos)
        assertNull(gate.consume(first, "phone"))
        val second = gate.begin("phone", DevicePick.PHOTO, null)
        gate.receive(second, DevicePick.PHOTO, photos.take(GALLERY_LIMIT))
        assertEquals(GALLERY_LIMIT, gate.consume(second, "phone")!!.result!!.size)
        val third = gate.begin("phone", DevicePick.PHOTO, null)
        gate.receive(third, DevicePick.PHOTO, listOf(source, source))
        assertEquals(listOf(source), gate.consume(third, "phone")!!.result)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun previewDecodesOneDownsampledSyntheticBitmap() {
        val bitmap = Bitmap.createBitmap(2048, 512, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
        bitmap.recycle()
        val (image, original) = photoPreview(png.toByteArray())
        assertEquals("2048 × 512", original)
        assertEquals(1024, image.width)
        assertEquals(256, image.height)
    }
}
