package dev.serverlauncher.data

import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

internal val httpMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
private val loopbackNames = setOf("127.0.0.1", "localhost")
private val managedHeaders = setOf("host", "content-length", "connection", "transfer-encoding", "te",
    "trailer", "upgrade", "accept-encoding", "expect", "http2-settings")
private val privateHeader = Regex(
    "cookie|auth|token|password|api[-_]?key|secret|session|credential|bearer|csrf|jwt|access[-_]?key",
    RegexOption.IGNORE_CASE,
)
private val redirectHeaders = setOf("location", "content-location", "link", "referer")
private val publicSegment = Regex("[A-Za-z0-9._~-]{0,32}")
private fun hideHeader(name: String, value: String) =
    privateHeader.containsMatchIn(name) || name.equals("Refresh", true) ||
        name.lowercase() in redirectHeaders &&
            value.any { it in "?#@" }

private val headerName = Regex("[A-Za-z0-9!#$%&'*+.^_~|-]+")
private const val PREVIEW_BYTES = 64 * 1024
private const val HEADER_CHARS = 16 * 1024

private fun endpoint(text: String): HttpUrl {
    require(text.length in 1..4096 && text.all { it.code in 33..126 } && '\\' !in text) {
        "Enter an absolute URL. Encode spaces or non-ASCII characters."
    }
    val uri = runCatching { URI(text) }.getOrNull()
    require(uri?.host != null && uri.userInfo == null && uri.fragment == null) {
        "Enter a valid hostname without embedded credentials or a fragment."
    }
    val url = text.toHttpUrlOrNull()
    require(url != null && (url.isHttps || url.host in loopbackNames && uri.host.lowercase() in loopbackNames)) {
        "Use HTTPS. Plain HTTP is limited to localhost and 127.0.0.1 on this phone."
    }
    return url
}

internal data class HttpDraft(
    val name: String = "",
    val method: String = "GET",
    val address: String = "",
    val headers: String = "",
    val body: String = "",
) {
    override fun toString() = "HTTP draft (private)"

    fun prepare(): HttpPlan {
        val url = endpoint(address)
        require(method in httpMethods) { "Choose an HTTP method." }
        require(headers.length <= 8192 && headers.lineSequence().take(49).count() <= 48) { "Use at most 48 headers and 8 KiB." }
        val fields = Headers.Builder()
        val seen = mutableSetOf<String>()
        headers.lineSequence().filter { it.isNotEmpty() }.forEach { line ->
            val name = line.substringBefore(':')
            val value = line.substringAfter(':', "").trim(' ')
            require(':' in line && name.matches(headerName) && value.all { it.code in 32..126 }) {
                "Use one printable Name: value header per line."
            }
            val key = name.lowercase()
            require(key !in managedHeaders && !key.startsWith("proxy-")) { "Remove transport or proxy headers." }
            require(seen.add(key)) { "Remove duplicate header names." }
            require(url.isHttps || !privateHeader.containsMatchIn(name)) { "Sensitive headers require HTTPS." }
            fields.add(name, value)
        }
        require(body.length <= PREVIEW_BYTES && body.reviewedUtf8Size(multiline = true) in 0..PREVIEW_BYTES) {
            "Use up to 64 KiB of UTF-8 text without hidden control characters."
        }
        val needsBody = method in listOf("POST", "PUT", "PATCH")
        require(body.isEmpty() || needsBody || method == "DELETE") { "This method does not accept a request body." }
        val payload = if (needsBody || body.isNotEmpty()) {
            val contentType = fields["Content-Type"] ?: "text/plain; charset=utf-8"
            val media = contentType.toMediaTypeOrNull()
            require(media != null && (media.parameter("charset") == null || media.charset() == Charsets.UTF_8)) {
                "Choose a valid UTF-8 Content-Type."
            }
            fields.set("Content-Type", contentType)
            body.toByteArray().toRequestBody(media)
        } else null
        fields.set("Accept-Encoding", "identity")
        val request = Request.Builder().url(url).method(method, payload).headers(fields.build())
            .tag(Attempt::class.java, Attempt()).build()
        return HttpPlan(request, buildString {
            appendLine("$method $url")
            for ((key, value) in request.headers) appendLine("$key: $value")
            if (payload != null) appendLine().append(body)
        })
    }

    /** Persist a reviewed non-secret route only. Draft headers, body and query parameters never leave memory. */
    fun template() = HttpTemplate(name.trim(), method, address).also { it.validate() }
}

@Serializable
internal data class HttpTemplate(val name: String, val method: String, val address: String) {
    override fun toString() = "HTTP template (private)"
    fun validate() {
        val url = endpoint(address)
        require(method in httpMethods && name.length in 1..64 &&
            name.all { it.isLetterOrDigit() || it in " ._()-" } && name == name.trim()) {
            "Give the template a short, non-secret name."
        }
        // Check the literal route too. OkHttp normalizes /secret/../public and encoded dot
        // segments before validation; persisting that original string would still save the secret.
        val path = URI(address).rawPath.ifEmpty { "/" }
        require(url.query == null && address.length <= 512 && path == url.encodedPath &&
            url.encodedPathSegments.all { publicSegment.matches(it) && !privateHeader.containsMatchIn(it) }) {
            "Only save simple public paths, with no query parameters or tokens."
        }
    }
}

private fun List<HttpTemplate>.validated() = apply {
    require(size <= 100)
    val names = mutableSetOf<String>()
    for (entry in this) {
        entry.validate()
        require(names.add(entry.name.lowercase()))
    }
}

internal fun readHttpTemplates(raw: String?): List<HttpTemplate> =
    raw?.let { Json.decodeFromString<List<HttpTemplate>>(it).validated() }.orEmpty()

internal fun writeHttpTemplates(templates: List<HttpTemplate>): String? =
    if (templates.isEmpty()) null else Json.encodeToString(templates.validated())

private class Attempt {
    val started = AtomicBoolean()
    var originalHeaders: Headers? = null
}
internal val httpClient by lazy {
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String) = if (hostname in loopbackNames)
                listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) else Dns.SYSTEM.lookup(hostname)
        })
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS).writeTimeout(10, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val attempt = chain.request().tag(Attempt::class.java)
            if (attempt == null || !attempt.started.compareAndSet(false, true))
                throw ProtocolException("A second network attempt requires a new review.")
            val response = chain.proceed(chain.request())
            // OkHttp 4 retries a 503 with Retry-After: 0 even when connection retries are off.
            // Suppress the retry directive only inside the transport, not in the user's preview.
            if (response.code == 503 && response.header("Retry-After") != null) {
                attempt.originalHeaders = response.headers
                response.newBuilder().removeHeader("Retry-After").build()
            } else response
        }.build()
}

internal class HttpPlan(internal val request: Request, val review: String) {
    private val consumed = AtomicBoolean()
    suspend fun send(factory: Call.Factory = httpClient): HttpReply {
        check(consumed.compareAndSet(false, true)) { "Review each HTTP request before sending." }
        val start = System.nanoTime()
        return suspendCancellableCoroutine { waiting ->
            val call = factory.newCall(request)
            waiting.invokeOnCancellation { call.cancel() }
            if (!waiting.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val preview = response.use { it.preview(start) }
                        waiting.resume(preview)
                    } catch (e: Exception) { waiting.resumeWithException(e) }
                }
            })
        }
    }
}

internal class HttpReply(
    val status: Int, val elapsedMs: Long, val headers: String, val body: String,
    val truncated: Boolean, val binary: Boolean,
)

internal fun Response.preview(start: Long): HttpReply {
    val receivedHeaders = request.tag(Attempt::class.java)?.originalHeaders ?: headers
    var headersClipped = false
    val shownHeaders = buildString {
        appendLine("$protocol $code")
        for (i in 0 until receivedHeaders.size) {
            val name = receivedHeaders.name(i)
            val value = receivedHeaders.value(i)
            val shown = if (hideHeader(name, value)) "[hidden]" else value
            if (length + name.length + shown.length + 3 > HEADER_CHARS) {
                headersClipped = true
                break
            }
            append(name).append(": ").appendLine(shown)
        }
    }
    val source = body?.source()
    val chunk = Buffer()
    while (source != null && chunk.size <= PREVIEW_BYTES) {
        if (source.read(chunk, PREVIEW_BYTES + 1L - chunk.size) == -1L) break
    }
    val clipped = chunk.size > PREVIEW_BYTES
    val bytes = chunk.readByteArray(minOf(chunk.size, PREVIEW_BYTES.toLong()))
    val type = body?.contentType()
    val encoded = receivedHeaders.values("Content-Encoding").any { !it.equals("identity", true) }
    val binary = bytes.isNotEmpty() && (encoded || 0.toByte() in bytes || type != null &&
        type.type != "text" && !type.subtype.endsWith("json") && !type.subtype.endsWith("xml") &&
        type.subtype !in setOf("javascript", "x-www-form-urlencoded"))
    val charset = type?.charset() ?: Charsets.UTF_8
    return HttpReply(code, (System.nanoTime() - start) / 1_000_000L,
        shownHeaders, if (binary) "" else bytes.toString(charset),
        clipped || headersClipped, binary)
}

internal fun httpFailure(error: Exception): String = when (error) {
    is SSLException -> "TLS verification failed. Check the hostname and certificate."
    is java.io.InterruptedIOException -> "Request timed out. The server may already have received it."
    is ProtocolException -> "The server requested a retry or returned an invalid response. No automatic replay."
    else -> "Request failed. Check connectivity and endpoint details before retrying."
}
