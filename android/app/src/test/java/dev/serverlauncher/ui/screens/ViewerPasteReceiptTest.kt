package dev.serverlauncher.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerPasteReceiptTest {
    @Test fun timerStartsWithTheOfferAndNotWithItsAcknowledgement() {
        val receipt = ViewerPasteReceipt(391L)
        assertFalse(receipt.fresh(390L))
        assertTrue(receipt.fresh(391L))
        assertTrue(receipt.fresh(30_390L))
        assertTrue(receipt.remaining(30_390L) == 1L)
        assertFalse(receipt.fresh(30_391L))
        assertFalse(receipt.fresh(Long.MAX_VALUE))
    }

    @Test fun neverAcceptsAClockBeforeBootOrAnOverflowedDeadline() {
        assertFalse(ViewerPasteReceipt(-1).fresh(0))
        assertFalse(ViewerPasteReceipt(Long.MIN_VALUE).fresh(Long.MAX_VALUE))
        assertTrue(ViewerPasteReceipt(Long.MAX_VALUE).fresh(Long.MAX_VALUE))
    }
}
