package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Synthetic inline PNG only. No image assets, files, providers or platform codecs. */
internal fun fixtureRdpPng(
    width: Int = 2,
    height: Int = 2,
    extras: List<Pair<String, ByteArray>> = emptyList(),
    compressed: ByteArray? = null,
    scanlines: ByteArray? = null,
): ByteArray {
    val pixels = scanlines ?: byteArrayOf(
        0, 17, 34, 51, -1, 4, 7, 9, 0,
        0, -1, 0, 0, -128, 0, 127, -128, -1,
    )
    val compressedPixels = compressed ?: ByteArrayOutputStream().let { buffer ->
        DeflaterOutputStream(buffer).use { it.write(pixels) }
        buffer.toByteArray()
    }
    val head = ByteArrayOutputStream().let { buffer ->
        DataOutputStream(buffer).apply {
            writeInt(width)
            writeInt(height)
            write(byteArrayOf(8, 6, 0, 0, 0))
        }
        buffer.toByteArray()
    }
    val out = ByteArrayOutputStream()
    val file = DataOutputStream(out)
    file.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
    fun part(name: String, bytes: ByteArray) {
        val type = name.encodeToByteArray()
        require(type.size == 4)
        val checksum = CRC32().apply { update(type); update(bytes) }
        file.writeInt(bytes.size)
        file.write(type)
        file.write(bytes)
        file.writeInt(checksum.value.toInt())
    }
    part("IHDR", head)
    extras.forEach { (name, data) -> part(name, data) }
    part("IDAT", compressedPixels)
    part("IEND", byteArrayOf())
    return out.toByteArray()
}

class RdpOutgoingPngHeaderTest {
    @Test fun mimeAndEntireStaticContainerAreRequired() {
        val fixture = fixtureRdpPng()
        assertEquals(RdpPngSize(2, 2), inspectRdpPng(fixture, "image/png"))
        assertEquals(RdpPngSize(2, 2), inspectRdpPng(fixture, null))
        assertNull(inspectRdpPng(fixture, "image/jpeg"))
        assertNull(inspectRdpPng(fixture, "image/*"))
        assertNull(inspectRdpPng(fixture, "ımage/png"))
        assertNull(inspectRdpPng(fixture + 0.toByte(), null))
        assertNull(inspectRdpPng(fixture.copyOf(fixture.size - 1), null))
        assertNull(inspectRdpPng(fixture.copyOf().also { it[it.lastIndex] = 0 }, null))
        assertNull(inspectRdpPng(fixture.copyOf(MAX_RDP_PNG_ENCODED + 1), null))
    }

    @Test fun dimensionsAreBoundedBeforeDecoding() {
        assertTrue(validRdpPngSize(640, 480))
        assertTrue(validRdpPngSize(1000, 320))
        assertTrue(validRdpPngSize(1024, 1))
        for ((width, height) in listOf(0 to 1, 1 to 0, -1 to 1, 1025 to 1, 1 to 1025,
            1000 to 321, Int.MAX_VALUE to Int.MAX_VALUE, 1024 to 1024)) {
            assertFalse(validRdpPngSize(width, height))
            assertNull(inspectRdpPng(fixtureRdpPng(width, height), null))
        }
    }

    @Test fun rejectsAnimationAndPotentiallyExpandedMetadata() {
        for (name in listOf("acTL", "fcTL", "fdAT", "iCCP", "iTXt", "zTXt", "eXIf", "nope")) {
            assertNull(name, inspectRdpPng(fixtureRdpPng(extras = listOf(name to ByteArray(8))), null))
        }
        val approved = fixtureRdpPng(extras = listOf("sRGB" to byteArrayOf(0), "pHYs" to ByteArray(9)))
        assertNotNull(inspectRdpPng(approved, "image/png"))
        assertNull(inspectRdpPng(fixtureRdpPng(extras = List(2) { "sRGB" to byteArrayOf(0) }), null))
    }
}
