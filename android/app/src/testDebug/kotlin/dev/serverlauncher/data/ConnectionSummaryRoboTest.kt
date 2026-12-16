package dev.serverlauncher.data

import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.screens.Remote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.Summary
import org.junit.Assert.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConnectionSummaryRoboTest {
    private val config = HostConfig("summary-fixture", "Summary", "host.invalid", 22u,
        "demo", "", true, false, 30u, true)
    private val remote = Remote(config.address, 22, config.user, "", "–", "–", true, "",
        "SHA256:" + "A".repeat(43))
    private fun connection() = Connection(Host(config.id, config.name, "", "", false, remote, config))

    private class Peer : Session(NoHandle) {
        var live = true
        var calls = 0
        var brokenConnected = false
        var probe: suspend Peer.() -> Summary = { Summary("fixture", 1uL, null, null, 2uL) }
        override fun connected(): Boolean {
            check(!uniffiIsDestroyed && !brokenConnected)
            return live
        }
        override fun retire() {
            check(!uniffiIsDestroyed)
            live = false
        }
        override suspend fun summary(): Summary {
            calls++
            return probe()
        }
    }

    @Test fun unavailableSummaryKeepsLiveAuthenticatedSessionAndNoOldMetrics() = runBlocking {
        val owner = connection()
        val peer = Peer()
        var attempts = 0
        peer.probe = { throw RemoteException.Offline() }
        try {
            owner.load(refresh = true) { _, _ -> attempts++; peer }
            assertSame(peer, owner.session)
            assertNull(owner.stats)
            assertEquals(0, owner.error)

            peer.probe = { Summary("fixture", 1uL, null, null, 2uL) }
            owner.load(refresh = true)
            assertEquals("fixture", owner.stats?.os)

            peer.probe = { throw RemoteException.Failed() }
            owner.load(refresh = true)
            assertSame(peer, owner.session)
            assertNull(owner.stats)
            assertEquals(0, owner.error)
            assertEquals(1, attempts)
            assertEquals(3, peer.calls)
        } finally {
            owner.close()
        }
    }

    @Test fun deadDisposedAndOtherFailuresNeverKeepASession() = runBlocking {
        suspend fun rejects(error: Int, probe: suspend Peer.() -> Summary) {
            val owner = connection()
            val peer = Peer().apply { this.probe = probe }
            owner.load(refresh = true) { _, _ -> peer }
            assertNull(owner.session)
            assertNull(owner.stats)
            assertEquals(error, owner.error)
            assertTrue(peer.uniffiIsDestroyed)
        }
        rejects(R.string.connection_failed) { live = false; throw RemoteException.Offline() }
        rejects(R.string.connection_failed) { close(); throw RemoteException.Offline() }
        rejects(R.string.connection_failed) { close(); throw IllegalStateException("Synthetic closed handle") }
        rejects(R.string.connection_failed) { brokenConnected = true; throw RemoteException.Offline() }
        rejects(R.string.trust_needed) { throw RemoteException.Trust() }
        rejects(R.string.unlock_needed) { throw RemoteException.Locked() }
        rejects(R.string.auth_rejected) { throw RemoteException.Denied() }

        val rejected = connection()
        rejected.load(refresh = true) { _, _ -> throw RemoteException.Denied() }
        assertNull(rejected.session)
        assertEquals(R.string.auth_rejected, rejected.error)
    }

    @Test fun backgroundRetiresAnAuthenticatedSessionDuringSummary() = runBlocking {
        val owner = connection()
        val entered = CompletableDeferred<Unit>()
        val peer = Peer().apply {
            probe = { entered.complete(Unit); awaitCancellation() }
        }
        val login = launch(start = CoroutineStart.UNDISPATCHED) {
            owner.load(refresh = true) { _, _ -> peer }
        }
        entered.await()
        owner.background()
        login.join()
        assertTrue(login.isCancelled)
        assertNull(owner.session)
        assertNull(owner.stats)
        assertTrue(peer.uniffiIsDestroyed)
    }
}
