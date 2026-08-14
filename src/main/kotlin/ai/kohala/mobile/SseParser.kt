package ai.kohala.mobile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** One parsed Server-Sent Event. */
data class SseEvent(
    /** The `event:` field (null for unnamed/default events). */
    val event: String? = null,
    /** The concatenated `data:` lines, joined with "\n" per the SSE spec. */
    val data: String = "",
    /** The `id:` field, when present (used for stream resume). */
    val id: String? = null,
) {
    /** The [data] payload decoded as a JSON object, when possible. */
    val json: JsonObject?
        get() = try {
            Json.parseToJsonElement(data).jsonObject
        } catch (_: Exception) {
            null
        }
}

/**
 * Incremental parser for `text/event-stream` bodies.
 *
 * Standalone and fully unit-testable: feed it chunks (arbitrary split
 * points, including mid-line) and it emits complete events. Handles
 * `\n`, `\r\n`, multi-line `data:`, comment lines (`:`), and the optional
 * space after the field colon.
 */
class SseParser {
    private val buffer = StringBuilder()
    private var currentEvent: String? = null
    private val currentData = mutableListOf<String>()
    private var currentId: String? = null

    /** Feed a chunk of the stream; returns any events completed by it. */
    fun feed(chunk: String): List<SseEvent> {
        buffer.append(chunk)
        val events = mutableListOf<SseEvent>()
        // Process complete lines only; keep the trailing partial line.
        while (true) {
            val nl = buffer.indexOf("\n")
            if (nl < 0) break
            var line = buffer.substring(0, nl)
            buffer.delete(0, nl + 1)
            if (line.endsWith("\r")) line = line.dropLast(1)
            process(line)?.let { events.add(it) }
        }
        return events
    }

    /** Flush any final event that was not terminated by a blank line. */
    fun finish(): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        if (buffer.isNotEmpty()) {
            var line = buffer.toString()
            buffer.setLength(0)
            if (line.endsWith("\r")) line = line.dropLast(1)
            process(line)?.let { events.add(it) }
        }
        flushPending()?.let { events.add(it) }
        return events
    }

    private fun process(line: String): SseEvent? {
        if (line.isEmpty()) return flushPending()
        if (line.startsWith(":")) return null // comment / keep-alive
        val colon = line.indexOf(':')
        val field: String
        var value: String
        if (colon >= 0) {
            field = line.substring(0, colon)
            value = line.substring(colon + 1)
            if (value.startsWith(" ")) value = value.substring(1)
        } else {
            field = line
            value = ""
        }
        when (field) {
            "event" -> currentEvent = value
            "data" -> currentData.add(value)
            "id" -> currentId = value
            else -> {} // ignore unknown fields per spec
        }
        return null
    }

    private fun flushPending(): SseEvent? {
        if (currentEvent == null && currentData.isEmpty() && currentId == null) return null
        val event = SseEvent(
            event = currentEvent,
            data = currentData.joinToString("\n"),
            id = currentId,
        )
        currentEvent = null
        currentData.clear()
        currentId = null
        return event
    }

    companion object {
        /** Parse an entire buffered SSE body in one call. */
        fun parse(body: String): List<SseEvent> {
            val parser = SseParser()
            return parser.feed(body) + parser.finish()
        }
    }
}
