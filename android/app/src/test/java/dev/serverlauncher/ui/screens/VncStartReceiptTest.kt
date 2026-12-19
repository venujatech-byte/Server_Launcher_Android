package dev.serverlauncher.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VncStartReceiptTest {
    @Test fun viewerUsesTheConfirmedStartedPortNotTheOriginalConfiguration() {
        assertEquals(5902.toUShort(), VncStartReceipt(5902,true).verifiedViewerPort)
        assertEquals(5999.toUShort(), VncStartReceipt(5999,true).verifiedViewerPort)
        assertNull(VncStartReceipt(5902,false).verifiedViewerPort)
    }

    @Test fun aStartReceiptCannotRouteToDisplayZeroOrAnArbitraryPort() {
        for (port in listOf(-1,3389,5899,5900,6000,65535,71000))
            assertNull(VncStartReceipt(port,true).verifiedViewerPort)
    }
}
