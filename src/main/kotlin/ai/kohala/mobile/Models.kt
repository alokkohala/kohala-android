package ai.kohala.mobile

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ── Lenient JsonElement accessors ──────────────────────────────────────
//
// Endpoints whose payload shape is server-defined and evolving (Canvas
// feeds, koan/report details) are surfaced as raw kotlinx.serialization
// JsonElement values, with these null-safe helpers mirroring the Swift
// SDK's JSONValue accessors.

/** Object member lookup; null for non-objects and missing keys. */
operator fun JsonElement?.get(key: String): JsonElement? =
    (this as? JsonObject)?.get(key)?.takeUnless { it is JsonNull }

val JsonElement?.stringValue: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

val JsonElement?.numberValue: Double?
    get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()

val JsonElement?.intValue: Int?
    get() = numberValue?.toInt()

val JsonElement?.boolValue: Boolean?
    get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull()

val JsonElement?.arrayValue: List<JsonElement>?
    get() = this as? JsonArray

// ── Auth ───────────────────────────────────────────────────────────────

data class MobileUser(
    /** Full raw payload for fields not modeled here. */
    val raw: JsonElement,
) {
    val id: Int? = raw["id"].intValue
    val email: String? = raw["email"].stringValue
    val name: String? = raw["name"].stringValue ?: raw["username"].stringValue
}

/** Result of `POST /api/mobile/login` (201). */
data class LoginResult(
    /**
     * The long-lived `mk_` token. Shown in full exactly once — store it in
     * the Android Keystore / EncryptedSharedPreferences.
     */
    val token: String,
    val tokenId: Int?,
    val user: MobileUser,
)

/** Result of the QR pairing exchange `POST /api/mobile/session` (201). */
data class PairingResult(
    /** An ordinary long-lived `mk_` token. */
    val sessionToken: String,
    val accountId: Int?,
    val businessName: String?,
)

// ── Lani chat ──────────────────────────────────────────────────────────

data class LaniAttachmentChip(
    val id: String,
    val filename: String?,
    val mimeType: String?,
    val size: Int?,
) {
    companion object {
        fun fromOrNull(raw: JsonElement): LaniAttachmentChip? {
            val id = raw["id"].stringValue ?: return null
            return LaniAttachmentChip(
                id = id,
                filename = raw["filename"].stringValue,
                mimeType = raw["mimeType"].stringValue,
                size = raw["size"].intValue,
            )
        }
    }
}

data class LaniMessage(
    val raw: JsonElement,
    /**
     * True when the message referenced attachments that have since been
     * garbage-collected or are otherwise unavailable.
     */
    val attachmentsUnavailable: Boolean = false,
) {
    val id: Int? = raw["id"].intValue
    val role: String? = raw["role"].stringValue
    val content: String? = raw["content"].stringValue

    /** Attachment chips for rendering (id, filename, mimeType, size). */
    val attachments: List<LaniAttachmentChip> =
        raw["attachments"].arrayValue?.mapNotNull { LaniAttachmentChip.fromOrNull(it) }
            ?: emptyList()

    internal constructor(raw: JsonElement, force: Boolean, marker: Unit) : this(
        raw = raw,
        attachmentsUnavailable = force || (raw["attachmentsUnavailable"].boolValue ?: false),
    )
}

data class LaniConversation(
    val raw: JsonElement,
    val messages: List<LaniMessage> = emptyList(),
) {
    val id: Int? = raw["id"].intValue
    val title: String? = raw["title"].stringValue

    companion object {
        fun from(raw: JsonElement): LaniConversation = LaniConversation(
            raw = raw,
            messages = raw["messages"].arrayValue?.map { LaniMessage(it, false, Unit) }
                ?: emptyList(),
        )

        /**
         * Builds from the `GET /conversations/:id` envelope
         * `{ conversation, messages, attachmentsUnavailable? }` — the
         * message history lives beside the conversation record, and a
         * root-level `attachmentsUnavailable` flag applies to all messages.
         */
        fun fromEnvelope(envelope: JsonElement): LaniConversation {
            val conv = envelope["conversation"] ?: envelope
            val rootUnavailable = envelope["attachmentsUnavailable"].boolValue ?: false
            val msgs = (envelope["messages"] ?: conv["messages"]).arrayValue
                ?.map { LaniMessage(it, rootUnavailable, Unit) }
            return LaniConversation(
                raw = conv,
                messages = msgs ?: conv["messages"].arrayValue?.map { LaniMessage(it, false, Unit) }
                    ?: emptyList(),
            )
        }
    }
}

/** Uploaded attachment from `POST /api/lani-meta/attachments` (201). */
data class LaniAttachment(
    val id: String,
    val filename: String?,
    val mimeType: String?,
    val size: Int?,
    val createdAt: String?,
    val raw: JsonElement,
) {
    companion object {
        fun fromOrNull(raw: JsonElement): LaniAttachment? {
            val id = raw["id"].stringValue ?: return null
            return LaniAttachment(
                id = id,
                filename = raw["filename"].stringValue,
                mimeType = raw["mimeType"].stringValue,
                size = raw["size"].intValue,
                createdAt = raw["createdAt"].stringValue,
                raw = raw,
            )
        }
    }
}

// ── Streaming ──────────────────────────────────────────────────────────

/** Typed view over the Lani/Kai SSE stream events. */
sealed class LaniStreamEvent {
    /**
     * Stream is open; carries the conversation id and whether this is a
     * resumed run.
     */
    data class Ready(val conversationId: Int?, val resumed: Boolean) : LaniStreamEvent()

    /** Assistant text chunk. */
    data class Text(val text: String) : LaniStreamEvent()

    /** A tool call started (name when available). */
    data class ToolCallStart(val name: String?) : LaniStreamEvent()

    /** A tool call finished. */
    data class ToolCallResult(val name: String?) : LaniStreamEvent()

    /** Server-side error; the stream ends after this. */
    data class Error(val message: String) : LaniStreamEvent()

    /** Turn finished; the stream ends after this. */
    object Done : LaniStreamEvent() {
        override fun toString() = "Done"
    }

    /** Any event type this SDK version does not model. */
    data class Other(val event: String, val data: String) : LaniStreamEvent()

    companion object {
        fun from(sse: SseEvent): LaniStreamEvent {
            val json: JsonElement? = sse.json
            return when (sse.event) {
                "ready" -> Ready(
                    conversationId = json["conversationId"].intValue,
                    resumed = json["resumed"].boolValue ?: false,
                )
                "text" -> Text(
                    json["text"].stringValue
                        ?: json["content"].stringValue
                        ?: json["delta"].stringValue
                        ?: sse.data,
                )
                "tool_call_start" -> ToolCallStart(json["name"].stringValue)
                "tool_call_result" -> ToolCallResult(json["name"].stringValue)
                "error" -> Error(
                    json["errorMessage"].stringValue
                        ?: json["message"].stringValue
                        ?: sse.data,
                )
                "done" -> Done
                else -> Other(sse.event ?: "", sse.data)
            }
        }
    }
}

// ── Balance ────────────────────────────────────────────────────────────

data class TokenBalance(val raw: JsonElement) {
    val balance: Double? =
        raw["balance"].numberValue
            ?: raw["tokens"].numberValue
            ?: raw["tokenBalance"].numberValue
}

/**
 * Result of `GET /api/mobile/credit-balance` — the caller's balance in
 * user-facing **credits** (1 credit = [tokensPerCredit] raw tokens).
 */
data class CreditBalance(
    /** Full raw payload for fields not modeled here. */
    val raw: JsonElement,
) {
    /** `"team"` when the caller bills to a team wallet, else `"personal"`. */
    val scope: String? = raw["scope"].stringValue

    /** Current balance in credits. */
    val credits: Double? = raw["credits"].numberValue

    /** Monthly allocation in credits (0 when the plan has none). */
    val monthlyAllocationCredits: Double? = raw["monthlyAllocationCredits"].numberValue

    /** Raw tokens per credit (conversion factor used by the server). */
    val tokensPerCredit: Double? = raw["tokensPerCredit"].numberValue
}
