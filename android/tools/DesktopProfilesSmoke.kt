// Host-only. Compile with VaultSmoke.kt's disposable software Storage and the current generated bindings.
package dev.serverlauncher.data

import java.io.File
import uniffi.server_launcher_core.*

object DesktopProfilesSmoke {
    @JvmStatic
    fun main(args: Array<String>) {
        System.loadLibrary("server_launcher_core")
        val file = File(args[0], "desktop-smoke.vault")
        val create = args[1] == "create"
        check(create != file.exists())
        Storage.open(file, create)
        check(workspaces().active == "phone")
        val book = DesktopBook("phone",::readNotebook,::saveNotebook)
        val work = DesktopProfile("Work",ViewerProtocol.RDP,"private-endpoint.example.test",3389,lowBandwidth = true)
        val other = DesktopProfile("Console",ViewerProtocol.VNC,"2001:db8::1",5901,copyOnly = true)
        if (create) {
            val initial = book.load()
            val first = book.commit(initial,null,work)
            check(runCatching { book.commit(initial,null,other) }.exceptionOrNull() is VaultException.Invalid)
            val both = book.commit(first,null,other)
            check(both.profiles.items == listOf(work,other))
            check(!file.readBytes().decodeToString().contains(work.address))
            setActive("termux")
            check(runCatching { book.load() }.exceptionOrNull() is VaultException.Invalid)
            check(DesktopBook("termux",::readNotebook,::saveNotebook).load().profiles.items.isEmpty())
            setActive("phone")
            println("Created two profiles; stale write and inactive workspace denied")
        } else {
            val both = book.load()
            check(both.profiles.items == listOf(work,other))
            val revised = work.copy(nickname = "Office")
            val saved = book.commit(both,work,revised)
            check(saved.profiles.items == listOf(revised,other))
            val last = book.commit(saved,revised,null)
            check(book.commit(last,other,null).source == null)
            println("Reopened, edited and removed two encrypted profiles")
        }
    }
}
