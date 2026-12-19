package app.flux.dm.download

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Result of a completed range download into an app-private staging file. */
data class SegmentedDownloadResult(
    val file: File,
    val totalBytes: Long,
    val workerCount: Int,
    val finalUrl: String
)

/**
 * Downloads a known HTTP resource through disjoint byte ranges into a new staging file.
 * The caller must export/publish the returned file only after this method succeeds.
 * All methods are blocking and must be invoked from a background thread.
 */
class SegmentedHttpDownloader(
    private val rangeProbe: HttpRangeProbe = HttpRangeProbe(),
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as? HttpURLConnection
            ?: throw IOException("Only HTTP and HTTPS URLs can be downloaded")
    }
) {
    fun download(
        url: String,
        stagingFile: File,
        requestedWorkers: Int,
        requestHeaders: Map<String, String> = emptyMap(),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): SegmentedDownloadResult {
        require(requestedWorkers in 1..ByteRangePlanner.MAX_WORKERS) {
            "Worker count must be between 1 and ${ByteRangePlanner.MAX_WORKERS}"
        }
        require(!stagingFile.exists()) { "Staging file already exists" }

        val probe = rangeProbe.probe(url, requestHeaders)
        if (!probe.safeToSegment) {
            throw IOException("Server response is not safe for segmented downloading; use single-stream fallback")
        }
        val totalBytes = probe.totalBytes
            ?: throw IOException("Range probe did not provide a known resource length")
        val finalUrl = URL(probe.finalUrl)
        val initialUrl = URL(url)
        val rangeHeaders = if (sameOrigin(initialUrl, finalUrl)) requestHeaders else
            requestHeaders.filterKeys { it.equals("User-Agent", ignoreCase = true) }
        val ranges = ByteRangePlanner.plan(totalBytes, requestedWorkers)
        val parent = stagingFile.absoluteFile.parentFile
            ?: throw IOException("Staging file must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Could not create staging directory")
        if (parent.usableSpace < totalBytes) throw IOException("Insufficient storage for download")
        if (!stagingFile.createNewFile()) throw IOException("Could not create staging file")

        val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
        val executor = Executors.newFixedThreadPool(ranges.size)
        try {
            RandomAccessFile(stagingFile, "rw").use { output ->
                output.setLength(totalBytes)
                val completion: CompletionService<Unit> = ExecutorCompletionService(executor)
                val downloadedBytes = AtomicLong(0L)
                val progressLock = Any()
                ranges.forEach { range ->
                    completion.submit {
                        downloadRange(
                            finalUrl, range, totalBytes, probe, output.channel, activeConnections, rangeHeaders
                        ) { count ->
                            synchronized(progressLock) {
                                onProgress(downloadedBytes.addAndGet(count), totalBytes)
                            }
                        }
                    }
                }
                try {
                    repeat(ranges.size) { completion.take().get() }
                } catch (error: Exception) {
                    activeConnections.forEach { it.disconnect() }
                    executor.shutdownNow()
                    try {
                        executor.awaitTermination(CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    } catch (interrupted: InterruptedException) {
                        error.addSuppressed(interrupted)
                    }
                    if (error is InterruptedException || error.suppressed.any { it is InterruptedException }) {
                        Thread.currentThread().interrupt()
                    }
                    throw asIOException(error)
                }
                output.channel.force(true)
                if (output.length() != totalBytes) throw IOException("Staging file length does not match resource size")
            }
            return SegmentedDownloadResult(stagingFile, totalBytes, ranges.size, probe.finalUrl)
        } catch (error: Exception) {
            stagingFile.delete()
            throw error
        } finally {
            executor.shutdownNow()
            activeConnections.forEach { it.disconnect() }
        }
    }

    private fun downloadRange(
        url: URL,
        range: ByteRange,
        totalBytes: Long,
        probe: RangeProbeResult,
        channel: FileChannel,
        activeConnections: MutableSet<HttpURLConnection>,
        requestHeaders: Map<String, String>,
        onBytesRead: (Long) -> Unit
    ) {
        val connection = connectionFactory(url)
        activeConnections.add(connection)
        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Range", "bytes=${range.startInclusive}-${range.endInclusive}")
            connection.setRequestProperty("Accept-Encoding", "identity")
            requestHeaders.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val validator = probe.strongETag ?: probe.lastModified
                ?: throw IOException("A stable resource validator is required")
            connection.setRequestProperty("If-Range", validator)
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false

            if (connection.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("Server did not honor byte range ${range.startInclusive}-${range.endInclusive}")
            }
            if (!isExpectedContentRange(connection.getHeaderField("Content-Range"), range, totalBytes)) {
                throw IOException("Server returned a mismatched Content-Range")
            }
            if (connection.getHeaderField("Content-Length")?.trim()?.toLongOrNull() != range.length) {
                throw IOException("Server returned an invalid segment Content-Length")
            }
            val encoding = connection.getHeaderField("Content-Encoding")
            if (!encoding.isNullOrBlank() && !encoding.equals("identity", ignoreCase = true)) {
                throw IOException("Server returned an encoded byte range")
            }
            if (probe.strongETag != null) {
                if (connection.getHeaderField("ETag") != probe.strongETag) {
                    throw IOException("Resource ETag changed during segmented download")
                }
            } else if (connection.getHeaderField("Last-Modified") != probe.lastModified) {
                throw IOException("Resource Last-Modified changed during segmented download")
            }

            connection.inputStream.use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                var remaining = range.length
                var filePosition = range.startInclusive
                while (remaining > 0L) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) throw IOException("Unexpected end of segment response")
                    if (count == 0) continue
                    val byteBuffer = ByteBuffer.wrap(buffer, 0, count)
                    while (byteBuffer.hasRemaining()) {
                        val written = channel.write(byteBuffer, filePosition)
                        if (written <= 0) throw IOException("Could not persist downloaded bytes")
                        filePosition += written
                    }
                    remaining -= count
                    onBytesRead(count.toLong())
                }
                if (input.read() != -1) throw IOException("Segment response contained extra bytes")
            }
        } finally {
            activeConnections.remove(connection)
            connection.disconnect()
        }
    }

    private fun sameOrigin(left: URL, right: URL): Boolean {
        fun effectivePort(url: URL) = if (url.port >= 0) url.port else url.defaultPort
        return left.protocol.equals(right.protocol, ignoreCase = true) &&
            left.host.equals(right.host, ignoreCase = true) && effectivePort(left) == effectivePort(right)
    }

    private fun isExpectedContentRange(value: String?, expected: ByteRange, totalBytes: Long): Boolean {
        val match = CONTENT_RANGE.matchEntire(value?.trim() ?: return false) ?: return false
        return match.groupValues[1].toLongOrNull() == expected.startInclusive &&
            match.groupValues[2].toLongOrNull() == expected.endInclusive &&
            match.groupValues[3].toLongOrNull() == totalBytes
    }

    private fun asIOException(error: Exception): IOException {
        val cause = (error as? ExecutionException)?.cause ?: error
        if (cause is IOException) return cause
        return IOException("Segmented download failed", cause)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MILLIS = 15_000
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val CONNECTION_TIMEOUT_SECONDS = 16L
        private const val BUFFER_SIZE = 32 * 1024
        private val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }
}
