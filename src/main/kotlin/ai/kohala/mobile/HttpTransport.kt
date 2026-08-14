package ai.kohala.mobile

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** One HTTP request as issued by the client. */
class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
)

/** A fully-buffered HTTP response. */
class HttpResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
)

/**
 * A streamed HTTP response for SSE endpoints. [chunks] yields text chunks
 * at arbitrary split points (possibly mid-line — the SSE parser handles
 * that); the iterator ends when the stream closes. Callers own the
 * response and must [close] it when done or on cancellation.
 */
class StreamedHttpResponse(
    val status: Int,
    val chunks: Iterator<String>,
    private val onClose: () -> Unit = {},
) : AutoCloseable {
    /** Drain the remaining chunks into one string (used for error bodies). */
    fun drain(): String {
        val sb = StringBuilder()
        while (chunks.hasNext()) sb.append(chunks.next())
        return sb.toString()
    }

    /** Release the underlying connection; safe to call more than once. */
    override fun close() = onClose()
}

/**
 * Pluggable HTTP layer so the client is fully unit-testable offline.
 * Implementations must not throw on non-2xx statuses — status mapping is
 * the client's job. Both methods are blocking; the client dispatches them
 * on `Dispatchers.IO`.
 */
interface HttpTransport {
    fun send(request: HttpRequest): HttpResponse

    /** Open [request] and expose the response body incrementally. */
    fun stream(request: HttpRequest): StreamedHttpResponse
}

/**
 * Default transport on `java.net.HttpURLConnection` — dependency-free and
 * available on every Android API level. Swap in an OkHttp-backed
 * [HttpTransport] if your app already ships OkHttp.
 */
class HttpURLConnectionTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 300_000,
) : HttpTransport {

    private fun open(request: HttpRequest): HttpURLConnection {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        conn.requestMethod = request.method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = true
        for ((k, v) in request.headers) conn.setRequestProperty(k, v)
        if (request.body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(request.body) }
        }
        return conn
    }

    private fun bodyStream(conn: HttpURLConnection): InputStream =
        (if (conn.responseCode >= 400) conn.errorStream else conn.inputStream)
            ?: java.io.ByteArrayInputStream(ByteArray(0))

    override fun send(request: HttpRequest): HttpResponse {
        val conn = open(request)
        try {
            val status = conn.responseCode
            val body = bodyStream(conn).use { it.readBytes() }
            val headers = conn.headerFields
                .filterKeys { it != null }
                .mapKeys { it.key!!.lowercase() }
                .mapValues { it.value.joinToString(", ") }
            return HttpResponse(status, headers, body)
        } finally {
            conn.disconnect()
        }
    }

    override fun stream(request: HttpRequest): StreamedHttpResponse {
        val conn = open(request)
        val status = conn.responseCode
        // A stateful decoder: multi-byte UTF-8 characters split across
        // socket reads must not be corrupted mid-codepoint.
        val reader = java.io.InputStreamReader(bodyStream(conn), Charsets.UTF_8)
        val closedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        // Deliberately does NOT call reader.close(): that would try to drain
        // the stream to EOF (HttpURLConnection keep-alive behavior) and can
        // also block on the decoder lock held by an in-progress read. It
        // only disconnects the socket — non-blocking, safe from any thread —
        // and the reading thread releases the reader itself once its read
        // returns.
        val close = {
            if (closedFlag.compareAndSet(false, true)) {
                conn.disconnect()
            }
        }
        val iterator = object : Iterator<String> {
            private val buf = CharArray(8 * 1024)
            private var next: String? = null

            private fun releaseReader() {
                try {
                    reader.close()
                } catch (_: Exception) {
                }
            }

            private fun advance() {
                if (closedFlag.get() || next != null) return
                val n = try {
                    reader.read(buf)
                } catch (e: Exception) {
                    // A close() from another thread (collector cancellation)
                    // makes the blocked read throw — that is intentional EOF.
                    // A thread interrupt (runInterruptible cancellation) must
                    // propagate as-is so the coroutine machinery converts it
                    // to cancellation. Everything else is a genuine transport
                    // failure and must reach the caller, never be mistaken
                    // for a clean end of stream.
                    if (closedFlag.get()) {
                        releaseReader()
                        return
                    }
                    close()
                    releaseReader()
                    if (e is InterruptedException || e is java.io.InterruptedIOException) {
                        throw e
                    }
                    throw KohalaMobileException(
                        status = 0,
                        message = "SSE stream read failed: ${e.message ?: e::class.java.simpleName}",
                    )
                }
                if (n <= 0) {
                    close()
                    releaseReader()
                } else {
                    next = String(buf, 0, n)
                }
            }

            override fun hasNext(): Boolean {
                advance()
                return next != null
            }

            override fun next(): String {
                advance()
                val out = next ?: throw NoSuchElementException()
                next = null
                return out
            }
        }
        return StreamedHttpResponse(status, iterator, close)
    }
}
