package ai.kohala.mobile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

object ClientTests {
    val tests: List<Pair<String, () -> Unit>> = listOf(
        "conversationsParsesList" to ::conversationsParsesList,
        "conversationEnvelopeMergesMessages" to ::conversationEnvelopeMergesMessages,
        "rootAttachmentsUnavailablePropagates" to ::rootAttachmentsUnavailablePropagates,
        "createConversationUnwraps" to ::createConversationUnwraps,
        "sendMessageStreamsEvents" to ::sendMessageStreamsEvents,
        "sendMessageIncludesAttachmentIds" to ::sendMessageIncludesAttachmentIds,
        "sendMessageBadIdsError" to ::sendMessageBadIdsError,
        "resumeStreams" to ::resumeStreams,
        "streamClosedOnCompletion" to ::streamClosedOnCompletion,
        "streamClosedOnEarlyCancellation" to ::streamClosedOnEarlyCancellation,
        "streamClosedOnErrorStatus" to ::streamClosedOnErrorStatus,
        "streamMidReadFailurePropagates" to ::streamMidReadFailurePropagates,
        "streamCancellationUnblocksPendingRead" to ::streamCancellationUnblocksPendingRead,
        "streamEventTyping" to ::streamEventTyping,
        "uploadAttachmentMultipart" to ::uploadAttachmentMultipart,
        "multipartSanitizesFilenameAndMime" to ::multipartSanitizesFilenameAndMime,
        "upload413And429" to ::upload413And429,
        "renderUrlsCarryToken" to ::renderUrlsCarryToken,
        "attachmentDownloadUrl" to ::attachmentDownloadUrl,
        "decideApprovalBody" to ::decideApprovalBody,
        "canvasAndReportPaths" to ::canvasAndReportPaths,
        "slugEncoding" to ::slugEncoding,
        "creditBalanceParses" to ::creditBalanceParses,
    )

    private fun creditBalanceParses() = runBlocking {
        val t = MockTransport()
        t.stub(
            200,
            """{"scope":"personal","credits":42.5,"monthlyAllocationCredits":100,"tokensPerCredit":1000}""",
        )
        val balance = makeClient(t).creditBalance()
        assertEquals("personal", balance.scope, "scope")
        assertEquals(42.5, balance.credits, "credits")
        assertEquals(100.0, balance.monthlyAllocationCredits, "monthlyAllocationCredits")
        assertEquals(1000.0, balance.tokensPerCredit, "tokensPerCredit")
        assertEquals("/api/mobile/credit-balance", t.lastRequest!!.path(), "path")
        assertEquals("GET", t.lastRequest!!.method, "method")
    }

    private fun conversationsParsesList() = runBlocking {
        val t = MockTransport()
        t.stub(200, """[{"id":1,"title":"A"},{"id":2,"title":"B"}]""")
        val convs = makeClient(t).conversations()
        assertEquals(2, convs.size, "count")
        assertEquals("A", convs[0].title, "title")
        // Also accept the wrapped shape.
        t.stub(200, """{"conversations":[{"id":3}]}""")
        assertEquals(3, makeClient(t).conversations()[0].id, "wrapped id")
    }

    private fun conversationEnvelopeMergesMessages() = runBlocking {
        val t = MockTransport()
        // Real server envelope: messages live BESIDE the conversation.
        t.stub(
            200,
            """{"conversation":{"id":5,"title":"Chat"},"messages":[
                {"id":10,"role":"user","content":"hi","attachments":[{"id":"att_1","filename":"a.pdf","mimeType":"application/pdf","size":123}]},
                {"id":11,"role":"assistant","content":"hello"}
            ]}""",
        )
        val conv = makeClient(t).conversation(5)
        assertEquals(5, conv.id, "id")
        assertEquals(2, conv.messages.size, "messages merged from envelope")
        assertEquals("att_1", conv.messages[0].attachments[0].id, "chip id")
        assertEquals(123, conv.messages[0].attachments[0].size, "chip size")
        assertFalse(conv.messages[0].attachmentsUnavailable, "not unavailable")
    }

    private fun rootAttachmentsUnavailablePropagates() = runBlocking {
        val t = MockTransport()
        t.stub(
            200,
            """{"conversation":{"id":5},"messages":[{"id":1},{"id":2}],"attachmentsUnavailable":true}""",
        )
        val conv = makeClient(t).conversation(5)
        assertTrue(conv.messages.all { it.attachmentsUnavailable }, "root flag on every message")
    }

    private fun createConversationUnwraps() = runBlocking {
        val t = MockTransport()
        t.stub(201, """{"conversation":{"id":8,"title":"New"}}""")
        val conv = makeClient(t).createConversation(title = "New")
        assertEquals(8, conv.id, "id")
        assertTrue(
            t.lastRequest!!.body!!.toString(Charsets.UTF_8).contains("\"title\":\"New\""),
            "title in body",
        )
    }

    private fun sendMessageStreamsEvents() = runBlocking {
        val t = MockTransport()
        // Chunks split mid-line to exercise incremental parsing.
        t.stubStream(
            200,
            listOf(
                "event: ready\ndata: {\"conversationId\":5,\"resu",
                "med\":false}\n\nevent: text\ndata: {\"text\":\"Hel",
                "lo\"}\n\nevent: done\ndata: {}\n\n",
            ),
        )
        val events = makeClient(t).sendMessage(5, "hi").toList()
        assertEquals(
            listOf<LaniStreamEvent>(
                LaniStreamEvent.Ready(5, false),
                LaniStreamEvent.Text("Hello"),
                LaniStreamEvent.Done,
            ),
            events,
            "events",
        )
        val req = t.lastRequest!!
        assertEquals("/api/lani-meta/conversations/5/messages", req.path(), "path")
        assertEquals("text/event-stream", req.headers["Accept"], "accept")
    }

    private fun sendMessageIncludesAttachmentIds() = runBlocking {
        val t = MockTransport()
        t.stubStream(200, listOf("event: done\ndata: {}\n\n"))
        makeClient(t).sendMessage(5, "", attachmentIds = listOf("att_1", "att_2")).toList()
        val body = t.lastRequest!!.body!!.toString(Charsets.UTF_8)
        assertTrue(body.contains("\"attachmentIds\":[\"att_1\",\"att_2\"]"), "ids in body")
        assertTrue(body.contains("\"content\":\"\""), "empty content allowed")
    }

    private fun sendMessageBadIdsError() {
        val t = MockTransport()
        t.stubStream(
            400,
            listOf("""{"error":"Some attachments are invalid","badIds":["att_x"]}"""),
        )
        val e = assertThrows<KohalaMobileException> {
            runBlocking { makeClient(t).sendMessage(5, "hi", listOf("att_x")).toList() }
        }
        assertEquals(400, e.status, "status")
        assertEquals(listOf("att_x"), e.badIds, "badIds")
    }

    private fun resumeStreams() = runBlocking {
        val t = MockTransport()
        t.stubStream(
            200,
            listOf("event: ready\ndata: {\"conversationId\":5,\"resumed\":true}\n\nevent: done\ndata: {}\n\n"),
        )
        val events = makeClient(t).resume(5).toList()
        assertEquals(LaniStreamEvent.Ready(5, true), events[0], "resumed ready")
        assertEquals("/api/lani-meta/conversations/5/resume", t.lastRequest!!.path(), "path")
    }

    private fun streamClosedOnCompletion() = runBlocking {
        val t = MockTransport()
        t.stubStream(200, listOf("event: done\ndata: {}\n\n"))
        makeClient(t).sendMessage(1, "hi").toList()
        assertEquals(1, t.streamsClosed, "closed after full collection")
    }

    private fun streamClosedOnEarlyCancellation() = runBlocking {
        val t = MockTransport()
        t.stubStream(
            200,
            listOf(
                "event: ready\ndata: {\"conversationId\":1,\"resumed\":false}\n\n",
                "event: text\ndata: {\"text\":\"a\"}\n\n",
                "event: done\ndata: {}\n\n",
            ),
        )
        // take(1) cancels the flow after the first event — the connection
        // must still be released.
        val first = makeClient(t).sendMessage(1, "hi").first()
        assertEquals(LaniStreamEvent.Ready(1, false), first, "first event")
        assertEquals(1, t.streamsClosed, "closed after early cancellation")
    }

    private fun streamClosedOnErrorStatus() {
        val t = MockTransport()
        t.stubStream(401, listOf("""{"error":"Invalid or revoked mobile token"}"""))
        assertThrows<KohalaMobileException> {
            runBlocking { makeClient(t).sendMessage(1, "hi").toList() }
        }
        assertEquals(1, t.streamsClosed, "closed after error status")
    }

    private fun streamMidReadFailurePropagates() = runBlocking {
        val t = MockTransport()
        t.stubStreamError(
            200,
            listOf("event: text\ndata: {\"text\":\"partial\"}\n\n"),
            KohalaMobileException(status = 0, message = "SSE stream read failed: Connection reset"),
        )
        val seen = mutableListOf<LaniStreamEvent>()
        val e = assertThrows<KohalaMobileException>("mid-read failure reaches the collector") {
            runBlocking { makeClient(t).sendMessage(1, "hi").collect { seen.add(it) } }
        }
        assertTrue(e.message.contains("read failed"), "failure message")
        assertEquals(listOf<LaniStreamEvent>(LaniStreamEvent.Text("partial")), seen, "partial events delivered before failure")
        assertEquals(1, t.streamsClosed, "closed after read failure")
    }

    private fun streamCancellationUnblocksPendingRead() = runBlocking {
        val t = MockTransport()
        t.stubStreamBlocking(
            200,
            listOf("event: ready\ndata: {\"conversationId\":1,\"resumed\":false}\n\n"),
        )
        val gotReady = CompletableDeferred<Unit>()
        val job = launch {
            makeClient(t).sendMessage(1, "hi").collect {
                if (it is LaniStreamEvent.Ready) gotReady.complete(Unit)
            }
        }
        gotReady.await()
        // The transport is now blocked awaiting the next chunk. Cancellation
        // must close the response promptly (unblocking the read), not wait
        // out a read timeout.
        val elapsed = kotlin.system.measureTimeMillis {
            job.cancel()
            job.join()
        }
        assertTrue(elapsed < 5_000, "cancellation unblocked promptly (${elapsed}ms)")
        assertEquals(1, t.streamsClosed, "closed on cancellation")
    }

    private fun streamEventTyping() {
        val events = KohalaMobileClient.parseStream(
            "event: tool_call_start\ndata: {\"name\":\"koan.update\"}\n\n" +
                "event: tool_call_result\ndata: {\"name\":\"koan.update\"}\n\n" +
                "event: error\ndata: {\"errorMessage\":\"boom\"}\n\n" +
                "event: mystery\ndata: xyz\n\n",
        )
        assertEquals(LaniStreamEvent.ToolCallStart("koan.update"), events[0], "start")
        assertEquals(LaniStreamEvent.ToolCallResult("koan.update"), events[1], "result")
        assertEquals(LaniStreamEvent.Error("boom"), events[2], "error")
        assertEquals(LaniStreamEvent.Other("mystery", "xyz"), events[3], "other")
    }

    private fun uploadAttachmentMultipart() = runBlocking {
        val t = MockTransport()
        t.stub(
            201,
            """{"attachment":{"id":"att_9","filename":"r.pdf","mimeType":"application/pdf","size":4,"createdAt":"2026-08-09T00:00:00Z"}}""",
        )
        val att = makeClient(t).uploadAttachment("data".toByteArray(), "r.pdf", "application/pdf")
        assertEquals("att_9", att.id, "id")
        assertEquals("r.pdf", att.filename, "filename")
        val req = t.lastRequest!!
        assertTrue(
            req.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="),
            "content type",
        )
        val body = req.body!!.toString(Charsets.UTF_8)
        assertTrue(body.contains("name=\"file\""), "single file field")
        assertTrue(body.contains("filename=\"r.pdf\""), "filename header")
        assertTrue(body.contains("Content-Type: application/pdf"), "part mime")
        assertTrue(body.contains("data"), "payload present")
    }

    private fun multipartSanitizesFilenameAndMime() {
        val mp = MultipartBody(
            filename = "evil\r\nContent-Disposition: form-data; name=\"x\".pdf",
            mimeType = "application/pdf\r\nX-Injected: 1",
            fileData = ByteArray(0),
        )
        val body = mp.data.toString(Charsets.UTF_8)
        assertFalse(body.contains("\r\nX-Injected"), "no injected header line from mime")
        assertTrue(body.contains("Content-Type: application/pdfX-Injected: 1\r\n\r\n"), "mime collapsed to one header line")
        assertFalse(body.contains("filename=\"evil\r\n"), "filename CRLF stripped")
        assertFalse(mp.data.toString(Charsets.UTF_8).contains("name=\"x\""), "quotes replaced")
    }

    private fun upload413And429() {
        val t = MockTransport()
        t.stub(413, """{"error":"File too large (max 20 MB)"}""")
        val big = assertThrows<KohalaMobileException> {
            runBlocking { makeClient(t).uploadAttachment(ByteArray(1), "a.pdf", "application/pdf") }
        }
        assertEquals(413, big.status, "413")
        t.stub(429, """{"error":"Upload limit reached"}""")
        val rate = assertThrows<KohalaMobileException> {
            runBlocking { makeClient(t).uploadAttachment(ByteArray(1), "a.pdf", "application/pdf") }
        }
        assertTrue(rate.isRateLimited, "429")
    }

    private fun renderUrlsCarryToken() {
        val client = makeClient(MockTransport(), token = "mk_t/1+x")
        val url = client.koanRenderUrl("my-koan")
        assertEquals(
            "https://kohala.ai/api/koans/my-koan/render?mobile_token=mk_t%2F1%2Bx",
            url,
            "koan render url (token url-encoded)",
        )
        assertEquals(
            "https://kohala.ai/api/reports/weekly/render?mobile_token=mk_t%2F1%2Bx",
            client.reportRenderUrl("weekly"),
            "report render url",
        )
    }

    private fun attachmentDownloadUrl() {
        val client = makeClient(MockTransport())
        assertEquals(
            "https://kohala.ai/api/lani-meta/attachments/att_9/download",
            client.attachmentDownloadUrl("att_9"),
            "download url has no query token",
        )
    }

    private fun decideApprovalBody() = runBlocking {
        val t = MockTransport()
        t.stub(200, """{"ok":true}""")
        makeClient(t).decideApproval(12, approve = true)
        assertEquals("/api/canvas/approvals/12", t.lastRequest!!.path(), "path")
        assertTrue(
            t.lastRequest!!.body!!.toString(Charsets.UTF_8).contains("\"decision\":\"approved\""),
            "approved body",
        )
        t.stub(200, """{"ok":true}""")
        makeClient(t).decideApproval(12, approve = false)
        assertTrue(
            t.lastRequest!!.body!!.toString(Charsets.UTF_8).contains("\"decision\":\"rejected\""),
            "rejected body",
        )
        // Non-pending approval → 409 surfaces as typed exception.
        t.stub(409, """{"error":"Approval is not pending"}""")
        val e = assertThrows<KohalaMobileException> {
            runBlocking { makeClient(t).decideApproval(12, approve = true) }
        }
        assertEquals(409, e.status, "409")
    }

    private fun canvasAndReportPaths() = runBlocking {
        val t = MockTransport()
        val client = makeClient(t)
        val calls: List<Pair<suspend () -> Unit, String>> = listOf(
            Pair({ client.canvasMessages(); Unit }, "/api/canvas/messages"),
            Pair({ client.markCanvasMessageRead(3) }, "/api/canvas/messages/3/read"),
            Pair({ client.dismissCanvasMessage(3) }, "/api/canvas/messages/3/dismiss"),
            Pair({ client.dismissAllCanvasMessages() }, "/api/canvas/messages/dismiss-all"),
            Pair({ client.canvasApprovals(); Unit }, "/api/canvas/approvals"),
            Pair({ client.canvasActivity(); Unit }, "/api/canvas/activity"),
            Pair({ client.canvasWorkflowActivity(); Unit }, "/api/canvas/workflow-activity"),
            Pair({ client.canvasDomains(); Unit }, "/api/canvas/domains"),
            Pair({ client.domainKoans("ops"); Unit }, "/api/canvas/domains/ops/koans"),
            Pair({ client.domainReports("ops"); Unit }, "/api/canvas/domains/ops/reports"),
            Pair({ client.domainAgents("ops"); Unit }, "/api/canvas/domains/ops/agents"),
            Pair({ client.myReports(); Unit }, "/api/reports/my"),
            Pair({ client.report("weekly"); Unit }, "/api/reports/weekly"),
            Pair({ client.koan("my-koan"); Unit }, "/api/koans/my-koan"),
            Pair({ client.user(); Unit }, "/api/user"),
            Pair({ client.laniFeature(); Unit }, "/api/lani-meta/feature"),
        )
        for ((call, expected) in calls) {
            t.stub(200, "{}")
            call()
            assertEquals(expected, t.lastRequest!!.path(), "path $expected")
        }
    }

    private fun slugEncoding() = runBlocking {
        val t = MockTransport()
        t.stub(200, "{}")
        makeClient(t).koan("a b/c")
        assertEquals("/api/koans/a%20b%2Fc", t.lastRequest!!.path(), "encoded slug")
    }
}
