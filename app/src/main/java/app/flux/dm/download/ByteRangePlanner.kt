package app.flux.dm.download

/** An inclusive HTTP byte range. */
data class ByteRange(val startInclusive: Long, val endInclusive: Long) {
    init {
        require(startInclusive >= 0L) { "Range start must be non-negative" }
        require(endInclusive >= startInclusive) { "Range end must not precede its start" }
        require(endInclusive < Long.MAX_VALUE) { "Inclusive end must allow a representable byte count" }
    }

    val length: Long
        get() = endInclusive - startInclusive + 1L
}

/**
 * Splits a known positive representation size into adjacent, non-overlapping ranges.
 * This only plans ranges; callers must verify server range behavior and resource identity
 * before writing any parallel response into a destination file.
 */
object ByteRangePlanner {
    const val MAX_WORKERS = 16

    fun plan(totalBytes: Long, requestedWorkers: Int): List<ByteRange> {
        require(totalBytes > 0L) { "A positive known content length is required" }
        require(requestedWorkers in 1..MAX_WORKERS) { "Worker count must be between 1 and $MAX_WORKERS" }

        val rangeCount = minOf(totalBytes, requestedWorkers.toLong()).toInt()
        val baseLength = totalBytes / rangeCount
        val remainder = totalBytes % rangeCount
        val result = ArrayList<ByteRange>(rangeCount)
        var nextStart = 0L

        repeat(rangeCount) { index ->
            val length = baseLength + if (index < remainder) 1L else 0L
            val end = nextStart + length - 1L
            result += ByteRange(nextStart, end)
            nextStart = end + 1L
        }

        check(nextStart == totalBytes) { "Planned ranges must cover the complete representation" }
        return result
    }
}
