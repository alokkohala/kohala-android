package ai.kohala.mobile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Typed exception for every non-2xx Mobile API response.
 *
 * Mirrors the documented mobile error semantics:
 * - `401` — missing/unknown/revoked token, or the owning account is gone,
 *   unverified, or deactivated (the server fails closed).
 * - `403` — valid token but the route is off the mobile allowlist, the plan
 *   was downgraded below Business, or a Bearer call hit a session-only
 *   token-management route.
 * - `400` with [badIds] — attachment ids that are unknown, expired,
 *   already bound to a message, or owned by another account.
 * - `413` — attachment over the 20 MB limit.
 * - `429` — rate limit (login attempts, or 60 uploads / 300 MB per hour).
 */
class KohalaMobileException(
    /** HTTP status code (0 for transport-level failures). */
    val status: Int,
    /** Machine-readable error code from the response body, when present. */
    val code: String? = null,
    /** Human-readable message. */
    override val message: String,
    /** Offending attachment ids on `400` responses from message send. */
    val badIds: List<String>? = null,
) : Exception(message) {

    /** True when the token itself is no longer usable (re-authenticate). */
    val isAuthFailure: Boolean get() = status == 401

    /** True when the route/plan is not allowed for mobile tokens. */
    val isForbidden: Boolean get() = status == 403

    /** True for rate-limit responses. */
    val isRateLimited: Boolean get() = status == 429

    override fun toString(): String {
        var s = "KohalaMobileException($status): $message"
        if (code != null) s += " [$code]"
        if (!badIds.isNullOrEmpty()) s += " badIds=$badIds"
        return s
    }

    companion object {
        /**
         * Builds an exception from a non-2xx response body, tolerating both
         * `{ "error": ..., "message": ... }` and `{ "error": <message> }`
         * shapes.
         */
        fun from(status: Int, body: ByteArray): KohalaMobileException {
            val text = body.toString(Charsets.UTF_8)
            val obj = try {
                Json.parseToJsonElement(text).jsonObject
            } catch (_: Exception) {
                return KohalaMobileException(
                    status = status,
                    message = text.ifEmpty { "HTTP $status" },
                )
            }
            val rawError = obj["error"]?.let { it.jsonPrimitive.takeIf { p -> p.isString }?.content }
            val rawMessage = obj["message"]?.let { it.jsonPrimitive.takeIf { p -> p.isString }?.content }
            val badIds = try {
                obj["badIds"]?.jsonArray?.mapNotNull { el ->
                    el.jsonPrimitive.takeIf { it.isString }?.content
                }
            } catch (_: Exception) {
                null
            }
            // When both fields are present, `error` is the short code and
            // `message` the human text; when only `error` is present it is
            // the message itself.
            val message = rawMessage ?: rawError ?: "HTTP $status"
            val code = if (rawMessage != null) rawError else null
            return KohalaMobileException(status, code, message, badIds)
        }
    }
}
