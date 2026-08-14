package ai.kohala.mobile

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Integration tests against the *real* [HttpURLConnectionTransport] using a
 * local in-process HTTP server — no external network access.
 */
object TransportIntegrationTests {
    val tests: List<Pair<String, () -> Unit>> = listOf(
        "realTransportStreamsSse" to ::realTransportStreamsSse,
        "realTransportCancellationReleasesBlockedRead" to ::realTransportCancellationReleasesBlockedRead,
        "realTransportMultibyteSplitAcrossChunks" to ::realTransportMultibyteSplitAcrossChunks,
    )

    private fun <T> withServer(
        handler: (com.sun.net.httpserver.HttpExchange, CountDownLatch) -> Unit,
        block: (baseUrl: String, done: CountDownLatch) -> T,
    ): T {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // Released by tests (or handler completion) to let a stalling
        // handler finish; also used to detect the client hanging up.
        val done = CountDownLatch(1)
        server.createContext("/") { exchange ->
            try {
                handler(exchange, done)
            } catch (_: Exception) {
            } finally {
                try {
                    exchange.close()
                } catch (_: Exception) {
                }
            }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        try {
            return block("http://127.0.0.1:${server.address.port}", done)
        } finally {
            done.countDown()
            server.stop(0)
        }
    }

    private fun sseHeaders(exchange: com.sun.net.httpserver.HttpExchange) {
        exchange.responseHeaders.set("Content-Type", "text/event-stream")
        exchange.sendResponseHeaders(200, 0)
    }

    private fun realTransportStreamsSse() = runBlocking {
        withServer({ exchange, _ ->
            sseHeaders(exchange)
            exchange.responseBody.use { os ->
                os.write("event: ready\ndata: {\"conversationId\":1,\"resumed\":false}\n\n".toByteArray())
                os.flush()
                os.write("event: text\ndata: {\"text\":\"hi\"}\n\nevent: done\ndata: {}\n\n".toByteArray())
                os.flush()
            }
        }) { baseUrl, _ ->
            val client = KohalaMobileClient(baseUrl, "mk_test")
            val events = runBlocking { client.sendMessage(1, "hello").toList() }
            assertEquals(
                listOf<LaniStreamEvent>(
                    LaniStreamEvent.Ready(1, false),
                    LaniStreamEvent.Text("hi"),
                    LaniStreamEvent.Done,
                ),
                events,
                "events over real transport",
            )
        }
    }

    private fun realTransportCancellationReleasesBlockedRead() = runBlocking {
        withServer({ exchange, done ->
            sseHeaders(exchange)
            val os = exchange.responseBody
            os.write("event: ready\ndata: {\"conversationId\":1,\"resumed\":false}\n\n".toByteArray())
            os.flush()
            // Stall: no more bytes until the test finishes. The client is
            // now blocked in a real socket read.
            done.await(30, TimeUnit.SECONDS)
        }) { baseUrl, _ ->
            runBlocking {
                val client = KohalaMobileClient(baseUrl, "mk_test")
                val gotReady = CompletableDeferred<Unit>()
                val job = launch {
                    client.sendMessage(1, "hello").collect {
                        if (it is LaniStreamEvent.Ready) gotReady.complete(Unit)
                    }
                }
                gotReady.await()
                val elapsed = kotlin.system.measureTimeMillis {
                    job.cancel()
                    job.join()
                }
                assertTrue(
                    elapsed < 5_000,
                    "cancellation released the blocked socket read promptly (${elapsed}ms)",
                )
            }
        }
    }

    private fun realTransportMultibyteSplitAcrossChunks() = runBlocking {
        withServer({ exchange, _ ->
            sseHeaders(exchange)
            exchange.responseBody.use { os ->
                // Split a multi-byte UTF-8 character (é = 0xC3 0xA9) across
                // two flushes to exercise the stateful decoder.
                val full = "event: text\ndata: {\"text\":\"café latte\"}\n\nevent: done\ndata: {}\n\n"
                    .toByteArray(Charsets.UTF_8)
                val splitAt = full.indexOfFirst { it == 0xC3.toByte() } + 1
                os.write(full, 0, splitAt)
                os.flush()
                Thread.sleep(50)
                os.write(full, splitAt, full.size - splitAt)
                os.flush()
            }
        }) { baseUrl, _ ->
            val client = KohalaMobileClient(baseUrl, "mk_test")
            val events = runBlocking { client.sendMessage(1, "hello").toList() }
            assertEquals(LaniStreamEvent.Text("café latte"), events[0], "multibyte char survives chunk split")
        }
    }
}
