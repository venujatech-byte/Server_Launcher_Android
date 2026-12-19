package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.ExecutionOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.server_launcher_core.DesktopListenerState
import uniffi.server_launcher_core.DesktopServiceStatus
import uniffi.server_launcher_core.DesktopUnitState
import uniffi.server_launcher_core.XfceSessionVisibility
import uniffi.server_launcher_core.XrdpControl

class XrdpControlSpecTest {
    @Test fun onlyStockDebianAndAnObservedApplicableStateOfferReview() {
        val bookworm = "Debian GNU/Linux 12 (bookworm)"
        val trixie = "Debian GNU/Linux 13 (trixie)"
        val inactive = observed(DesktopUnitState.INACTIVE,DesktopListenerState.NOT_OBSERVED)
        val active = observed(DesktopUnitState.ACTIVE,DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED)
        assertTrue(xrdpControls(bookworm,null).isEmpty())
        for (os in listOf(null,"Debian 12","Debian GNU/Linux 11 (bullseye)","Ubuntu 24.04 LTS"))
            assertTrue(xrdpControls(os,inactive).isEmpty())
        assertEquals(listOf(XrdpControl.START),xrdpControls(bookworm,inactive))
        assertEquals(listOf(XrdpControl.RESTART,XrdpControl.STOP),xrdpControls(trixie,active))
        assertTrue(xrdpControls(bookworm,inactive.copy(port = 5901u)).isEmpty())
        for (listener in DesktopListenerState.entries.filter { it != DesktopListenerState.NOT_OBSERVED })
            assertTrue(xrdpControls(bookworm,inactive.copy(listener = listener)).isEmpty())
        for (listener in DesktopListenerState.entries.filter { it != DesktopListenerState.EXACT_IPV4_LOOPBACK_OBSERVED })
            assertEquals(listOf(XrdpControl.STOP),xrdpControls(bookworm,active.copy(listener = listener)))
        for (state in DesktopUnitState.entries.filter { it != DesktopUnitState.ACTIVE && it != DesktopUnitState.INACTIVE })
            assertTrue(xrdpControls(trixie,active.copy(service = state)).isEmpty())
    }

    @Test fun zeroExitNeedsTheExactObservationForTheReviewedControl() {
        val preflight = "Reviewed xrdp preflight passed; requesting one service action.\n"
        val active = preflight + "Active xrdp unit and IPv4 loopback listener observed. Desktop login was not tested.\n"
        val inactive = preflight + "xrdp unit confirmed inactive. No package, startup or data settings were changed.\n"
        val issue = "Unconfirmed fixture result"
        for (action in XrdpControl.entries) {
            val stop = action == XrdpControl.STOP
            val expected = if (stop) inactive else active
            val other = if (stop) active else inactive
            val confirmed = ExecutionOutput(stdout = expected,exitCode = 0L)
            assertEquals(ActivityResultCode.Success,action.checkObservation(confirmed,issue).outcome)
            for (stdout in listOf("",preflight,other,expected.trimEnd(),expected + expected,
                "unrelated\n$expected",expected + "unrelated\n")) {
                assertEquals(ExecutionOutput(exitCode = 0L,issue = issue),
                    action.checkObservation(confirmed.copy(stdout = stdout,stderr = "Unverified fixture error"),issue))
            }
            assertEquals(ExecutionOutput(exitCode = 0L,truncated = true,issue = issue),
                action.checkObservation(confirmed.copy(truncated = true),issue))
            val failed = confirmed.copy(exitCode = 1L,stderr = "Expected fixture failure")
            assertEquals(failed,action.checkObservation(failed,issue))
            assertEquals(ExecutionOutput(),action.checkObservation(ExecutionOutput(),issue))
        }
    }

    @Test fun unitOverrideClueRequiresCompleteBoundedMetadata() {
        val expectedPath = "/usr/lib/systemd/system/xrdp.service"
        val stock = "FragmentPath=$expectedPath\nSourcePath=\nDropInPaths=\n"
        assertEquals(XrdpUnitOverrides.NoneReported,xrdpUnitOverrides(stock))
        assertEquals(XrdpUnitOverrides.NoneReported,
            xrdpUnitOverrides("DropInPaths=\nFragmentPath=/lib/systemd/system/xrdp.service\nSourcePath=\n"))
        for (raw in listOf(
            stock.replace(expectedPath,"/etc/systemd/system/xrdp.service"),
            stock.replace("DropInPaths=\n","DropInPaths=/etc/systemd/system/xrdp.service.d/extra.conf\n"),
            stock.replace("SourcePath=\n","SourcePath=/etc/init.d/xrdp\n"),
        )) assertEquals(XrdpUnitOverrides.Reported,xrdpUnitOverrides(raw))
        for (raw in listOf(
            "",stock.trimEnd(),stock + "\n",stock.replace("SourcePath=\n",""),
            stock.replace("DropInPaths=\n",""),stock.replace("SourcePath=","SourcePath"),
            stock.replace(expectedPath,""),stock.replace(expectedPath,"relative"),
            stock.replace("DropInPaths=\n","DropInPaths= \n"),stock + "SourcePath=\n",
            stock + "Unrequested=/different/path\n",stock.replace("=\n","=\r\n"),
            stock.replaceFirst("\n","\r"),stock.replaceFirst("\n","\r\n"),
            stock.replace("SourcePath=\n","SourcePath=/example/" + "x".repeat(4096) + "\n"),
        )) assertEquals(XrdpUnitOverrides.Unknown,xrdpUnitOverrides(raw))
    }

    private fun observed(state: DesktopUnitState, listener: DesktopListenerState) =
        DesktopServiceStatus(3389u,false,false,state,DesktopUnitState.ACTIVE,XfceSessionVisibility(false,false),listener,false)
}
