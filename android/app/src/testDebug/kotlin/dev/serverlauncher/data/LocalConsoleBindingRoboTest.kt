package dev.serverlauncher.data

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Exercise the named binding and real Messenger client, never an Android service or child process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(ExperimentalCoroutinesApi::class)
class LocalConsoleBindingRoboTest {
    @Test fun invalidOrUnfocusedInputNeverBindsAndRefusalNeverFallsBack() = runTest {
        val shell = NamedBinding(RuntimeEnvironment.getApplication())
        assertEquals(ShellState.Unavailable,shell.runLocalConsole("id; pwd") { true }.state)
        assertEquals(ShellState.Unavailable,shell.runLocalConsole("fixture-unknown") { true }.state)
        assertEquals(ShellState.Stopped,shell.runLocalConsole("id") { false }.state)
        assertTrue(shell.calls.isEmpty())

        shell.allow = false
        assertEquals(ShellState.BindRefused,shell.runLocalConsole("id") { true }.state)
        val refused = shell.calls.single()
        assertFalse(refused.bound)
        assertTrue(refused.sent.isEmpty())
        assertEquals(0,shell.legacyBinds)
    }

    @Test fun reviewedCommandsUseFreshNamedBindingsAndRejectSameAppResults() = runTest {
        val shell = NamedBinding(RuntimeEnvironment.getApplication())
        val first = async(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("id") { true } }
        val original = shell.calls.single()
        assertEquals(ComponentName(shell,IsolatedShellService::class.java),original.component)
        assertEquals(SHELL_CONSOLE_ACTION,original.action)
        assertEquals(Context.BIND_AUTO_CREATE,original.flags)
        assertTrue(original.instance.matches(Regex("console_[0-9a-f]{32}")))

        original.connect(ComponentName(shell,"fixture.ForeignBinding"))
        ShadowLooper.idleMainLooper()
        assertTrue(original.sent.isEmpty())
        original.connect()
        original.connect()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(SHELL_CONSOLE to "id"),original.sent)

        // This local Messenger has the caller app's real fixture UID. Do not spoof a success UID.
        original.sameAppReply()
        ShadowLooper.idleMainLooper()
        runCurrent()
        assertTrue("Matching mode and well-formed text cannot make a same-app reply trusted",first.isActive)
        original.connection.onBindingDied(original.component)
        assertEquals(ShellState.ServiceLost,first.await().state)
        assertTrue(original.unbound)

        val second = async(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("uname -a") { true } }
        val next = shell.calls.last()
        assertEquals(2,shell.calls.size)
        assertEquals(original.component,next.component)
        assertEquals(original.action,next.action)
        assertTrue(next.instance.matches(Regex("console_[0-9a-f]{32}")))
        assertNotEquals(original.instance,next.instance)
        next.connect()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(SHELL_CONSOLE to "uname -a"),next.sent)
        second.cancelAndJoin()
        assertTrue(next.unbound)
        assertEquals(0,shell.legacyBinds)
    }

    @Test fun queuedConnectionsCannotSubmitForARevokedOrCancelledOwner() = runTest {
        val shell = NamedBinding(RuntimeEnvironment.getApplication())
        var eligible = true
        val left = async(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("pwd") { eligible } }
        val old = shell.calls.single()
        eligible = false
        old.connect()
        ShadowLooper.idleMainLooper()
        assertEquals(ShellState.Stopped,left.await().state)
        assertTrue(old.sent.isEmpty())
        assertTrue(old.unbound)

        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("id") { true } }
        val queued = shell.calls.last()
        cancelled.cancel()
        assertFalse("Deliver the late callback before the cancellation continuation unbinds",queued.unbound)
        queued.connect()
        ShadowLooper.idleMainLooper()
        cancelled.join()
        assertTrue(queued.sent.isEmpty())
        assertTrue(queued.unbound)
        assertEquals(0,shell.legacyBinds)
    }

    @Test fun refusalBindDeadlineAndLateResponseHaveDifferentOutcomes() = runTest {
        val shell = NamedBinding(RuntimeEnvironment.getApplication())
        fun begin() = async(start = CoroutineStart.UNDISPATCHED) { shell.runLocalConsole("id") { true } }

        val denied = begin()
        val first = shell.calls.last()
        first.connection.onNullBinding(ComponentName(shell,"fixture.NotTheService"))
        runCurrent()
        assertTrue(denied.isActive)
        first.connection.onNullBinding(first.component)
        assertEquals(ShellState.BindRefused,denied.await().state)
        assertTrue(first.unbound)

        val noConnection = begin()
        val binding = shell.calls.last()
        advanceTimeBy(8_001)
        assertEquals(ShellState.BindDeadline,noConnection.await().state)
        assertTrue(binding.unbound)
        binding.connect()
        ShadowLooper.idleMainLooper()
        assertTrue(binding.sent.isEmpty())

        val noReply = begin()
        val connected = shell.calls.last()
        connected.connect()
        ShadowLooper.idleMainLooper()
        advanceTimeBy(8_001)
        assertEquals(ShellState.ResponseDeadline,noReply.await().state)
        assertEquals(listOf(SHELL_CONSOLE to "id"),connected.sent)
        assertTrue(connected.unbound)
        connected.sameAppReply()
        ShadowLooper.idleMainLooper()
        assertEquals(ShellState.ResponseDeadline,noReply.await().state)
        assertEquals(0,shell.legacyBinds)
    }

    private class NamedBinding(context: Context) : ContextWrapper(context) {
        var allow = true
        var legacyBinds = 0
        val calls = mutableListOf<Call>()

        override fun bindIsolatedService(
            service: Intent, flags: Int, instanceName: String, executor: Executor, conn: ServiceConnection,
        ): Boolean {
            calls += Call(checkNotNull(service.component),service.action,flags,instanceName,conn,allow)
            return allow
        }

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            legacyBinds++
            return false
        }

        override fun unbindService(conn: ServiceConnection) {
            val call = calls.singleOrNull { it.connection === conn && it.bound }
                ?: throw IllegalArgumentException("Fixture connection was never bound")
            assertFalse("Unbind only once",call.unbound)
            call.unbound = true
        }
    }

    private class Call(
        val component: ComponentName, val action: String?, val flags: Int, val instance: String,
        val connection: ServiceConnection, val bound: Boolean,
    ) {
        var unbound = false
        val sent = mutableListOf<Pair<Int,String?>>()
        private var reply: Messenger? = null
        private val messenger = Messenger(Handler(Looper.getMainLooper()) {
            sent += it.what to it.data.getString(SHELL_COMMAND)
            reply = it.replyTo
            true
        })

        fun connect(name: ComponentName = component) {
            check(bound)
            connection.onServiceConnected(name,messenger.binder)
        }

        fun sameAppReply() {
            checkNotNull(reply).send(Message.obtain().apply {
                what = SHELL_CONSOLE
                arg1 = 0
                data = Bundle().apply { putString(SHELL_TEXT,"inert same-app fixture") }
            })
        }
    }
}
