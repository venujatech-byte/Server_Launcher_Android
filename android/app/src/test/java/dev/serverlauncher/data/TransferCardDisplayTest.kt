package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class TransferCardDisplayTest {
    @Test fun aMovingCardShowsOnlyMeasuredProgressBelowOneHundredPercent() {
        val initial = measuredTransferCard(0u,200u,isArchive = false,stopRequested = false)
        val halfway = measuredTransferCard(100u,200u,isArchive = false,stopRequested = false)
        val nearEnd = measuredTransferCard(ULong.MAX_VALUE - 1u,ULong.MAX_VALUE,isArchive = false,stopRequested = false)
        assertEquals(TransferCardPhase.Moving,initial.phase)
        assertEquals(0f,requireNotNull(initial.fraction),0f)
        assertEquals(.5f,requireNotNull(halfway.fraction),0f)
        assertEquals(99,(requireNotNull(nearEnd.fraction) * 100).toInt())
    }

    @Test fun aFinalMeasuredByteIsConfirmingOrArchiveFinalizationNeverFinishedOrOneHundred() {
        val ordinary = measuredTransferCard(128u,128u,isArchive = false,stopRequested = false)
        val archive = measuredTransferCard(128u,128u,isArchive = true,stopRequested = false)
        assertEquals(TransferCardDisplay(TransferCardPhase.Confirming,null),ordinary)
        assertEquals(TransferCardDisplay(TransferCardPhase.FinalizingArchive,null),archive)
    }

    @Test fun unknownEmptyAndIncoherentTotalsStayIndeterminateAndCannotClaimFinalization() {
        for (display in listOf(
            measuredTransferCard(16u,null,isArchive = false,stopRequested = false),
            measuredTransferCard(0u,0u,isArchive = true,stopRequested = false),
            measuredTransferCard(130u,128u,isArchive = false,stopRequested = false),
        )) assertEquals(TransferCardDisplay(TransferCardPhase.Moving,null),display)
    }

    @Test fun anActualStopRequestHidesProgressAndConfirmationWithoutClaimingTheOutcome() {
        for (isArchive in listOf(false,true)) {
            for (done in listOf(0uL,50uL,100uL)) {
                val display = measuredTransferCard(done,100u,isArchive,stopRequested = true)
                assertEquals(TransferCardDisplay(TransferCardPhase.Stopping,null),display)
            }
        }
        assertEquals(TransferCardDisplay(TransferCardPhase.Stopping,null),
            measuredTransferCard(10u,null,isArchive = false,stopRequested = true))
    }
}
