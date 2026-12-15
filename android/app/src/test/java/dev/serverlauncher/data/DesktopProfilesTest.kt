package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class DesktopProfilesTest {
    private val desktop = DesktopProfile("Work",ViewerProtocol.RDP,"host.test",3389)
    private val console = DesktopProfile("Console",ViewerProtocol.VNC,"2001:db8::1",5901,copyOnly = true)

    @Test fun editsOnlyAnExactActiveWorkspaceAndRemovesEmptyPage() {
        var saved: String? = null
        val book = DesktopBook("active",{ workspace, key ->
            assertEquals("active",workspace)
            assertEquals("desktop",key)
            saved
        }, { workspace, key, old, value ->
            check(workspace == "active" && key == "desktop" && old == saved)
            saved = value
        })
        val initial = book.load()
        val first = book.commit(initial,null,desktop)
        assertThrows(IllegalStateException::class.java) { book.commit(initial,null,console) }
        assertThrows(IllegalArgumentException::class.java) { book.commit(first.copy(workspace = "stale"),null,console) }
        val second = book.commit(first,null,console)
        val updated = desktop.copy(audio = 0, lowBandwidth = true)
        val both = book.commit(second,desktop,updated)
        assertEquals(listOf(updated,console),both.profiles.items)
        val last = book.commit(both,console,null)
        assertNull(book.commit(last,updated,null).source)
        assertNull(saved)
    }

    @Test fun invalidNamesEndpointsAndCrossProtocolSettingsAreRejected() {
        listOf(""," foo","a/b","line\nbreak","x".repeat(49)).forEach { nickname ->
            assertThrows(IllegalArgumentException::class.java) { desktop.copy(nickname = nickname) }
        }
        assertThrows(IllegalArgumentException::class.java) { desktop.copy(address = "user@evil.example") }
        assertThrows(IllegalArgumentException::class.java) { desktop.copy(audio = 3) }
        assertThrows(IllegalArgumentException::class.java) { console.copy(lowBandwidth = true) }
        assertThrows(IllegalArgumentException::class.java) { DesktopProfiles(1,listOf(desktop,desktop.copy(nickname = "work"))) }
        assertThrows(IllegalArgumentException::class.java) { DesktopProfiles(1,(0..32).map { desktop.copy(nickname = it.toString()) }) }
        assertThrows(IllegalArgumentException::class.java) { DesktopProfiles(1,listOf(desktop)).edit(console,null) }
    }

    @Test fun unrecognizedDataIsNeverReplacedWithDefaults() {
        for (source in listOf("{}","[]","not json","{\"schema\":2,\"items\":[]}","{\"schema\":1,\"items\":[],\"secret\":\"bad\"}")) {
            val book = DesktopBook("demo",{ _,_ -> source }, { _,_,_,_ -> fail("read must never write") })
            assertThrows(IllegalArgumentException::class.java) { book.load() }
        }
    }

    @Test fun rdpRequestsStrictAuthenticationAndOnlySupportedDisplayOptions() {
        val route = ViewerRoute.from(ViewerProtocol.RDP, "host.test", "3389",0,true)!!
        assertTrue(route.uri.contains("&authentication%20level=i:1"))
        assertTrue(route.uri.contains("&audiomode=i:0"))
        assertTrue(route.uri.contains("&disable%20wallpaper=i:1"))
        assertFalse(route.uri.contains("password",ignoreCase = true))
        assertFalse(route.uri.contains("username",ignoreCase = true))
        assertNull(ViewerRoute.from(ViewerProtocol.VNC,"host.test","5900",0,true))
    }
}
