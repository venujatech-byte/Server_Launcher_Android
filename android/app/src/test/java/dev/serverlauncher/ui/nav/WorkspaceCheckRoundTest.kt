package dev.serverlauncher.ui.nav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Workspaces

/** Synthetic backend only. No socket, DNS, authenticated session, key inspection or real address. */
class WorkspaceCheckRoundTest {
    private val pin = "SHA256:" + "A".repeat(43)
    private fun profile(i: Int) = WorkspaceProbeProfile(HostConfig(
        id = "saved-$i", name = "Fixture $i", address = "saved-$i.invalid", port = 22u.toUShort(),
        user = "fixture", directory = "", strict = true, unlock = false, keepalive = 0u.toUShort(),
        passwordAuth = false,
    ), pin)

    private fun snapshot(entry: WorkspaceProbeProfile) = Workspaces(
        hosts = listOf(entry.config), active = entry.config.id, recent = emptyList(),
        servers = emptyList(), pins = mapOf(entry.config.id to requireNotNull(entry.pin)), identities = emptyMap(),
    )

    @Test fun unrelatedRefreshesDoNotCancelAnOptedInRoundOrEraseItsResult() = runBlocking {
        val entry = profile(1)
        val storage = snapshot(entry)
        val original = requireNotNull(storage.probeRoster())
        var currentRoster = original
        val started = CompletableDeferred<() -> Boolean>()
        val result = CompletableDeferred<Unit>()
        var calls = 0
        val round = WorkspaceCheckRound(WorkspaceProbe { address, _, current ->
            assertEquals(entry.config.address,address)
            calls++
            started.complete(current)
            result.await()
            assertTrue(current())
            WorkspaceReachability.Reachable
        })
        val running = launch { round.once(original, original.profiles) { currentRoster === original } }
        try {
            val current = withTimeout(500) { started.await() }
            assertEquals(WorkspaceReachability.Checking, round.status(currentRoster, entry))
            val updated = storage.copy(active = "phone", recent = listOf("local-action"))
            assertNotSame(storage, updated)
            currentRoster = requireNotNull(updated.probeRoster(currentRoster))
            assertSame(original,currentRoster)
            assertTrue(current())
            assertEquals(WorkspaceReachability.Checking, round.status(currentRoster, entry))
            result.complete(Unit)
            withTimeout(500) { running.join() }
            assertEquals(WorkspaceReachability.Reachable, round.status(currentRoster, entry))
            round.once(currentRoster, currentRoster.profiles) { true }
            assertEquals(1,calls)
        } finally {
            round.retire()
            result.complete(Unit)
        }
    }

    @Test fun editAndRevertOrRestoreDoNotReadmitAnEarlierProbe() = runBlocking {
        val entry = profile(1)
        val storage = snapshot(entry)
        val original = requireNotNull(storage.probeRoster())
        var currentRoster = original
        val started = CompletableDeferred<() -> Boolean>()
        val result = CompletableDeferred<Unit>()
        var calls = 0
        val round = WorkspaceCheckRound(WorkspaceProbe { _, _, current ->
            calls++
            started.complete(current)
            result.await()
            assertFalse(current())
            WorkspaceReachability.Reachable
        })
        val running = launch { round.once(original, original.profiles) { currentRoster === original } }
        try {
            val current = withTimeout(500) { started.await() }
            val newPin = "SHA256:" + "B".repeat(43)
            val changed = storage.copy(pins = mapOf(entry.config.id to newPin))
            currentRoster = requireNotNull(changed.probeRoster(currentRoster))
            assertFalse(current())
            assertEquals(WorkspaceReachability.Unknown, round.status(currentRoster, entry.copy(pin = newPin)))
            currentRoster = requireNotNull(storage.probeRoster(currentRoster))
            assertNotSame(original,currentRoster)
            assertFalse(current())
            result.complete(Unit)
            withTimeout(500) { running.join() }
            assertEquals(WorkspaceReachability.Unknown, round.status(currentRoster,entry))
            round.once(currentRoster, currentRoster.profiles) { true }
            assertEquals(1,calls)
            val editedDevice = storage.copy(hosts = listOf(entry.config.copy(address = "new-fixture.invalid")))
            assertNotSame(currentRoster,editedDevice.probeRoster(currentRoster))
            assertNull((null as Workspaces?).probeRoster(currentRoster))
            assertNotSame(currentRoster, storage.probeRoster())
        } finally {
            round.retire()
            result.complete(Unit)
        }
    }

    @Test fun oneRoundUsesOnlyTheExactEligibleSavedProfilesAndNeverRetries() = runBlocking {
        val requested = mutableListOf<Pair<String, Int>>()
        val round = WorkspaceCheckRound(WorkspaceProbe { address, port, current ->
            assertTrue(current())
            requested += address to port
            if (requested.size == 1) WorkspaceReachability.Reachable else WorkspaceReachability.Unreachable
        })
        val owner = Any()
        val tracked = (0..13).map(::profile)
        val guarded = profile(99).let { it.copy(config = it.config.copy(unlock = true)) }
        val unpinned = profile(98).copy(pin = null)
        val unstrict = profile(97).let { it.copy(config = it.config.copy(strict = false)) }
        val invalid = profile(96).let { it.copy(config = it.config.copy(address = "https://not-a-host.invalid/")) }
        val candidates = listOf(guarded, unpinned, unstrict, invalid) + tracked
        round.once(owner, candidates) { false }
        assertTrue(requested.isEmpty())
        round.once(owner, candidates) { true }
        assertEquals(tracked.take(12).map { it.config.address to it.config.port.toInt() }, requested)
        assertEquals(WorkspaceReachability.Reachable, round.status(owner, tracked[0]))
        assertEquals(WorkspaceReachability.Unreachable, round.status(owner, tracked[1]))
        for (entry in listOf(guarded, unpinned, unstrict, invalid, tracked[12]))
            assertEquals(WorkspaceReachability.Unknown, round.status(owner, entry))
        val edited = tracked.first().let { it.copy(config = it.config.copy(user = "edited")) }
        assertEquals(WorkspaceReachability.Unknown, round.status(owner, edited))
        assertEquals(WorkspaceReachability.Unknown, round.status(owner, tracked[0].copy(pin = "SHA256:" + "B".repeat(43))))
        assertEquals(WorkspaceReachability.Unknown, round.status(Any(), tracked[0]))
        round.once(owner, candidates) { true }
        assertEquals(12, requested.size)
    }

    @Test fun aDelayedReplyCannotPublishAfterRetirementOrStartAnotherRound() = runBlocking {
        val profile = profile(1)
        val owner = Any()
        val admitted = CompletableDeferred<() -> Boolean>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val round = WorkspaceCheckRound(WorkspaceProbe { _, _, current ->
            calls++
            admitted.complete(current)
            withContext(NonCancellable) { release.await() }
            assertFalse(current())
            WorkspaceReachability.Reachable
        })
        val running = launch { round.once(owner, listOf(profile)) { true } }
        try {
            val current = withTimeout(500) { admitted.await() }
            assertEquals(WorkspaceReachability.Checking, round.status(owner, profile))
            assertTrue(current())
            round.retire()
            assertFalse(current())
            assertEquals(WorkspaceReachability.Unknown, round.status(owner, profile))
        } finally {
            round.retire()
            release.complete(Unit)
        }
        withTimeout(500) { running.join() }
        round.once(owner, listOf(profile)) { true }
        assertEquals(1, calls)
        assertEquals(WorkspaceReachability.Unknown, round.status(owner, profile))
    }
}
