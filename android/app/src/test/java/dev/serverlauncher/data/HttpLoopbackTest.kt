package dev.serverlauncher.data

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** A real socket on the ephemeral loopback port only. No device, public endpoint or credential. */
class HttpLoopbackTest {
    private fun checkExchange(status: String, extra: String = "") {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            ServerSocket(0, 2, address).use { server ->
                val root = "http://localhost:" + server.localPort
                val seen = executor.submit(Callable {
                    server.soTimeout = 4_000
                    val record = server.accept().use { client ->
                        client.soTimeout = 4_000
                        val source = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val requestLine = source.readLine()
                        val headers = generateSequence { source.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val length = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                        val body = CharArray(length)
                        var read = 0
                        while (read < length) {
                            val count = source.read(body, read, length - read)
                            require(count > 0)
                            read += count
                        }
                        val response = "HTTP/1.1 $status\r\n$extra" +
                            "Content-Length: 5\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nreply"
                        client.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                        requestLine to String(body)
                    }
                    server.soTimeout = 350
                    try { server.accept().use { error("Unexpected second connection") } }
                    catch (_: SocketTimeoutException) { record }
                })
                val plan = HttpDraft(method = "POST", address = "$root/local", body = "reviewed once").prepare()
                val response = runBlocking { plan.send() }
                assertEquals(status.substringBefore(' ').toInt(), response.status)
                assertEquals("reply", response.body)
                if (extra.isNotEmpty()) assertTrue(response.headers.contains(extra.trim()))
                assertEquals("POST /local HTTP/1.1" to "reviewed once", seen.get(5, TimeUnit.SECONDS))
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun sendsReviewedBodyExactlyOnce() = checkExchange("200 OK")
    @Test fun doesNotFollowSameOriginRedirect() = checkExchange("307 Temporary Redirect", "Location: /elsewhere\r\n")
    @Test fun returnsAnImmediateRetryResponseWithoutReplaying() =
        checkExchange("503 Service Unavailable", "Retry-After: 0\r\n")
}
