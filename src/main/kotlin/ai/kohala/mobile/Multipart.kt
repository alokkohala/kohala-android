package ai.kohala.mobile

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Builds a `multipart/form-data` body with a single `file` field, matching
 * what `POST /api/lani-meta/attachments` expects.
 */
internal class MultipartBody(
    fileField: String = "file",
    filename: String,
    mimeType: String,
    fileData: ByteArray,
) {
    val boundary: String = "KohalaMobile-${UUID.randomUUID()}"
    val contentType: String get() = "multipart/form-data; boundary=$boundary"
    val data: ByteArray

    init {
        val out = ByteArrayOutputStream()
        fun append(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        append("--$boundary\r\n")
        append(
            "Content-Disposition: form-data; name=\"${sanitize(fileField)}\"; " +
                "filename=\"${sanitize(filename)}\"\r\n",
        )
        append("Content-Type: ${sanitize(mimeType)}\r\n\r\n")
        out.write(fileData)
        append("\r\n--$boundary--\r\n")
        data = out.toByteArray()
    }

    companion object {
        /**
         * Strip CR/LF and quotes so a hostile filename or MIME type cannot
         * inject additional part headers or break out of quoting.
         */
        fun sanitize(value: String): String =
            value.replace("\r", "").replace("\n", "").replace("\"", "'")
    }
}
