package dev.serverlauncher.ui.screens

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.SshReauth
import dev.serverlauncher.ui.nav.Host
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Identity
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.Summary

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SftpHandoffRoboTest {
    private val route = FileScope("demo","demo","host.test",22u,"operator","SHA256:" + "A".repeat(43),true,false,true,
        "SHA256:" + "C".repeat(43),false)
    private val upload = FileChoice.Upload("/srv/project")
    private val picked = Uri.parse("content://selected/document/one")

    @Test fun pngIsAnExplicitSeparateSingleFileGrantForOneVerifiedRoute() {
        val gate = SftpHandoff()
        val id = gate.begin(route,FileChoice.FramePng)
        assertTrue(gate.start(id,route))
        gate.stop()
        gate.receive(id,SftpPick.Destination,listOf(picked))
        assertNull(gate.current?.result)
        gate.receive(id,SftpPick.FramePng,listOf(picked))
        assertNull(gate.consume(id,route.copy(user = "changed")))
        assertNull(gate.consume(id,route))
        assertThrows(IllegalArgumentException::class.java) {
            gate.begin(route.copy(pin = null),FileChoice.FramePng)
        }
        val next = gate.begin(route,FileChoice.FramePng)
        assertTrue(gate.start(next,route))
        gate.receive(next,SftpPick.FramePng,listOf(picked,Uri.parse("content://other/file")))
        assertNull(gate.current)
    }

    @Test fun exactRouteAndKindReturnOnlyOnceAfterAnOrdinaryPickerStop() {
        val gate = SftpHandoff()
        val id = gate.begin(route,upload)
        assertTrue(gate.start(id,route))
        assertFalse(gate.start(id,route))
        gate.stop()
        gate.receive(id,SftpPick.Folder,listOf(picked))
        assertNull(gate.current?.result)
        gate.receive(id,SftpPick.Documents,listOf(picked))
        gate.receive(id,SftpPick.Documents,listOf(Uri.parse("content://unexpected/two")))
        val approved = gate.consume(id,route)!!
        assertEquals(upload,approved.source)
        assertEquals(listOf(picked),approved.result)
        assertNull(gate.consume(id,route))
        assertNull(SftpHandoff().consume(id,route))
    }

    @Test fun transferPickerRetiresOnlyTheOriginalLiveLeaseWithoutStoppingRecovery() = runBlocking {
        val saved = route.copy(unlock = false,passwordAuth = true,accountFingerprint = null,hasPassword = true)
        val config = HostConfig("demo","Demo","host.test",22u,"operator","",true,false,30u,true)
        val pin = checkNotNull(saved.pin)
        val remote = Remote(config.address,22,config.user,"","","",true,"",pin)
        val profile = Host(config.id,config.name,"Linux","",false,remote,config,Identity(null,null,true))
        fun peer() = object : Session(NoHandle) {
            private var live = true
            override fun connected() = live
            override fun retire() { live = false }
            override suspend fun summary() = Summary("Linux",null,null,null,1uL)
        }
        for ((stops,recovered) in listOf(false to false,true to false,true to true)) {
            val initial = peer()
            val fresh = peer()
            var next: Session = initial
            val connection = Connection(profile,openSaved = { host,fingerprint ->
                assertEquals(config,host)
                assertEquals(pin,fingerprint)
                next
            })
            val lifecycle = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }.lifecycle
            lifecycle.currentState = Lifecycle.State.RESUMED
            val gate = SftpHandoff()
            try {
                assertTrue(connection.claimAutomatic())
                connection.load()
                val id = gate.begin(saved,upload)
                gate.observe(lifecycle,null,connection)
                assertTrue(gate.start(id,saved,initial))
                if (stops) {
                    connection.background()
                    gate.stop()
                    assertTrue(connection.needsAutomaticRecovery(SshReauth.Saved))
                }
                gate.retireLaunchingTransfer(id,saved,connection) // No callback yet.
                assertSame(if (stops) null else initial,connection.session)
                gate.receive(id,SftpPick.Documents,listOf(picked))
                gate.retireLaunchingTransfer(id,saved.copy(user = "different"),connection)
                assertSame(if (stops) null else initial,connection.session)

                if (recovered) {
                    next = fresh
                    connection.load()
                }
                gate.retireLaunchingTransfer(id,saved,connection)
                assertFalse(initial.connected())
                assertSame(if (recovered) fresh else null,connection.session)
                if (stops && !recovered) {
                    assertTrue(connection.needsAutomaticRecovery(SshReauth.Saved))
                    next = fresh
                    connection.load()
                }
                // A duplicate old return may not retire the successor.
                gate.retireLaunchingTransfer(id,saved,connection)
                assertSame(if (stops) fresh else null,connection.session)
                assertEquals(listOf(picked),gate.consume(id,saved)?.result)
                assertNull(gate.consume(id,saved))
            } finally {
                gate.current?.let { gate.clear(it.id) }
                connection.close()
            }
        }
    }

    @Test fun neverUseAChangedRouteOrAnOldPickerForANewSelection() {
        val gate = SftpHandoff()
        for (changed in listOf(route.copy(workspace = "other"),route.copy(id = "other"),
            route.copy(address = "other.test"),route.copy(port = 2222u),route.copy(user = "someone"),
            route.copy(pin = "SHA256:" + "B".repeat(43)),route.copy(passwordAuth = true),
            route.copy(accountFingerprint = "SHA256:" + "D".repeat(43)),route.copy(hasPassword = true),
            route.copy(strict = false),route.copy(unlock = false))) {
            val old = gate.begin(route,upload)
            val fresh = gate.begin(route,upload)
            assertTrue(gate.start(fresh,route))
            gate.receive(old,SftpPick.Documents,listOf(picked))
            assertNull(gate.current?.result)
            gate.receive(fresh,SftpPick.Documents,listOf(picked))
            assertNull(gate.consume(fresh,changed))
            assertNull(gate.current)
        }
        assertThrows(IllegalArgumentException::class.java) { gate.begin(route.copy(strict = false),upload) }
        assertThrows(IllegalArgumentException::class.java) { gate.begin(route.copy(pin = null),upload) }
        assertThrows(IllegalArgumentException::class.java) { gate.begin(route.copy(accountFingerprint = null),upload) }
        assertThrows(IllegalArgumentException::class.java) { gate.begin(route.copy(passwordAuth = true),upload) }
    }

    @Test fun cancellationSecondLockExpiryAndReturningBeforeLaunchFailClosed() {
        val gate = SftpHandoff()
        fun launch() = gate.begin(route,upload).also { assertTrue(gate.start(it,route)) }
        val cancelled = launch()
        gate.receive(cancelled,SftpPick.Documents,emptyList())
        assertNull(gate.current)
        assertEquals(cancelled,gate.cancelled)
        val stale = launch()
        gate.stop()
        gate.stop()
        gate.receive(stale,SftpPick.Documents,listOf(picked))
        assertNull(gate.consume(stale,route))
        val returned = launch()
        gate.receive(returned,SftpPick.Documents,listOf(picked))
        gate.stop()
        assertNull(gate.current)
        val expired = launch()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(6))
        gate.receive(expired,SftpPick.Documents,listOf(picked))
        assertNull(gate.current)
        val unlaunched = gate.begin(route,upload)
        gate.receive(unlaunched,SftpPick.Documents,listOf(picked))
        assertNull(gate.current?.result)
        gate.clear(unlaunched)
    }

    @Test fun rejectsMalformedGrantsDuplicateDocumentsAndUnexpectedCounts() {
        val gate = SftpHandoff()
        val all = (1..21).map { Uri.parse("content://selected/document/" + it) }
        for (uris in listOf(listOf(Uri.parse("file:///no")),listOf(Uri.parse("content:///no")),
            listOf(Uri.parse("content://obscured%0Alabel/item")),listOf(picked,picked),
            listOf(Uri.parse("content://ok/" + "a".repeat(8192))),all)) {
            val id = gate.begin(route,upload)
            gate.start(id,route)
            gate.receive(id,SftpPick.Documents,uris)
            assertNull(gate.current)
        }
        val id = gate.begin(route,upload)
        gate.start(id,route)
        gate.receive(id,SftpPick.Documents,all.take(20))
        assertEquals(20,gate.consume(id,route)?.result?.size)
        val folder = gate.begin(route,FileChoice.Folder)
        gate.start(folder,route)
        gate.receive(folder,SftpPick.Folder,all.take(2))
        assertNull(gate.current)
    }

    @Test fun keyEnrollmentCanPrecedeTrustButPasswordImportNeedsTheExactPin() {
        val first = route.copy(pin = null,accountFingerprint = null)
        val key = FileChoice.Identity(IdentityFile.Key)
        val password = FileChoice.Identity(IdentityFile.Password)
        val gate = SftpHandoff()
        assertTrue(first.permits(key))
        assertFalse(first.permits(upload))
        assertFalse(first.permits(password))
        assertFalse(route.permits(key))
        assertFalse(first.copy(id = null).permits(key))
        assertFalse(first.copy(strict = false).permits(key))
        assertFalse(first.copy(address = "host.test:22").permits(key))
        val account = first.copy(passwordAuth = true,pin = route.pin)
        assertTrue(account.permits(password))
        assertFalse(account.copy(pin = null).permits(password))
        assertFalse(account.copy(pin = "unchecked").permits(password))
        assertFalse(account.copy(hasPassword = true).permits(password))
        val id = gate.begin(first,key)
        assertTrue(gate.start(id,first))
        gate.receive(id,SftpPick.Documents,listOf(picked))
        assertNull(gate.current?.result)
        gate.receive(id,SftpPick.Identity,listOf(picked))
        assertNull(gate.consume(id,account))
        assertNull(gate.consume(id,first))
    }

    @Test fun encryptedKeyNeedsADistinctPassphraseDocumentAndFreshApproval() {
        val first = route.copy(pin = null,accountFingerprint = null)
        val gate = SftpHandoff()
        val step = FileChoice.Identity(IdentityFile.Passphrase,picked)
        assertFalse(first.permits(FileChoice.Identity(IdentityFile.Passphrase)))
        assertFalse(first.permits(FileChoice.Identity(IdentityFile.Key,picked)))
        assertFalse(first.permits(FileChoice.Identity(IdentityFile.Passphrase,Uri.parse("file:///no"))))
        val duplicate = gate.begin(first,step)
        gate.start(duplicate,first)
        gate.receive(duplicate,SftpPick.Identity,listOf(picked))
        assertNull(gate.current)
        val valid = gate.begin(first,step)
        gate.start(valid,first)
        val second = Uri.parse("content://selected/document/two")
        gate.receive(valid,SftpPick.Identity,listOf(second))
        assertEquals(listOf(second),gate.consume(valid,first)?.result)
        assertNull(gate.consume(valid,first))
    }

    @Test fun returningToTheCredentialGateAndRelockingRevokesThePicker() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        val gate = SftpHandoff()
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        val id = gate.begin(route,upload)
        gate.observe(owner.lifecycle,null)
        assertTrue(gate.start(id,route))
        owner.lifecycle.currentState = Lifecycle.State.CREATED
        assertEquals(id,gate.current?.id)
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        owner.lifecycle.currentState = Lifecycle.State.CREATED
        assertNull(gate.current)
        gate.receive(id,SftpPick.Documents,listOf(picked))
        assertNull(gate.consume(id,route))
    }
}
