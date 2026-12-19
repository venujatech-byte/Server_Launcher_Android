package dev.serverlauncher.ui.nav

import android.net.DnsResolver
import android.net.InetAddresses
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.annotation.RequiresApi
import dev.serverlauncher.data.validRemoteAddress
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val CONNECT_MS = 850

/** One TCP connect, no protocol bytes, never a proxy or a fresh SSH session. */
internal object WorkspaceTcpProbe : WorkspaceProbe {
    override suspend fun check(address: String, port: Int, current: () -> Boolean): WorkspaceReachability {
        if (port !in 1..65535 || !validRemoteAddress(address) || !current()) return WorkspaceReachability.Unknown
        val ip = address.literalV4() ?: if (Build.VERSION.SDK_INT >= 29) {
            PlatformWorkspaceDns.resolve(address, current)
        } else null // Avoid an uncancellable hostname lookup on older Android.
        if (ip == null || !current()) return WorkspaceReachability.Unknown
        return withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { reply ->
                // Specify a numeric InetAddress and opt out of both SOCKS and HTTP proxies.
                val result = try {
                    Socket(Proxy.NO_PROXY).use { socket ->
                        reply.invokeOnCancellation { runCatching { socket.close() } }
                        if (reply.isActive && current()) {
                            socket.connect(InetSocketAddress(ip, port), CONNECT_MS)
                            WorkspaceReachability.Reachable
                        } else WorkspaceReachability.Unknown
                    }
                } catch (_: IOException) {
                    WorkspaceReachability.Unreachable
                } catch (_: SecurityException) {
                    WorkspaceReachability.Unknown
                }
                if (reply.isActive) reply.resume(result)
            }
        }
    }
}

/** Called only after the existing strict single-address validator. */
private fun String.literalV4(): InetAddress? {
    val parts = split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    parts.forEachIndexed { index, part ->
        val value = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        bytes[index] = value.toByte()
    }
    return InetAddress.getByAddress(bytes)
}

@RequiresApi(29)
private object PlatformWorkspaceDns {
    private val direct = Executor { it.run() }

    suspend fun resolve(address: String, current: () -> Boolean): InetAddress? {
        if (!current()) return null
        if (InetAddresses.isNumericAddress(address)) return InetAddresses.parseNumericAddress(address)
        return suspendCancellableCoroutine { reply ->
            val cancel = CancellationSignal()
            reply.invokeOnCancellation { cancel.cancel() }
            if (!reply.isActive || !current()) {
                if (reply.isActive) reply.resume(null)
                return@suspendCancellableCoroutine
            }
            try {
                DnsResolver.getInstance().query(null, address, DnsResolver.FLAG_NO_RETRY, direct, cancel,
                    object : DnsResolver.Callback<List<InetAddress>> {
                        override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                            if (reply.isActive) reply.resume(answer.firstOrNull().takeIf { rcode == 0 })
                        }
                        override fun onError(error: DnsResolver.DnsException) {
                            if (reply.isActive) reply.resume(null)
                        }
                    })
            } catch (_: SecurityException) {
                if (reply.isActive) reply.resume(null)
            } catch (_: IllegalArgumentException) {
                if (reply.isActive) reply.resume(null)
            } catch (_: OperationCanceledException) {
                if (reply.isActive) reply.resume(null)
            }
        }
    }
}
