package dev.serverlauncher.data

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class BasicShellBindingRoboTest {
    @Test fun cancelledOwnerCannotSubmitBeforeUnbindIsDispatched() = runTest {
        val shell = FakeShellBinding(RuntimeEnvironment.getApplication())
        val request = launch(start = CoroutineStart.UNDISPATCHED) { shell.runBasicShell("id") }
        assertEquals(1, shell.binds)

        request.cancel()
        assertEquals("deliver the late connection before coroutine cleanup", 0, shell.unbinds)
        shell.connect()
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), shell.lines)

        request.join()
        assertEquals(1, shell.unbinds)
    }

    @Test fun activeOwnerCanSubmitOnceAndBindingHasAnEightSecondDeadline() = runTest {
        val shell = FakeShellBinding(RuntimeEnvironment.getApplication())
        var output: String? = "not completed"
        val request = launch(start = CoroutineStart.UNDISPATCHED) { output = shell.runBasicShell("id") }
        try {
            shell.connect()
            shell.connect()
            ShadowLooper.idleMainLooper()
            assertEquals(listOf("id"), shell.lines)
            advanceTimeBy(7_999)
            assertTrue(request.isActive)
            assertEquals(0, shell.unbinds)
            advanceTimeBy(1)
            runCurrent()
            assertTrue(request.isCompleted)
            assertNull(output)
            assertEquals(1, shell.unbinds)
        } finally {
            request.cancelAndJoin()
        }
    }
}

/** This fake never creates a Service or Process; the binding sends to a local Messenger only. */
private class FakeShellBinding(context: Context) : ContextWrapper(context) {
    var binds = 0
        private set
    var unbinds = 0
        private set
    val lines = mutableListOf<String>()
    private lateinit var component: ComponentName
    private lateinit var connection: ServiceConnection
    private val messenger = Messenger(Handler(Looper.getMainLooper()) {
        it.data.getString(SHELL_COMMAND)?.let(lines::add)
        true
    })

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        component = checkNotNull(service.component)
        assertEquals(IsolatedShellService::class.java.name, component.className)
        connection = conn
        binds++
        return true
    }

    override fun unbindService(conn: ServiceConnection) {
        assertTrue(conn === connection)
        unbinds++
    }

    fun connect() = connection.onServiceConnected(component, messenger.binder)
}
