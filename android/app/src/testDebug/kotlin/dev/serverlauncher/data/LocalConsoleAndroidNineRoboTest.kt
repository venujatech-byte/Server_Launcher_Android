package dev.serverlauncher.data

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class LocalConsoleAndroidNineRoboTest {
    private val actualSdk = Build.VERSION.SDK_INT

    @Before fun selectApi28Branch() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",28)
    }

    @After fun restoreFixtureSdk() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",actualSdk)
    }
    @Test fun cancelledOwnerCannotSubmitBeforeUnbindIsDispatched() = runTest {
        val shell = FakeShellBinding(RuntimeEnvironment.getApplication())
        val request = launch(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("id") { true } }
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
        var output: ShellResult? = null
        val request = launch(start = CoroutineStart.UNDISPATCHED) { output = shell.runLocalConsole("id") { true } }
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
            assertEquals(ShellState.ResponseDeadline,output?.state)
            assertEquals(1, shell.unbinds)
        } finally {
            request.cancelAndJoin()
        }
    }

    @Test fun freshOpaqueAddressForEachReviewAndAndroidEightDoesNotBind() = runTest {
        val shell = FakeShellBinding(RuntimeEnvironment.getApplication())
        repeat(2) {
            val request = launch(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("id") { true } }
            request.cancelAndJoin()
        }
        assertEquals(2,shell.addresses.size)
        assertNotEquals(shell.addresses[0],shell.addresses[1])
        assertTrue(shell.lines.isEmpty())
        ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",27)
        assertFalse(shell.supportsLocalConsole())
        assertEquals(ShellState.Unavailable,shell.runLocalConsole("id") { true }.state)
        assertEquals(2,shell.binds)
    }
}

/** This fake never creates a Service or Process; the binding sends to a local Messenger only. */
private class FakeShellBinding(context: Context) : ContextWrapper(context) {
    var binds = 0
        private set
    var unbinds = 0
        private set
    val lines = mutableListOf<String>()
    val addresses = mutableListOf<String>()
    private lateinit var component: ComponentName
    private lateinit var connection: ServiceConnection
    private val messenger = Messenger(Handler(Looper.getMainLooper()) {
        assertEquals(SHELL_CONSOLE,it.what)
        it.data.getString(SHELL_COMMAND)?.let(lines::add)
        true
    })

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        component = checkNotNull(service.component)
        assertEquals(IsolatedShellService::class.java.name, component.className)
        assertEquals(SHELL_CONSOLE_ACTION,service.action)
        assertEquals(Context.BIND_AUTO_CREATE,flags)
        assertEquals(SHELL_BIND_SCHEME,service.data?.scheme)
        addresses += checkNotNull(service.data?.schemeSpecificPart).also { assertTrue(consoleInstance.matches(it)) }
        connection = conn
        binds++
        return true
    }

    override fun bindIsolatedService(
        service: Intent, flags: Int, instanceName: String, executor: Executor, conn: ServiceConnection,
    ): Boolean = error("Android 9 must not call the API 29 named bind")

    override fun unbindService(conn: ServiceConnection) {
        assertTrue(conn === connection)
        unbinds++
    }

    fun connect() = connection.onServiceConnected(component, messenger.binder)
}
