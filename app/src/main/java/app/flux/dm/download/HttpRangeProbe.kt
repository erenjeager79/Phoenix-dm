package app.flux.dm.download

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Why a server response was not accepted as safe evidence for segmented downloading. */
enum class RangeProbeFailure {
    RANGE_NOT_CONFIRMED,
    INVALID_CONTENT_RANGE,
    INVALID_CONTENT_LENGTH,
    NON_IDENTITY_CONTENT_ENCODING,
    EMPTY_RANGE_BODY
}

data class RangeProbeResult(
    val supportsByteRanges: Boolean,
    val totalBytes: Long?,
    val strongETag: String?,
    val lastModified: String?,
    val finalUrl: String,
    val failure: RangeProbeFailure? = null
) {
    /** Range support alone is not enough: parallel requests need a resource validator. */
    val safeToSegment: Boolean
        get() = supportsByteRanges && (strongETag != null || !lastModified.isNullOrBlank())
}

/**
 * Performs a blocking one-byte GET range probe. Call from an IO/background thread.
 * A positive result is deliberately strict: only a valid 206 response for bytes 0-0,
 * an explicit one-byte Content-Length, identity encoding, and a one-byte body are accepted.
 * A negative result means callers should use a safe single-stream fallback.
 */
class HttpRangeProbe(
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as? HttpURLConnection
            ?: throw IOException("Only HTTP and HTTPS URLs can be probed")
    }
) {
    fun probe(url: String, requestHeaders: Map<String, String> = emptyMap()): RangeProbeResult {
        var currentUrl = try {
            URL(url)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid download URL", error)
        }
        requireHttpUrl(currentUrl)
        val originalUrl = currentUrl
        var hasUsedHttps = currentUrl.protocol.equals("https", ignoreCase = true)
        var redirects = 0

        while (true) {
            val connection = connectionFactory(currentUrl)
            try {
                connection.requestMethod = "GET"
                connection.setRequestProperty("Range", "bytes=0-0")
                connection.setRequestProperty("Accept-Encoding", "identity")
                val headersForOrigin = if (sameOrigin(originalUrl, currentUrl)) requestHeaders else
                    requestHeaders.filterKeys { it.equals("User-Agent", ignoreCase = true) }
                headersForOrigin.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = READ_TIMEOUT_MILLIS
                connection.instanceFollowRedirects = false

                val status = connection.responseCode
                if (status in REDIRECT_CODES) {
                    if (redirects >= MAX_REDIRECTS) throw IOException("Too many redirects during range probe")
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("Redirect response did not include a Location")
                    val nextUrl = URL(currentUrl, location)
                    requireHttpUrl(nextUrl)
                    val nextUsesHttps = nextUrl.protocol.equals("https", ignoreCase = true)
                    if (hasUsedHttps && !nextUsesHttps) {
                        throw IOException("Refusing HTTPS-to-HTTP redirect during range probe")
                    }
                    hasUsedHttps = hasUsedHttps || nextUsesHttps
                    redirects++
                    currentUrl = nextUrl
                    continue
                }

                if (status != HttpURLConnection.HTTP_PARTIAL) {
                    return unsupported(currentUrl, RangeProbeFailure.RANGE_NOT_CONFIRMED)
                }
                val range = parseProbeContentRange(connection.getHeaderField("Content-Range"))
                    ?: return unsupported(currentUrl, RangeProbeFailure.INVALID_CONTENT_RANGE)
                if (connection.getHeaderField("Content-Length")?.trim()?.toLongOrNull() != 1L) {
                    return unsupported(currentUrl, RangeProbeFailure.INVALID_CONTENT_LENGTH)
                }
                val encoding = connection.getHeaderField("Content-Encoding")
                if (!encoding.isNullOrBlank() && !encoding.equals("identity", ignoreCase = true)) {
                    return unsupported(currentUrl, RangeProbeFailure.NON_IDENTITY_CONTENT_ENCODING)
                }
                val hasByte = connection.inputStream.use { it.read() != -1 }
                if (!hasByte) return unsupported(currentUrl, RangeProbeFailure.EMPTY_RANGE_BODY)

                val etag = parseStrongETag(connection.getHeaderField("ETag"))
                return RangeProbeResult(
                    supportsByteRanges = true,
                    totalBytes = range,
                    strongETag = etag,
                    lastModified = connection.getHeaderField("Last-Modified"),
                    finalUrl = currentUrl.toExternalForm()
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseStrongETag(value: String?): String? {
        val etag = value?.trim() ?: return null
        if (etag.startsWith("W/", ignoreCase = true) || etag.length < 2 || etag.first() != '\"' || etag.last() != '\"') {
            return null
        }
        return etag
    }

    private fun parseProbeContentRange(value: String?): Long? {
        val match = CONTENT_RANGE.matchEntire(value?.trim() ?: return null) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start != 0L || end != 0L || total <= 0L) return null
        return total
    }

    private fun unsupported(url: URL, failure: RangeProbeFailure) = RangeProbeResult(
        supportsByteRanges = false,
        totalBytes = null,
        strongETag = null,
        lastModified = null,
        finalUrl = url.toExternalForm(),
        failure = failure
    )

    private fun sameOrigin(left: URL, right: URL): Boolean {
        fun effectivePort(url: URL) = if (url.port >= 0) url.port else url.defaultPort
        return left.protocol.equals(right.protocol, ignoreCase = true) &&
            left.host.equals(right.host, ignoreCase = true) && effectivePort(left) == effectivePort(right)
    }

    private fun requireHttpUrl(url: URL) {
        require(
            (url.protocol.equals("http", ignoreCase = true) || url.protocol.equals("https", ignoreCase = true)) &&
                !url.host.isNullOrBlank() && url.userInfo.isNullOrEmpty()
        ) { "Only HTTP and HTTPS URLs can be probed" }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MILLIS = 15_000
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }
}
