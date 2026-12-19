package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TailscaleStepTest {
    @Test fun onlyOneTapPreChallengeStagesUseInlineConnectionStatus() {
        assertEquals(listOf(TailscaleStep.Review,TailscaleStep.Connecting),
            TailscaleStep.entries.filter { it.showsInlineCheck(oneTap = true) })
        assertEquals(emptyList<TailscaleStep>(),
            TailscaleStep.entries.filter { it.showsInlineCheck(oneTap = false) })
    }

    @Test fun onlyTheSameExplicitRouteCanRetryARecoverableFailureInline() {
        for (step in TailscaleStep.entries) for (sameTap in listOf(false,true))
            for (recoverable in listOf(false,true)) {
                val expected = step == TailscaleStep.Failed && sameTap && recoverable
                assertEquals(expected, step.canRetryInline(sameTap, recoverable))
            }
    }
}
