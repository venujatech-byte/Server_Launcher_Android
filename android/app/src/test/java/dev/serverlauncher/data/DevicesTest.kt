package dev.serverlauncher.data

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class DevicesTest {
    private val header = "List of devices attached\n"

    @Test fun onlyUniqueAuthorizedSerialCanBeSelected() {
        val rows = header + "abc-1234 device product:demo model:Demo_Phone\n" +
            "bad unauthorized\nother offline\nx;echo device\n--flag device\n" +
            "dup device\ndup offline\nrepeated device\nrepeated device\n"
        val phone = ListedPhone.online(rows)!!.single()
        assertEquals("Demo Phone", phone.label)
        assertEquals("…1234", phone.shortId)
        assertFalse(phone.toString().contains("abc-1234"))
        assertTrue(ListedPhone.online(header)!!.isEmpty())
        assertNull(ListedPhone.online("bad device"))
        assertNull(ListedPhone.online(header + "a device\n".repeat(257)))
    }

    @Test fun probePlansAreFixedAndCannotPairOrAddressUnselectedPhones() {
        val target = ListedPhone.online(header + "emulator-5554 device\n")!!.single()
        val list = localPhoneRequest(null, PhoneProbe.DEVICES)
        assertEquals(listOf(TERMUX_BIN + "adb", "devices", "-l"), list.argv.takeLast(3))
        assertTrue(list.argv.contains("ADB_SERVER_SOCKET"))
        assertThrows(IllegalArgumentException::class.java) { localPhoneRequest(target, PhoneProbe.DEVICES) }
        for (action in PhoneProbe.entries.drop(1)) {
            assertThrows(IllegalArgumentException::class.java) { localPhoneRequest(null, action) }
            val request = localPhoneRequest(target, action)
            assertNull(request.validationError)
            assertEquals(listOf("-s", target.serial, "shell"), request.argv.dropWhile { it != "-s" }.take(3))
            assertTrue(request.argv.none { it in setOf("root", "pair", "connect", "push", "pull", "reboot", "-c") })
            assertNull(request.stdin)
        }
    }

    @Test fun rawDeviceOutputIsReducedToAllowlistedStatus() {
        val battery = "Battery service:\n  level: 84\n  scale: 100\n  temperature: 320\n  serial: private"
        assertEquals("84%  ·  32.0 °C", phoneReading(PhoneProbe.BATTERY, battery))
        assertNull(phoneReading(PhoneProbe.BATTERY, battery + "\n  level: 20"))
        assertNull(phoneReading(PhoneProbe.BATTERY, "level: 800\nscale: 100\n"))
        assertEquals("9G of 20G", phoneReading(PhoneProbe.STORAGE, "Filesystem Size Used Avail Use% Mount\n/dev/hidden 20G 11G 9G 55% /data\n"))
        assertNull(phoneReading(PhoneProbe.STORAGE, "/dev/name private 1 1 1 /data"))
        assertEquals("Android 15", phoneReading(PhoneProbe.OS_RELEASE, "Android 15\n"))
        assertNull(phoneReading(PhoneProbe.MODEL, "Model\nunrequested field"))
        assertNull(phoneReading(PhoneProbe.MODEL, "X\u202eY"))
    }

    @Test fun documentReadsAndImageDecodeBoundsAreEnforcedIndependentlyOfProviderMetadata() {
        assertEquals(10, ByteArrayInputStream(ByteArray(10)).readPickedBytes(10).size)
        assertThrows(IllegalArgumentException::class.java) { ByteArrayInputStream(ByteArray(11)).readPickedBytes(10) }
        assertEquals("photo.png", safeDocumentName("../\u202ephoto.png"))
        assertEquals("document", safeDocumentName(".."))
        assertEquals(4, imageSample(4096, 3000))
        assertEquals(4, imageSample(2049, 9))
        assertThrows(IllegalArgumentException::class.java) { imageSample(100000, 100000) }
        assertThrows(IllegalArgumentException::class.java) { imageSample(0, -1) }
    }

    @Test fun providerLengthNeverTruncatesOrPadsAndStorageStaysBounded() {
        val sample = ByteArray(31_337) { it.toByte() }
        for (hint in listOf(null, 0L, 1L, 8_193L, sample.size.toLong(), 32_000L, Long.MAX_VALUE)) {
            val item = ByteArrayInputStream(sample).readPickedBytes(32_000, hint)
            assertTrue(item.storage.size <= 32_000)
            assertEquals(sample.size, item.size)
            assertArrayEquals(sample, item.storage.copyOf(item.size))
            assertThrows(IllegalArgumentException::class.java) {
                ByteArrayInputStream(sample).readPickedBytes(sample.size - 1, hint)
            }
        }
        assertEquals(0, ByteArrayInputStream(byteArrayOf()).readPickedBytes().size)
        val stalled = object : java.io.InputStream() {
            override fun read() = error("unexpected")
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        assertThrows(IllegalArgumentException::class.java) { stalled.readPickedBytes() }
    }
}
