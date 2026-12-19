package app.flux.dm.download

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpRangeProbeTest {
    @Test
    fun acceptsOnlyAValidSingleByte206ResponseAndCapturesValidators() {
        val connection = FakeConnection(
            URL("https://example.test/file"),
            HttpURLConnection.HTTP_PARTIAL,
            headers = mapOf(
                "Content-Range" to "bytes 0-0/5368709127",
                "Content-Length" to "1",
                "ETag" to "\"version-7\"",
                "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"
            ),
            body = byteArrayOf(42)
        )

        val result = HttpRangeProbe { connection }.probe(
            "https://example.test/file",
            mapOf("User-Agent" to "FLUX-test-agent")
        )

        assertTrue(result.supportsByteRanges)
        assertTrue(result.safeToSegment)
        assertEquals(5_368_709_127L, result.totalBytes)
        assertEquals("\"version-7\"", result.strongETag)
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", result.lastModified)
        assertEquals("bytes=0-0", connection.getRequestProperty("Range"))
        assertEquals("identity", connection.getRequestProperty("Accept-Encoding"))
        assertEquals("FLUX-test-agent", connection.getRequestProperty("User-Agent"))
        assertTrue(connection.disconnected)
    }

    @Test
    fun ignoredRangeResponseFallsBackToSingleStream() {
        val result = HttpRangeProbe {
            FakeConnection(it, HttpURLConnection.HTTP_OK, body = byteArrayOf(1, 2, 3))
        }.probe("https://example.test/file")

        assertFalse(result.supportsByteRanges)
        assertEquals(RangeProbeFailure.RANGE_NOT_CONFIRMED, result.failure)
        assertNull(result.totalBytes)
    }

    @Test
    fun rejectsInvalidContentRangeAndLength() {
        val invalidRange = probeWith(
            HttpURLConnection.HTTP_PARTIAL,
            mapOf("Content-Range" to "bytes 0-1/10", "Content-Length" to "1")
        )
        val invalidLength = probeWith(
            HttpURLConnection.HTTP_PARTIAL,
            mapOf("Content-Range" to "bytes 0-0/10", "Content-Length" to "2")
        )

        assertEquals(RangeProbeFailure.INVALID_CONTENT_RANGE, invalidRange.failure)
        assertEquals(RangeProbeFailure.INVALID_CONTENT_LENGTH, invalidLength.failure)
    }

    @Test
    fun rejectsEncodedOrEmptyRangeBodies() {
        val encoded = probeWith(
            HttpURLConnection.HTTP_PARTIAL,
            mapOf(
                "Content-Range" to "bytes 0-0/10",
                "Content-Length" to "1",
                "Content-Encoding" to "gzip"
            ),
            body = byteArrayOf(1)
        )
        val emptyBody = probeWith(
            HttpURLConnection.HTTP_PARTIAL,
            mapOf("Content-Range" to "bytes 0-0/10", "Content-Length" to "1"),
            body = byteArrayOf()
        )

        assertEquals(RangeProbeFailure.NON_IDENTITY_CONTENT_ENCODING, encoded.failure)
        assertEquals(RangeProbeFailure.EMPTY_RANGE_BODY, emptyBody.failure)
    }

    @Test
    fun weakEtagsAreNotUsedAsStrongValidators() {
        val result = probeWith(
            HttpURLConnection.HTTP_PARTIAL,
            mapOf(
                "Content-Range" to "bytes 0-0/10",
                "Content-Length" to "1",
                "ETag" to "W/\"weak\""
            ),
            body = byteArrayOf(1)
        )

        assertTrue(result.supportsByteRanges)
        assertNull(result.strongETag)
        assertFalse(result.safeToSegment)
    }

    @Test
    fun followsHttpRedirectsAndReportsTheFinalUrl() {
        val first = FakeConnection(
            URL("https://example.test/start"),
            302,
            headers = mapOf("Location" to "/media.bin")
        )
        val second = FakeConnection(
            URL("https://example.test/media.bin"),
            HttpURLConnection.HTTP_PARTIAL,
            headers = mapOf("Content-Range" to "bytes 0-0/10", "Content-Length" to "1"),
            body = byteArrayOf(1)
        )
        val connections = ArrayDeque(listOf(first, second))

        val result = HttpRangeProbe { connections.removeFirst() }.probe("https://example.test/start")

        assertTrue(result.supportsByteRanges)
        assertEquals("https://example.test/media.bin", result.finalUrl)
        assertTrue(first.disconnected)
        assertTrue(second.disconnected)
    }

    @Test
    fun doesNotForwardSessionHeadersAcrossOrigins() {
        val first = FakeConnection(
            URL("https://example.test/start"),
            302,
            headers = mapOf("Location" to "https://cdn.example.test/file")
        )
        val second = FakeConnection(
            URL("https://cdn.example.test/file"),
            HttpURLConnection.HTTP_PARTIAL,
            headers = mapOf("Content-Range" to "bytes 0-0/10", "Content-Length" to "1", "ETag" to "\"v1\""),
            body = byteArrayOf(1)
        )
        val connections = ArrayDeque(listOf(first, second))

        HttpRangeProbe { connections.removeFirst() }.probe(
            "https://example.test/start",
            mapOf("Cookie" to "session=secret", "Referer" to "https://example.test/page", "User-Agent" to "FLUX-test")
        )

        assertEquals("session=secret", first.getRequestProperty("Cookie"))
        assertEquals("FLUX-test", second.getRequestProperty("User-Agent"))
        assertNull(second.getRequestProperty("Cookie"))
        assertNull(second.getRequestProperty("Referer"))
    }

    @Test
    fun refusesHttpsDowngradeRedirects() {
        var connectionCount = 0
        val error = assertThrows(IOException::class.java) {
            HttpRangeProbe {
                connectionCount++
                FakeConnection(it, 302, headers = mapOf("Location" to "http://example.test/file"))
            }.probe("https://example.test/start")
        }

        assertTrue(error.message.orEmpty().contains("HTTPS-to-HTTP"))
        assertEquals(1, connectionCount)
    }

    @Test
    fun refusesDowngradeAfterRedirectHasReachedHttps() {
        val connections = ArrayDeque(
            listOf(
                FakeConnection(
                    URL("http://example.test/start"),
                    302,
                    headers = mapOf("Location" to "https://example.test/secure")
                ),
                FakeConnection(
                    URL("https://example.test/secure"),
                    302,
                    headers = mapOf("Location" to "http://example.test/final")
                )
            )
        )

        assertThrows(IOException::class.java) {
            HttpRangeProbe { connections.removeFirst() }.probe("http://example.test/start")
        }
        assertEquals(0, connections.size)
    }

    @Test
    fun rejectsNonHttpSchemes() {
        assertThrows(IllegalArgumentException::class.java) {
            HttpRangeProbe { error("Connection factory must not be called") }.probe("file:///secret")
        }
    }

    private fun probeWith(
        status: Int,
        headers: Map<String, String>,
        body: ByteArray = byteArrayOf(1)
    ): RangeProbeResult = HttpRangeProbe { url -> FakeConnection(url, status, headers, body) }
        .probe("https://example.test/file")

    private class FakeConnection(
        url: URL,
        private val status: Int,
        private val headers: Map<String, String> = emptyMap(),
        private val body: ByteArray = byteArrayOf()
    ) : HttpURLConnection(url) {
        var disconnected = false
            private set

        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getHeaderField(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun getInputStream() = ByteArrayInputStream(body)
    }
}
