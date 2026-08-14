package ai.kohala.mobile

/**
 * Minimal offline test support — no JUnit dependency so the suite runs
 * with nothing but kotlinc + the two runtime jars (see scripts/test.sh).
 */

class AssertionFailure(message: String) : Exception(message)

fun assertEquals(expected: Any?, actual: Any?, label: String = "") {
    if (expected != actual) {
        throw AssertionFailure("${label.ifEmpty { "assertEquals" }}: expected <$expected> but was <$actual>")
    }
}

fun assertTrue(condition: Boolean, label: String = "assertTrue") {
    if (!condition) throw AssertionFailure("$label: expected true")
}

fun assertFalse(condition: Boolean, label: String = "assertFalse") {
    if (condition) throw AssertionFailure("$label: expected false")
}

fun assertNull(value: Any?, label: String = "assertNull") {
    if (value != null) throw AssertionFailure("$label: expected null but was <$value>")
}

inline fun <reified T : Throwable> assertThrows(label: String = "assertThrows", block: () -> Unit): T {
    try {
        block()
    } catch (t: Throwable) {
        if (t is T) return t
        throw AssertionFailure("$label: expected ${T::class.simpleName} but got ${t::class.simpleName}: ${t.message}")
    }
    throw AssertionFailure("$label: expected ${T::class.simpleName} but nothing was thrown")
}

/** Queued-response mock transport recording every request. */
class MockTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    /** How many streamed responses have been closed by the client. */
    var streamsClosed = 0
        private set
    private val responses = ArrayDeque<HttpResponse>()
    private val streams = ArrayDeque<Pair<Int, List<String>>>()

    val lastRequest: HttpRequest? get() = requests.lastOrNull()

    fun stub(status: Int, json: String) {
        responses.addLast(HttpResponse(status = status, body = json.toByteArray(Charsets.UTF_8)))
    }

    /** Queue a streamed SSE response delivered in the given chunks. */
    fun stubStream(status: Int, chunks: List<String>) {
        streams.addLast(status to chunks)
    }

    /**
     * Queue a stream that yields [chunks] and then throws [error] from the
     * next read — simulating a mid-stream network failure.
     */
    fun stubStreamError(status: Int, chunks: List<String>, error: Throwable) {
        errorStreams.addLast(Triple(status, chunks, error))
    }

    /**
     * Queue a stream that yields [chunks] and then blocks (as a real
     * socket read would) until the response is closed, after which it ends
     * cleanly — for testing cancellation while awaiting the next chunk.
     */
    fun stubStreamBlocking(status: Int, chunks: List<String>) {
        blockingStreams.addLast(status to chunks)
    }

    private val errorStreams = ArrayDeque<Triple<Int, List<String>, Throwable>>()
    private val blockingStreams = ArrayDeque<Pair<Int, List<String>>>()

    override fun send(request: HttpRequest): HttpResponse {
        requests.add(request)
        check(responses.isNotEmpty()) { "MockTransport: no stubbed response for ${request.method} ${request.url}" }
        return responses.removeFirst()
    }

    override fun stream(request: HttpRequest): StreamedHttpResponse {
        requests.add(request)
        if (errorStreams.isNotEmpty()) {
            val (status, chunks, error) = errorStreams.removeFirst()
            val closed = java.util.concurrent.atomic.AtomicBoolean(false)
            val base = chunks.iterator()
            val iterator = object : Iterator<String> {
                override fun hasNext(): Boolean {
                    if (base.hasNext()) return true
                    if (closed.get()) return false
                    throw error
                }
                override fun next(): String = base.next()
            }
            return StreamedHttpResponse(status, iterator, onClose = {
                if (closed.compareAndSet(false, true)) streamsClosed++
            })
        }
        if (blockingStreams.isNotEmpty()) {
            val (status, chunks) = blockingStreams.removeFirst()
            val closed = java.util.concurrent.atomic.AtomicBoolean(false)
            val latch = java.util.concurrent.CountDownLatch(1)
            val base = chunks.iterator()
            val iterator = object : Iterator<String> {
                override fun hasNext(): Boolean {
                    if (base.hasNext()) return true
                    // Block like a real socket read until close() unblocks us.
                    latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    return false
                }
                override fun next(): String = base.next()
            }
            return StreamedHttpResponse(status, iterator, onClose = {
                if (closed.compareAndSet(false, true)) {
                    streamsClosed++
                    latch.countDown()
                }
            })
        }
        check(streams.isNotEmpty()) { "MockTransport: no stubbed stream for ${request.method} ${request.url}" }
        val (status, chunks) = streams.removeFirst()
        var closed = false
        return StreamedHttpResponse(status, chunks.iterator(), onClose = {
            if (!closed) {
                closed = true
                streamsClosed++
            }
        })
    }
}

fun makeClient(transport: MockTransport, token: String = "mk_test"): KohalaMobileClient =
    KohalaMobileClient("https://kohala.ai", token, transport)

fun HttpRequest.path(): String = url.removePrefix("https://kohala.ai")
