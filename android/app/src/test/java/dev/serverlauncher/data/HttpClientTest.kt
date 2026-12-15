package dev.serverlauncher.data

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class HttpClientTest {
    private val draft = HttpDraft("Service health", address = "https://service.example/health")
    private fun rejected(input: HttpDraft) = assertThrows(IllegalArgumentException::class.java) { input.prepare() }
    private fun fake(request: Request, code: Int, text: String, type: String = "text/plain") =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
            .header("Set-Cookie", "private").header("Server", "sandbox")
            .body(text.toResponseBody(type.toMediaType())).build()

    @Test fun cleartextOnlyToExactLoopback() {
        for (host in listOf("127.0.0.1", "localhost")) {
            assertEquals(host, draft.copy(address = "http://$host:8080/").prepare().request.url.host)
            assertEquals("127.0.0.1", httpClient.dns.lookup(host).single().hostAddress)
        }
        for (url in listOf("http://192.168.1.1/", "http://127.0.0.2/", "http://localhost.example/",
            "http://localhost./", "http://127.1/", "http://2130706433/", "http://localhost@host/",
            "http://localhost\\@host/", "https://user:pass@example.com", "ftp://example.com",
            "https://example.com/#secret", "https://example.com/\u0000", "https://example.com:0/")) {
            rejected(draft.copy(address = url))
        }
    }

    @Test fun onlyExplicitMethodsAndHeaders() {
        for (bad in listOf("host: host", "content-length: 0", "Transfer-Encoding: chunked",
            "Proxy-Authorization: fake", "Connection: keep-alive", "Bad header: a", "no separator",
            "X-Test: first\nx-test: second", "X-Test: value\u0000")) rejected(draft.copy(headers = bad))
        rejected(draft.copy(method = "TRACE"))
        rejected(draft.copy(body = "body without method"))
        rejected(draft.copy(method = "POST", body = "x".repeat(65537)))
        rejected(draft.copy(method = "POST", headers = "Content-Type: text/plain; charset=iso-8859-1"))
        rejected(draft.copy(address = "http://localhost", headers = "Authorization: Bearer token"))
    }

    @Test fun immutableReviewMatchesSentMethodHeaderBodyAndRoute() {
        val payload = "{\"hello\":\"東京\"}"
        val request = draft.copy(method = "PATCH", headers = "Accept: text/plain\nContent-Type: application/json", body = payload).prepare()
        assertTrue(request.review.contains("PATCH https://service.example/health"))
        assertTrue(request.review.contains("Accept: text/plain"))
        assertTrue(request.review.endsWith(payload))
        assertEquals(payload, Buffer().also { request.request.body!!.writeTo(it) }.readUtf8())
        assertEquals("PATCH", request.request.method)
    }

    @Test fun encryptedTemplateContentsExcludeHeadersBodyAndQueries() {
        val secret = "secret-value"
        val template = draft.copy(headers = "Authorization: $secret", body = secret).template()
        val raw = writeHttpTemplates(listOf(template))!!
        assertFalse(raw.contains(secret))
        assertEquals(listOf(template), readHttpTemplates(raw))
        assertNull(writeHttpTemplates(emptyList()))
        assertThrows(IllegalArgumentException::class.java) { draft.copy(address = draft.address + "?key=x").template() }
        assertThrows(IllegalArgumentException::class.java) { draft.copy(address = draft.address + "/token").template() }
        assertThrows(IllegalArgumentException::class.java) { writeHttpTemplates(listOf(template, template)) }
        assertThrows(IllegalArgumentException::class.java) { readHttpTemplates("""[{"name":"http","method":"GET","address":"file:///etc"}]""") }
    }

    @Test fun bothReadAndWriteEnforceTheSameRouteLimitAndNames() {
        val full = List(100) { draft.copy(name = "Service $it").template() }
        assertEquals(full, readHttpTemplates(writeHttpTemplates(full)))
        val tooMany = full + draft.template()
        val duplicate = full.take(1) + draft.copy(name = "service 0").template()
        val unsafe = listOf(HttpTemplate("Bad", "GET", "https://service.example/?secret"))
        for (entries in listOf(tooMany, duplicate, unsafe)) {
            assertThrows(IllegalArgumentException::class.java) { writeHttpTemplates(entries) }
            val raw = kotlinx.serialization.json.Json.encodeToString(entries)
            assertThrows(IllegalArgumentException::class.java) { readHttpTemplates(raw) }
        }
    }

    @Test fun responseHeaderLimitKeepsOnlyCompleteRows() {
        val request = draft.prepare().request
        fake(request, 200, "body").newBuilder()
            .header("X-Large", "x".repeat(64 * 1024)).header("X-Other", "not included").build().use {
                val reply = it.preview(System.nanoTime())
                assertTrue(reply.truncated)
                assertTrue(reply.headers.length <= 16 * 1024)
                assertTrue("Server: sandbox" in reply.headers)
                assertFalse("X-Large" in reply.headers || "X-Other" in reply.headers)
                assertEquals("body", reply.body)
            }
        rejected(draft.copy(headers = "\n".repeat(8192)))
    }

    @Test fun previewIsBoundedAndBinaryIsNeverRendered() {
        val request = draft.prepare().request
        fake(request, 400, "x".repeat(70_000)).use {
            val reply = it.preview(System.nanoTime())
            assertEquals(400, reply.status)
            assertEquals(65536, reply.body.length)
            assertTrue(reply.truncated)
            assertFalse(reply.headers.contains("private"))
            assertTrue(reply.headers.contains("sandbox"))
        }
        fake(request, 200, "<b>not markup</b>", "application/octet-stream").use {
            val reply = it.preview(System.nanoTime())
            assertTrue(reply.binary)
            assertTrue(reply.body.isEmpty())
        }
    }

    @Test fun requestIsSingleUseEvenWhenResponseRedirects() = runBlocking {
        assertFalse(httpClient.followRedirects)
        assertFalse(httpClient.followSslRedirects)
        assertFalse(httpClient.retryOnConnectionFailure)
        assertTrue(httpClient.callTimeoutMillis in 1..25_000)
        val calls = AtomicInteger()
        val factory = httpClient.newBuilder().addInterceptor {
            calls.incrementAndGet()
            fake(it.request(), 302, "").newBuilder().header("Location", "https://other.example").build()
        }.build()
        val plan = draft.prepare()
        assertEquals(302, plan.send(factory).status)
        assertTrue(runCatching { plan.send(factory) }.exceptionOrNull() is IllegalStateException)
        assertEquals(1, calls.get())
    }

    @Test fun cancellingTheScreenCancelsTheUnderlyingCall() = runBlocking {
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val holder = CompletableDeferred<Call>()
        val factory = httpClient.newBuilder().addInterceptor {
            holder.complete(it.call())
            started.countDown()
            released.await(3, TimeUnit.SECONDS)
            fake(it.request(), 200, "done")
        }.build()
        val operation = launch(start = CoroutineStart.UNDISPATCHED) { draft.prepare().send(factory) }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            operation.cancelAndJoin()
            assertTrue(holder.await().isCanceled())
        } finally { released.countDown() }
    }

    @Test fun noHiddenPathComponentsInSavedTemplates() {
        for (suffix in listOf("/secret/../public", "/secret/%2e%2e/public", "/api-key", "/session", "/%61uth")) {
            val input = draft.copy(address = "https://service.example" + suffix)
            assertThrows(IllegalArgumentException::class.java) { input.template() }
        }
        assertEquals("https://service.example", draft.copy(address = "https://service.example").template().address)
    }

    @Test fun maskCredentialMetadataAndSkipUntrustedEncodings() {
        for (header in listOf("X-Auth", "X-Session-ID", "X-Access-Key", "X-JWT", "X-Credential")) {
            rejected(draft.copy(address = "http://localhost", headers = "$header: private"))
        }
        val request = draft.prepare().request
        fake(request, 302, "compressed bytes").newBuilder()
            .header("X-Session-ID", "private")
            .header("Location", "/reset?code=private")
            .header("Content-Encoding", "gzip").build().use {
                val response = it.preview(System.nanoTime())
                assertTrue(response.binary)
                assertEquals("", response.body)
                assertFalse(response.headers.contains("private"))
                assertTrue(response.headers.contains("Location: [hidden]"))
            }
        fake(request, 200, "français", "text/plain; charset=ISO-8859-1").use {
            assertEquals("français", it.preview(System.nanoTime()).body)
        }
    }
}
