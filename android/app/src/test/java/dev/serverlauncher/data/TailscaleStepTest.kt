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
}
