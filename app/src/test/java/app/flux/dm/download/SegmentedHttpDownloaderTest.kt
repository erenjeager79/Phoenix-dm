package app.flux.dm.download

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SegmentedHttpDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesAllRangesToExactByteOffsets() {
        val source = ByteArray(101) { (it % 251).toByte() }
        val requestLog = Collections.synchronizedList(mutableListOf<Pair<String?, String?>>())
        val probeFactory: (URL) -> HttpURLConnection = { RecordingConnection(it, source, requestLog) }
        val workerFactory: (URL) -> HttpURLConnection = { RecordingConnection(it, source, requestLog) }
        val probe = HttpRangeProbe(probeFactory)
        val output = newStagingFile("complete.part")
        val progress = Collections.synchronizedList(mutableListOf<Long>())

        val result = SegmentedHttpDownloader(probe, workerFactory).download(
            "https://example.test/file",
            output,
            requestedWorkers = 4,
            onProgress = { downloaded, total ->
                assertEquals(source.size.toLong(), total)
                progress.add(downloaded)
            }
        )

        assertEquals(source.size.toLong(), result.totalBytes)
        assertEquals(4, result.workerCount)
        assertEquals("https://example.test/file", result.finalUrl)
        assertArrayEquals(source, output.readBytes())
        assertEquals(source.size.toLong(), progress.last())
        assertEquals(5, requestLog.size) // one validation probe plus four workers
        assertEquals(1, requestLog.count { it.first == "bytes=0-0" && it.second == null })
        assertEquals(4, requestLog.count { it.second == "\"revision-1\"" })
        output.delete()
    }

    @Test
    fun changedValidatorAbortsAndRemovesPartialStagingFile() {
        val source = ByteArray(32) { it.toByte() }
        val probe = HttpRangeProbe { RecordingConnection(it, source, mutableListOf()) }
        val output = newStagingFile("changed.part")
        val downloader = SegmentedHttpDownloader(probe) { url ->
            RecordingConnection(url, source, mutableListOf(), responseETag = "\"revision-2\"")
        }

        assertThrows(IOException::class.java) {
            downloader.download("https://example.test/file", output, requestedWorkers = 4)
        }
        assertFalse(output.exists())
    }

    @Test
    fun ignoredWorkerRangeAbortsAndRemovesPartialStagingFile() {
        val source = ByteArray(32) { it.toByte() }
        val probe = HttpRangeProbe { RecordingConnection(it, source, mutableListOf()) }
        val output = newStagingFile("ignored-range.part")
        val downloader = SegmentedHttpDownloader(probe) { url ->
            RecordingConnection(url, source, mutableListOf(), ignoreMultiByteRanges = true)
        }

        assertThrows(IOException::class.java) {
            downloader.download("https://example.test/file", output, requestedWorkers = 4)
        }
        assertFalse(output.exists())
    }

    @Test
    fun refusesToCreateFileWhenProbeHasNoValidator() {
        val source = ByteArray(8) { it.toByte() }
        val probe = HttpRangeProbe {
            RecordingConnection(it, source, mutableListOf(), responseETag = null)
        }
        val output = newStagingFile("unvalidated.part")

        assertThrows(IOException::class.java) {
            SegmentedHttpDownloader(probe).download("https://example.test/file", output, requestedWorkers = 2)
        }
        assertFalse(output.exists())
    }

    private fun newStagingFile(name: String): File = tempFolder.newFile(name).apply { delete() }

    private class RecordingConnection(
        url: URL,
        private val source: ByteArray,
        private val requestLog: MutableList<Pair<String?, String?>>,
        private val responseETag: String? = "\"revision-1\"",
        private val ignoreMultiByteRanges: Boolean = false
    ) : HttpURLConnection(url) {
        private val requestHeaders = mutableMapOf<String, String>()
        private val response by lazy {
            val requestedRange = requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
            val match = RANGE_REQUEST.matchEntire(requestedRange.orEmpty())
            val start = match?.groupValues?.get(1)?.toLongOrNull()
            val end = match?.groupValues?.get(2)?.toLongOrNull()
            val hasValidRange = start != null && end != null && start <= end && end < source.size
            val isIgnoredWorkerRange = ignoreMultiByteRanges && hasValidRange && end!! > start!!
            val status = when {
                !hasValidRange -> HttpURLConnection.HTTP_BAD_REQUEST
                isIgnoredWorkerRange -> HttpURLConnection.HTTP_OK
                else -> HttpURLConnection.HTTP_PARTIAL
            }
            val body = if (status == HttpURLConnection.HTTP_PARTIAL) {
                source.copyOfRange(start!!.toInt(), end!!.toInt() + 1)
            } else byteArrayOf()
            val headers = mutableMapOf<String, String>()
            if (status == HttpURLConnection.HTTP_PARTIAL) {
                headers["Content-Range"] = "bytes $start-$end/${source.size}"
                headers["Content-Length"] = body.size.toString()
                responseETag?.let { headers["ETag"] = it }
            }
            requestLog.add(requestedRange to requestHeaders.entries.firstOrNull { it.key.equals("If-Range", true) }?.value)
            Response(status, headers, body)
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = response.status
        override fun getHeaderField(name: String): String? =
            response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun getInputStream() = ByteArrayInputStream(response.body)
        override fun setRequestProperty(key: String, value: String) {
            requestHeaders[key] = value
        }

        private data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

        companion object {
            private val RANGE_REQUEST = Regex("bytes=(\\d+)-(\\d+)")
        }
    }
}
