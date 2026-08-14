package ai.kohala.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLEncoder

/**
 * Client for the Kohala **Mobile API** (`mk_` bearer tokens).
 *
 * This is *not* a wrapper for the `pk_`-key `/api/v1` surface (use
 * `@kohala/sdk` or the `kohala` Python package for that). Mobile tokens are
 * available on Business and Kohala Enterprise accounts, are scoped to an
 * explicit route allowlist, and fail closed: revoking the token,
 * downgrading the plan, or deactivating the account cuts off access
 * immediately (`401`/`403`).
 *
 * All suspend functions dispatch their blocking I/O on `Dispatchers.IO`.
 * Method names mirror the Swift `KohalaMobileClient` one-for-one so the two
 * mobile SDKs stay in lockstep.
 *
 * ```kotlin
 * val login = KohalaMobileClient.login(
 *     baseUrl = "https://kohala.ai",
 *     email = "you@example.com", password = "…")
 * val client = KohalaMobileClient("https://kohala.ai", login.token)
 * val convs = client.conversations()
 * ```
 */
class KohalaMobileClient(
    baseUrl: String,
    val token: String,
    private val transport: HttpTransport = HttpURLConnectionTransport(),
) {
    val baseUrl: String = baseUrl.trimEnd('/')

    companion object {
        /** QR pairing codes are QR-encoded as `kohala-pair:v1:<token>`. */
        const val PAIRING_CODE_PREFIX = "kohala-pair:v1:"

        private val json = Json { ignoreUnknownKeys = true }

        // ── Auth (static; no token yet) ────────────────────────────────

        /**
         * `POST /api/mobile/login` — mints a long-lived `mk_` token
         * natively. Rate-limited (10 failed attempts / 15 min per
         * email + IP); unverified accounts receive `403`.
         */
        suspend fun login(
            baseUrl: String,
            email: String,
            password: String,
            deviceName: String? = null,
            transport: HttpTransport = HttpURLConnectionTransport(),
        ): LoginResult = withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("email", email)
                put("password", password)
                if (deviceName != null) put("deviceName", deviceName)
            }
            val response = transport.send(
                HttpRequest(
                    method = "POST",
                    url = "${baseUrl.trimEnd('/')}/api/mobile/login",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = payload.toString().toByteArray(Charsets.UTF_8),
                ),
            )
            if (response.status !in 200..299) {
                throw KohalaMobileException.from(response.status, response.body)
            }
            val body = decode(response.body)
            val token = body["token"].stringValue
                ?: throw KohalaMobileException(
                    status = response.status,
                    message = "Login response missing token",
                )
            LoginResult(
                token = token,
                tokenId = body["tokenId"].intValue,
                user = MobileUser(body["user"] ?: JsonObject(emptyMap())),
            )
        }

        /**
         * `POST /api/mobile/session` — exchanges a scanned QR pairing code
         * for an `mk_` token. Accepts either the full QR payload
         * (`kohala-pair:v1:<token>`) or the bare code. Unknown, expired, or
         * already-used codes all return the same `401`.
         */
        suspend fun exchangePairingCode(
            baseUrl: String,
            code: String,
            deviceName: String? = null,
            transport: HttpTransport = HttpURLConnectionTransport(),
        ): PairingResult = withContext(Dispatchers.IO) {
            val pairingToken = code.removePrefix(PAIRING_CODE_PREFIX)
            if (pairingToken.isEmpty()) {
                throw KohalaMobileException(status = 0, message = "Empty pairing code")
            }
            val payload = buildJsonObject {
                put("token", pairingToken)
                if (deviceName != null) put("deviceName", deviceName)
            }
            val response = transport.send(
                HttpRequest(
                    method = "POST",
                    url = "${baseUrl.trimEnd('/')}/api/mobile/session",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = payload.toString().toByteArray(Charsets.UTF_8),
                ),
            )
            if (response.status !in 200..299) {
                throw KohalaMobileException.from(response.status, response.body)
            }
            val body = decode(response.body)
            val sessionToken = body["sessionToken"].stringValue
                ?: throw KohalaMobileException(
                    status = response.status,
                    message = "Pairing response missing sessionToken",
                )
            val account = body["account"]
            PairingResult(
                sessionToken = sessionToken,
                accountId = account["id"].intValue,
                businessName = account["businessName"].stringValue,
            )
        }

        internal fun decode(body: ByteArray): JsonElement =
            json.parseToJsonElement(body.toString(Charsets.UTF_8))

        internal fun parseStream(body: String): List<LaniStreamEvent> =
            SseParser.parse(body).map { LaniStreamEvent.from(it) }
    }

    // ── Account ────────────────────────────────────────────────────────

    /**
     * `GET /api/mobile/me` — the token owner's profile. The server wraps
     * the user in `{ user, auth }`.
     */
    suspend fun me(): MobileUser {
        val body = getJson("api/mobile/me")
        return MobileUser(body["user"] ?: body)
    }

    /**
     * `GET /api/user` — the standard user payload (same tenant scoping as
     * a session user).
     */
    suspend fun user(): JsonElement = getJson("api/user")

    /** `POST /api/mobile/logout` — revokes the presenting token. */
    suspend fun logout() {
        requestData(method = "POST", path = "api/mobile/logout")
    }

    /**
     * `GET /api/token-balance` — balance of the caller's own billing scope
     * (team wallet for team members, else the personal wallet).
     */
    suspend fun tokenBalance(): TokenBalance = TokenBalance(getJson("api/token-balance"))

    /**
     * `GET /api/mobile/credit-balance` — balance of the caller's own
     * billing scope (team wallet for team members, else the personal
     * wallet) in user-facing **credits** (1 credit = `tokensPerCredit`
     * raw tokens; the conversion matches every web surface).
     */
    suspend fun creditBalance(): CreditBalance = CreditBalance(getJson("api/mobile/credit-balance"))

    /**
     * `GET /api/lani-meta/feature` — whether Lani chat is enabled for this
     * account.
     */
    suspend fun laniFeature(): JsonElement = getJson("api/lani-meta/feature")

    // ── Lani conversations ─────────────────────────────────────────────

    /** `GET /api/lani-meta/conversations` */
    suspend fun conversations(): List<LaniConversation> {
        val body = getJson("api/lani-meta/conversations")
        val list = body.arrayValue ?: body["conversations"].arrayValue ?: emptyList()
        return list.map { LaniConversation.from(it) }
    }

    /** `POST /api/lani-meta/conversations` */
    suspend fun createConversation(title: String? = null): LaniConversation {
        val payload = buildJsonObject {
            if (title != null) put("title", title)
        }
        val body = postJson("api/lani-meta/conversations", payload)
        return LaniConversation.from(body["conversation"] ?: body)
    }

    /**
     * `GET /api/lani-meta/conversations/:id` — the server returns
     * `{ conversation, messages, attachmentsUnavailable? }` with the
     * message history *beside* the conversation record; this merges them.
     * Messages carry `attachments` chips; a root-level
     * `attachmentsUnavailable: true` means chip decoration failed and is
     * propagated onto every returned message.
     */
    suspend fun conversation(id: Int): LaniConversation =
        LaniConversation.fromEnvelope(getJson("api/lani-meta/conversations/$id"))

    // ── Lani messages (SSE) ────────────────────────────────────────────

    /**
     * `POST /api/lani-meta/conversations/:id/messages` — sends a message
     * and returns the parsed SSE event stream as a cold [Flow]
     * (`Ready` → `Text`/tool events → `Done`, or `Error`). Events are
     * emitted incrementally as the server streams them.
     *
     * [content] may be empty when [attachmentIds] is non-empty (the server
     * defaults to reviewing the files). Up to 10 attachments per message;
     * unknown/expired/foreign ids raise a `400` with
     * [KohalaMobileException.badIds] populated.
     */
    fun sendMessage(
        conversationId: Int,
        content: String,
        attachmentIds: List<String> = emptyList(),
    ): Flow<LaniStreamEvent> {
        val payload = buildJsonObject {
            put("content", content)
            if (attachmentIds.isNotEmpty()) {
                putJsonArray("attachmentIds") {
                    attachmentIds.forEach { add(JsonPrimitive(it)) }
                }
            }
        }
        return streamFlow("api/lani-meta/conversations/$conversationId/messages", payload)
    }

    /**
     * `POST /api/lani-meta/conversations/:id/resume` — continues an
     * interrupted turn (e.g. after the app was backgrounded mid-stream)
     * without sending a new user message.
     */
    fun resume(conversationId: Int): Flow<LaniStreamEvent> =
        streamFlow(
            "api/lani-meta/conversations/$conversationId/resume",
            JsonObject(emptyMap()),
        )

    // Blocking HttpURLConnection reads do not respond to coroutine
    // cancellation, and a blocked socket read cannot always be aborted
    // promptly even by disconnecting. So the stream is read on a detached
    // daemon thread that is NOT a child of the collecting coroutine:
    // cancelling the collector returns immediately (awaitClose fires,
    // best-effort disconnecting the socket), while the reader thread winds
    // down on its own as soon as the read unblocks. This keeps cancellation
    // prompt for Android lifecycle events without leaking the Flow.
    private fun streamFlow(path: String, payload: JsonObject): Flow<LaniStreamEvent> = callbackFlow {
        val responseRef = java.util.concurrent.atomic.AtomicReference<StreamedHttpResponse?>(null)
        val reader = Thread {
            try {
                val response = transport.stream(
                    HttpRequest(
                        method = "POST",
                        url = "$baseUrl/$path",
                        headers = mapOf(
                            "Authorization" to "Bearer $token",
                            "Content-Type" to "application/json",
                            "Accept" to "text/event-stream",
                        ),
                        body = payload.toString().toByteArray(Charsets.UTF_8),
                    ),
                )
                responseRef.set(response)
                try {
                    if (response.status !in 200..299) {
                        throw KohalaMobileException.from(
                            response.status,
                            response.drain().toByteArray(Charsets.UTF_8),
                        )
                    }
                    val parser = SseParser()
                    while (response.chunks.hasNext()) {
                        for (sse in parser.feed(response.chunks.next())) {
                            trySendBlocking(LaniStreamEvent.from(sse)).getOrThrow()
                        }
                    }
                    for (sse in parser.finish()) {
                        trySendBlocking(LaniStreamEvent.from(sse)).getOrThrow()
                    }
                    channel.close()
                } finally {
                    response.close()
                }
            } catch (t: Throwable) {
                // A closed/cancelled channel means the collector went away —
                // that is normal shutdown, not an error to surface.
                val cause = when (t) {
                    is ClosedSendChannelException, is CancellationException, is InterruptedException -> null
                    else -> t
                }
                channel.close(cause)
            }
        }
        reader.isDaemon = true
        reader.name = "kohala-sse-reader"
        reader.start()
        awaitClose {
            // Best-effort: disconnect the socket so the reader thread's
            // blocked read returns as soon as the platform allows. Done on
            // its own daemon thread because some HttpURLConnection
            // implementations block in disconnect()/close() while a read is
            // in flight — cancellation must never wait on that.
            reader.interrupt()
            Thread {
                try {
                    responseRef.get()?.close()
                } catch (_: Exception) {
                }
            }.apply {
                isDaemon = true
                name = "kohala-sse-closer"
                start()
            }
        }
    }.flowOn(Dispatchers.IO)

    // ── Attachments ────────────────────────────────────────────────────

    /**
     * `POST /api/lani-meta/attachments` — multipart upload of a single
     * file. Accepted types (validated by content, not filename): JPEG,
     * PNG, WebP, HEIC, PDF, TXT, CSV, DOCX, XLSX. Max 20 MB (`413`);
     * 60 uploads / 300 MB per hour per account (`429`); executables,
     * HTML, and SVG are rejected with `400`.
     */
    suspend fun uploadAttachment(
        data: ByteArray,
        filename: String,
        mimeType: String,
    ): LaniAttachment {
        val multipart = MultipartBody(filename = filename, mimeType = mimeType, fileData = data)
        val responseBody = requestData(
            method = "POST",
            path = "api/lani-meta/attachments",
            body = multipart.data,
            contentType = multipart.contentType,
        )
        val body = decode(responseBody)
        return LaniAttachment.fromOrNull(body["attachment"] ?: body)
            ?: throw KohalaMobileException(
                status = 0,
                message = "Upload response missing attachment id",
            )
    }

    /**
     * URL for `GET /api/lani-meta/attachments/:id/download` (uploader-only;
     * redirects to a short-lived signed URL). Send the Bearer header when
     * fetching it.
     */
    fun attachmentDownloadUrl(id: String): String =
        "$baseUrl/api/lani-meta/attachments/${encodePath(id)}/download"

    // ── Canvas ─────────────────────────────────────────────────────────

    /** `GET /api/canvas/messages` */
    suspend fun canvasMessages(): JsonElement = getJson("api/canvas/messages")

    /** `POST /api/canvas/messages/:id/read` */
    suspend fun markCanvasMessageRead(id: Int) {
        requestData(method = "POST", path = "api/canvas/messages/$id/read")
    }

    /** `POST /api/canvas/messages/:id/dismiss` */
    suspend fun dismissCanvasMessage(id: Int) {
        requestData(method = "POST", path = "api/canvas/messages/$id/dismiss")
    }

    /** `POST /api/canvas/messages/dismiss-all` */
    suspend fun dismissAllCanvasMessages() {
        requestData(method = "POST", path = "api/canvas/messages/dismiss-all")
    }

    /** `GET /api/canvas/approvals` */
    suspend fun canvasApprovals(): JsonElement = getJson("api/canvas/approvals")

    /**
     * `POST /api/canvas/approvals/:id` with `{ decision }`. A non-pending
     * approval returns `409`.
     */
    suspend fun decideApproval(id: Int, approve: Boolean): JsonElement {
        val payload = buildJsonObject {
            put("decision", if (approve) "approved" else "rejected")
        }
        return postJson("api/canvas/approvals/$id", payload)
    }

    /** `GET /api/canvas/activity` */
    suspend fun canvasActivity(): JsonElement = getJson("api/canvas/activity")

    /** `GET /api/canvas/workflow-activity` */
    suspend fun canvasWorkflowActivity(): JsonElement = getJson("api/canvas/workflow-activity")

    /** `GET /api/canvas/domains` */
    suspend fun canvasDomains(): JsonElement = getJson("api/canvas/domains")

    /**
     * `GET /api/canvas/domains/:slug/koans` — includes each koan's raw
     * `htmlContent` for the fastest in-app rendering.
     */
    suspend fun domainKoans(slug: String): JsonElement =
        getJson("api/canvas/domains/${encodePath(slug)}/koans")

    /** `GET /api/canvas/domains/:slug/reports` */
    suspend fun domainReports(slug: String): JsonElement =
        getJson("api/canvas/domains/${encodePath(slug)}/reports")

    /** `GET /api/canvas/domains/:slug/agents` */
    suspend fun domainAgents(slug: String): JsonElement =
        getJson("api/canvas/domains/${encodePath(slug)}/agents")

    // ── Reports & koans ────────────────────────────────────────────────

    /** `GET /api/reports/my` */
    suspend fun myReports(): JsonElement = getJson("api/reports/my")

    /** `GET /api/reports/:slug` */
    suspend fun report(slug: String): JsonElement = getJson("api/reports/${encodePath(slug)}")

    /** `GET /api/koans/:slug` */
    suspend fun koan(slug: String): JsonElement = getJson("api/koans/${encodePath(slug)}")

    /**
     * WebView URL for `GET /api/koans/:slug/render?mobile_token=…`.
     *
     * The two **render** routes are the only ones that accept the token as
     * a query parameter (WebViews cannot set headers on subresource
     * requests); `?mobile_token=` is ignored everywhere else.
     */
    fun koanRenderUrl(slug: String): String =
        renderUrl("api/koans/${encodePath(slug)}/render")

    /** WebView URL for `GET /api/reports/:slug/render?mobile_token=…`. */
    fun reportRenderUrl(slug: String): String =
        renderUrl("api/reports/${encodePath(slug)}/render")

    private fun renderUrl(path: String): String =
        "$baseUrl/$path?mobile_token=${URLEncoder.encode(token, "UTF-8")}"

    // ── Core request layer ─────────────────────────────────────────────

    internal suspend fun requestData(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        accept: String? = null,
    ): ByteArray = withContext(Dispatchers.IO) {
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            if (contentType != null) put("Content-Type", contentType)
            if (accept != null) put("Accept", accept)
        }
        val response = transport.send(
            HttpRequest(method = method, url = "$baseUrl/$path", headers = headers, body = body),
        )
        if (response.status !in 200..299) {
            throw KohalaMobileException.from(response.status, response.body)
        }
        response.body
    }

    internal suspend fun getJson(path: String): JsonElement =
        decode(requestData(method = "GET", path = path))

    internal suspend fun postJson(path: String, payload: JsonObject): JsonElement =
        decode(
            requestData(
                method = "POST",
                path = path,
                body = payload.toString().toByteArray(Charsets.UTF_8),
                contentType = "application/json",
            ),
        )

    private fun encodePath(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
}
