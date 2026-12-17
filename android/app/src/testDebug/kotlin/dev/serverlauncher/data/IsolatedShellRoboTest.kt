package dev.serverlauncher.data

import android.content.Intent
import android.content.pm.ServiceInfo
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IsolatedShellRoboTest {
    @Test fun serviceRefusesToReturnBinderOutsideIsolatedProcess() {
        val service = Robolectric.buildService(IsolatedShellService::class.java).create()
        try { assertNull(service.get().onBind(Intent(SHELL_CONSOLE_ACTION))) } finally { service.destroy() }
    }

    @Test fun manifestMustBePrivateIsolatedWithDedicatedName() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getServiceInfo(
            Intent(app, IsolatedShellService::class.java).component!!, 0)
        assertFalse(info.exported)
        assertTrue(info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0)
        assertTrue(app.supportsLocalConsole())
    }

}
