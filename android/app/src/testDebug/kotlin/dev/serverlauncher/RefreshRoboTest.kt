package dev.serverlauncher

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import dev.serverlauncher.ui.screens.awaitNextRead
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class RefreshRoboTest {
    @Test fun pauseCancelsPendingReadAndResumeDoesNotReplayMissedTicks() = runTest {
        val seconds = mutableStateOf(0)
        var reads = 0
        val worker = launch {
            while (isActive) {
                reads++
                awaitNextRead(seconds)
            }
        }
        fun change(value: Int) {
            seconds.value = value
            Snapshot.sendApplyNotifications()
            runCurrent()
        }
        advanceTimeBy(60_000)
        check(reads == 1)
        change(60)
        check(reads == 2)
        advanceTimeBy(45_000)
        change(0)
        advanceTimeBy(80_000)
        check(reads == 2)
        change(10)
        check(reads == 3)
        advanceTimeBy(10_001)
        check(reads == 4)
        worker.cancelAndJoin()
        advanceTimeBy(60_000)
        check(reads == 4)
    }
}
