package dev.serverlauncher.ui.screens

import android.net.Uri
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
}
