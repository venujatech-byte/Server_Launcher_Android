package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DockerOfflineActionTest {
    @Test fun managedActionsAndCoveredOrPreviewScreensDoNotShowASecondReconnect() {
        for (flag in 0..3) {
            assertEquals(DockerOfflineAction.None,
                dockerOfflineAction(covered = flag == 0, preview = flag == 1, pending = flag == 2,
                    hasManagedRetry = flag == 3, managed = true, hasRemoteHost = true))
        }
    }

    @Test fun manualHostManagementAndNoHostOpenDistinctExplicitActions() {
        assertEquals(DockerOfflineAction.Reconnect, dockerOfflineAction(false,false,false,false,false,true))
        assertEquals(DockerOfflineAction.SshSetup, dockerOfflineAction(false,false,false,false,true,true))
        assertEquals(DockerOfflineAction.ChooseWorkspace, dockerOfflineAction(false,false,false,false,false,false))
    }
}
