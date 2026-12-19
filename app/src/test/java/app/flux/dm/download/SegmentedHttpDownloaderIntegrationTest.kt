package app.flux.dm.download

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SegmentedHttpDownloaderIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesRealLocalHttpRangesIntoTheOriginalRepresentation() {
        val payload = ByteArray(32_771) { ((it * 31) % 256).toByte() }
        LocalRangeServer(payload).use { server ->
            val output = newStagingFile("local-ranges.part")
            val result = SegmentedHttpDownloader().download(server.url, output, requestedWorkers = 4)

            assertEquals(payload.size.toLong(), result.totalBytes)
            assertEquals(4, result.workerCount)
            assertArrayEquals(payload, output.readBytes())
            assertEquals(5, server.requests.size) // probe plus four independently validated ranges
            assertEquals(4, server.requests.count { it.ifRange == LocalRangeServer.ETAG })
            assertNull(server.failure.get())
            output.delete()
        }
    }

    @Test
    fun realIfRangeMismatchIsRejectedAndPartialFileRemoved() {
        val payload = ByteArray(8_192) { it.toByte() }
        LocalRangeServer(payload, changeValidatorAfterProbe = true).use { server ->
            val output = newStagingFile("changed-server.part")

            assertThrows(java.io.IOException::class.java) {
                SegmentedHttpDownloader().download(server.url, output, requestedWorkers = 4)
            }
            assertFalse(output.exists())
            assertNull(server.failure.get())
        }
    }

    private fun newStagingFile(name: String): File = tempFolder.newFile(name).apply { delete() }

    private class LocalRangeServer(
        private val payload: ByteArray,
        private val changeValidatorAfterProbe: Boolean = false
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 32, InetAddress.getLoopbackAddress())
        private val running = AtomicBoolean(true)
        private val requestNumber = AtomicInteger()
        private val handlers = Executors.newCachedThreadPool { task ->
            Thread(task, "local-range-test-handler").apply { isDaemon = true }
        }
        private val acceptThread = Thread(::acceptLoop, "local-range-test-acceptor").apply { isDaemon = true }
        val requests = Collections.synchronizedList(mutableListOf<RequestRecord>())
        val failure = AtomicReference<Throwable?>(null)
        private val host = serverSocket.inetAddress.hostAddress.let { address ->
            if (address.contains(':')) "[$address]" else address
        }
        val url: String = "http://$host:${serverSocket.localPort}/resource.bin"

        init {
            acceptThread.start()
        }

        private fun acceptLoop() {
            while (running.get()) {
                try {
                    val socket = serverSocket.accept()
                    handlers.execute { serve(socket) }
                } catch (error: SocketException) {
                    if (running.get()) failure.compareAndSet(null, error)
                } catch (error: Exception) {
                    if (running.get()) failure.compareAndSet(null, error)
                }
            }
        }

        private fun serve(socket: Socket) {
            try {
                socket.use {
                    it.soTimeout = SOCKET_TIMEOUT_MILLIS
                    val reader = BufferedReader(InputStreamReader(it.getInputStream(), StandardCharsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: return
                        if (line.isEmpty()) break
                        val separator = line.indexOf(':')
                        if (separator > 0) {
                            headers[line.substring(0, separator).trim().lowercase()] =
                                line.substring(separator + 1).trim()
                        }
                    }
                    if (!requestLine.startsWith("GET ")) throw IllegalStateException("Unexpected test request: $requestLine")
                    val rangeHeader = headers["range"]
                    val ifRange = headers["if-range"]
                    requests.add(RequestRecord(rangeHeader, ifRange))
                    val requestIndex = requestNumber.incrementAndGet()
                    val etag = if (changeValidatorAfterProbe && requestIndex > 1) CHANGED_ETAG else ETAG
                    val range = RANGE_REQUEST.matchEntire(rangeHeader.orEmpty())
                    val start = range?.groupValues?.get(1)?.toLongOrNull()
                    val end = range?.groupValues?.get(2)?.toLongOrNull()
                    val validRange = start != null && end != null && start <= end && end < payload.size
                    val ifRangeMatches = ifRange == null || ifRange == etag

                    if (!validRange || !ifRangeMatches) {
                        writeResponse(it, 200, mapOf("ETag" to etag), payload)
                    } else {
                        val body = payload.copyOfRange(start!!.toInt(), end!!.toInt() + 1)
                        writeResponse(
                            it,
                            206,
                            mapOf(
                                "Content-Range" to "bytes $start-$end/${payload.size}",
                                "Content-Length" to body.size.toString(),
                                "ETag" to etag
                            ),
                            body
                        )
                    }
                }
            } catch (error: Exception) {
                if (running.get()) failure.compareAndSet(null, error)
            }
        }

        private fun writeResponse(socket: Socket, status: Int, headers: Map<String, String>, body: ByteArray) {
            val reason = if (status == 206) "Partial Content" else "OK"
            val output = socket.getOutputStream()
            val headerText = buildString {
                append("HTTP/1.1 $status $reason\r\n")
                append("Connection: close\r\n")
                append("Content-Type: application/octet-stream\r\n")
                if (headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                    append("Content-Length: ${body.size}\r\n")
                }
                headers.forEach { (name, value) -> append("$name: $value\r\n") }
                append("\r\n")
            }
            output.write(headerText.toByteArray(StandardCharsets.ISO_8859_1))
            output.write(body)
            output.flush()
        }

        override fun close() {
            running.set(false)
            serverSocket.close()
            acceptThread.join(SHUTDOWN_TIMEOUT_MILLIS)
            handlers.shutdownNow()
            handlers.awaitTermination(SHUTDOWN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }

        data class RequestRecord(val range: String?, val ifRange: String?)

        companion object {
            const val ETAG = "\"local-v1\""
            private const val CHANGED_ETAG = "\"local-v2\""
            private const val SOCKET_TIMEOUT_MILLIS = 5_000
            private const val SHUTDOWN_TIMEOUT_MILLIS = 1_000L
            private val RANGE_REQUEST = Regex("bytes=(\\d+)-(\\d+)")
        }
    }
}
