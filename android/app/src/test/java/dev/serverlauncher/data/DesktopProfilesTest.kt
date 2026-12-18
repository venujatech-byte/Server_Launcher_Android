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

    @Test fun viewerDefaultsBindToTheExactPinnedHostAndSurviveProfileRemoval() {
        val pin = "SHA256:" + "A".repeat(43)
        fun binding(id: String = "active", address: String = "host.test", port: Int = 22,
                    user: String = "demo", fingerprint: String? = pin, strict: Boolean = true) =
            viewerHostBinding(id,address,port,user,fingerprint,strict)
        val scope = requireNotNull(binding())
        val rdp = HostViewerSettings(ViewerProtocol.RDP,scope,3389,true,RdpSize.Wide,true)
        val vnc = HostViewerSettings(ViewerProtocol.VNC,scope,5908)
        var stored: String? = null
        val book = DesktopBook("active", { workspace, key ->
            check(workspace == "active" && key == "desktop")
            stored
        }, { workspace, key, old, next ->
            check(workspace == "active" && key == "desktop" && old == stored)
            stored = next
        })
        val start = book.load()
        val both = book.saveSettings(book.saveSettings(start,rdp),vnc)
        assertThrows(IllegalStateException::class.java) { book.saveSettings(start,rdp) }
        val profile = book.commit(both,null,desktop)
        val last = book.commit(profile,desktop,null).profiles
        assertEquals(rdp,last.settings(ViewerProtocol.RDP,scope))
        assertEquals(vnc,last.settings(ViewerProtocol.VNC,scope))
        for (changed in listOf(binding(id = "other"),binding(address = "other.test"),binding(port = 2222),
            binding(user = "other"),binding(fingerprint = "SHA256:" + "B".repeat(43)),
            binding(fingerprint = null),binding(strict = false))) {
            assertNull(last.settings(ViewerProtocol.RDP,changed))
            assertNull(last.settings(ViewerProtocol.VNC,changed))
        }
        val payload = requireNotNull(stored)
        for (text in listOf("host.test","demo",pin,"password","certificate","clipboard")) assertFalse(payload.contains(text))
        assertThrows(IllegalArgumentException::class.java) { vnc.copy(xrdpTls = true) }
        assertThrows(IllegalArgumentException::class.java) { vnc.copy(port = 6000) }
        assertThrows(IllegalArgumentException::class.java) { rdp.copy(port = 22) }
    }

    @Test fun optionalFixedSizeDecodesAndFallsBackWithoutRewritingTheNotebook() {
        val pin = "SHA256:" + "A".repeat(43)
        val binding = checkNotNull(viewerHostBinding("active","host.test",22,"demo",pin,true))
        val other = checkNotNull(viewerHostBinding("active","host.test",2222,"demo",pin,true))
        val preset = HostViewerSettings(ViewerProtocol.RDP,binding,3389,rdpSize = RdpSize.Wide)
        val fixed = checkNotNull(RdpCustomSize.parse("1200","800"))
        val original = """{"schema":1,"items":[],"viewerSettings":[{"protocol":"RDP","binding":"$binding","port":3389,"rdpSize":"Wide"}]}"""
        var stored: String? = original
        var writes = 0
        val book = DesktopBook("active",{ _,_ -> stored },{ _,_,expected,next ->
            check(stored == expected)
            writes++
            stored = next
        })
        val legacy = book.load()
        assertEquals(preset,legacy.profiles.settings(ViewerProtocol.RDP,binding))
        assertNull(legacy.profiles.settings(ViewerProtocol.RDP,binding)?.customRdpSize)
        for (value in listOf("[1200,800]","[1201,800]","[1200,1201]","[1200.0,800]",
            "[\"1200\",800]","[1200,null]","[1200]","[1200,800,1]","[]","{}","true","null")) {
            val raw = original.replace("\"rdpSize\":\"Wide\"","\"rdpSize\":\"Wide\",\"fixedRdp\":$value")
            stored = raw
            val loaded = book.load()
            assertEquals(raw,loaded.source)
            assertEquals(raw,stored)
            assertEquals(0,writes)
            assertNull(loaded.profiles.settings(ViewerProtocol.RDP,other))
            val settings = checkNotNull(loaded.profiles.settings(ViewerProtocol.RDP,binding))
            assertEquals(RdpSize.Wide,settings.rdpSize)
            assertEquals(if (value == "[1200,800]") fixed else null,settings.customRdpSize)
            assertEquals(if (value == "[1200,800]") preset.withCustomRdpSize(fixed) else preset,settings)
        }
        val saved = book.saveSettings(book.load(),preset.withCustomRdpSize(fixed))
        assertEquals(fixed,saved.profiles.settings(ViewerProtocol.RDP,binding)?.customRdpSize)
        assertTrue(checkNotNull(stored).contains("\"fixedRdp\":[1200,800]"))
        assertEquals(1,writes)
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
