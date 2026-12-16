package dev.serverlauncher.data

import android.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class RdpOutgoingPngRoboTest {
    @Test fun whitePreviewAndOneOpaqueOfferUseTheSamePixels() = runBlocking {
        val encoded = fixtureRdpPng()
        val image = requireNotNull(decodeRdpOutgoingPng(encoded, "image/png"))
        try {
            assertTrue(encoded.all { it == 0.toByte() })
            val preview = requireNotNull(image.preview)
            assertFalse(preview.hasAlpha())
            assertEquals(Color.rgb(17, 34, 51), preview.getPixel(0, 0))
            assertEquals(Color.WHITE, preview.getPixel(1, 0))
            val half = preview.getPixel(0, 1)
            assertEquals(255, Color.alpha(half))
            assertEquals(255, Color.red(half))
            assertTrue(Color.green(half) in 126..128)
            assertTrue(Color.blue(half) in 126..128)
            requireNotNull(image.takeOffer()).use { output ->
                assertEquals(2, output.width)
                assertEquals(2, output.height)
                assertArrayEquals(byteArrayOf(51, 34, 17, -1, -1, -1, -1, -1,
                    Color.blue(half).toByte(), Color.green(half).toByte(), -1, -1, -128, 127, 0, -1), output.bytes)
                output.close()
                assertTrue(output.bytes.all { it == 0.toByte() })
            }
            assertNull(image.preview)
            assertEquals(Color.BLACK, preview.getPixel(0, 0))
            assertNull(image.takeOffer())
        } finally { image.close() }
    }

    @Test fun rejectsCorruptionAndErasesRetiredPreview() = runBlocking {
        val corrupt = fixtureRdpPng(compressed = byteArrayOf(0, 1, 2, 3))
        assertNotNull(inspectRdpPng(corrupt, null))
        assertNull(decodeRdpOutgoingPng(corrupt, null))
        assertTrue(corrupt.all { it == 0.toByte() })
        val original = fixtureRdpPng()
        val image = requireNotNull(decodeRdpOutgoingPng(original, null))
        val pixels = requireNotNull(image.preview)
        image.close()
        assertNull(image.preview)
        assertNull(image.takeOffer())
        assertEquals(Color.BLACK, pixels.getPixel(1, 0))
    }

    @Test fun finalStripeIsInTopDownOrder() = runBlocking {
        val scanlines = ByteArray(9 * 5)
        for (row in 0 until 9) {
            scanlines[row * 5 + 1] = row.toByte()
            scanlines[row * 5 + 2] = 30
            scanlines[row * 5 + 3] = 70
            scanlines[row * 5 + 4] = -1
        }
        val image = requireNotNull(decodeRdpOutgoingPng(fixtureRdpPng(1, 9, scanlines = scanlines), null))
        try {
            requireNotNull(image.takeOffer()).use { offer ->
                assertEquals(9 * 4, offer.bytes.size)
                for (row in 0 until 9)
                    assertArrayEquals(byteArrayOf(70, 30, row.toByte(), -1), offer.bytes.copyOfRange(row * 4, row * 4 + 4))
            }
        } finally { image.close() }
    }

    @Test fun cancellationBeforeWorkerStillConsumesInput() = runBlocking {
        val encoded = fixtureRdpPng()
        var cancelled = false
        launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            try {
                decodeRdpOutgoingPng(encoded, "image/png")
                fail("Decode accepted a cancelled owner")
            } catch (_: CancellationException) {
                cancelled = true
            }
        }.join()
        assertTrue(cancelled)
        assertTrue(encoded.all { it == 0.toByte() })
    }
}
