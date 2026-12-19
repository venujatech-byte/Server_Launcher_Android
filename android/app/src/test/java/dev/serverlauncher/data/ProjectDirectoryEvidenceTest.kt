package dev.serverlauncher.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectDirectoryEvidenceTest {
    @Test fun unknownPortCannotExcludeASavedMatch() {
        assertTrue(projectFilterNeedsListenerReport(true,true,null))
    }

    @Test fun emptySuccessIsNotAnUnavailableReport() {
        assertFalse(projectFilterNeedsListenerReport(true,true,emptySet()))
        assertFalse(projectFilterNeedsListenerReport(true,true,setOf(5173)))
    }

    @Test fun realTextMissAndUnfilteredDirectoryAreIndependentOfPorts() {
        assertFalse(projectFilterNeedsListenerReport(true,false,null))
        assertFalse(projectFilterNeedsListenerReport(false,true,null))
    }
}
