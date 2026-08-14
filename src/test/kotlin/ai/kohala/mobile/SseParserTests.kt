package ai.kohala.mobile

object SseParserTests {
    val tests: List<Pair<String, () -> Unit>> = listOf(
        "singleEvent" to ::singleEvent,
        "chunkSplitMidLine" to ::chunkSplitMidLine,
        "crlfLines" to ::crlfLines,
        "multiLineData" to ::multiLineData,
        "commentsIgnored" to ::commentsIgnored,
        "finishFlushesUnterminated" to ::finishFlushesUnterminated,
        "spaceAfterColonOptional" to ::spaceAfterColonOptional,
        "idField" to ::idField,
    )

    private fun singleEvent() {
        val events = SseParser.parse("event: text\ndata: {\"text\":\"hi\"}\n\n")
        assertEquals(1, events.size, "count")
        assertEquals("text", events[0].event, "event")
        assertEquals("""{"text":"hi"}""", events[0].data, "data")
    }

    private fun chunkSplitMidLine() {
        val parser = SseParser()
        val a = parser.feed("event: te")
        val b = parser.feed("xt\ndata: {\"te")
        val c = parser.feed("xt\":\"hi\"}\n\n")
        assertEquals(0, a.size + b.size, "no premature events")
        assertEquals(1, c.size, "one event after final chunk")
        assertEquals("text", c[0].event, "event")
    }

    private fun crlfLines() {
        val events = SseParser.parse("event: done\r\ndata: {}\r\n\r\n")
        assertEquals(1, events.size, "count")
        assertEquals("done", events[0].event, "event")
        assertEquals("{}", events[0].data, "data")
    }

    private fun multiLineData() {
        val events = SseParser.parse("data: line1\ndata: line2\n\n")
        assertEquals("line1\nline2", events[0].data, "joined data")
    }

    private fun commentsIgnored() {
        val events = SseParser.parse(": keep-alive\n\nevent: done\ndata: {}\n\n")
        assertEquals(1, events.size, "comment produces no event")
        assertEquals("done", events[0].event, "event")
    }

    private fun finishFlushesUnterminated() {
        val parser = SseParser()
        val fed = parser.feed("event: done\ndata: {}")
        assertEquals(0, fed.size, "nothing before finish")
        val flushed = parser.finish()
        assertEquals(1, flushed.size, "flush")
        assertEquals("done", flushed[0].event, "event")
        assertEquals("{}", flushed[0].data, "data")
    }

    private fun spaceAfterColonOptional() {
        val events = SseParser.parse("event:text\ndata:x\n\n")
        assertEquals("text", events[0].event, "event")
        assertEquals("x", events[0].data, "data")
    }

    private fun idField() {
        val events = SseParser.parse("id: 42\ndata: x\n\n")
        assertEquals("42", events[0].id, "id")
    }
}
