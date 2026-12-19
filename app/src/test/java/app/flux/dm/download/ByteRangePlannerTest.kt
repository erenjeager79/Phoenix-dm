package app.flux.dm.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ByteRangePlannerTest {
    @Test
    fun oneWorkerCoversWholeResource() {
        assertEquals(listOf(ByteRange(0, 99)), ByteRangePlanner.plan(100, 1))
    }

    @Test
    fun rangesAreAdjacentBalancedAndCoverEveryByte() {
        val ranges = ByteRangePlanner.plan(totalBytes = 10, requestedWorkers = 4)

        assertEquals(
            listOf(ByteRange(0, 2), ByteRange(3, 5), ByteRange(6, 7), ByteRange(8, 9)),
            ranges
        )
        assertCompleteCoverage(ranges, 10)
    }

    @Test
    fun workerCountNeverExceedsByteCount() {
        val ranges = ByteRangePlanner.plan(totalBytes = 3, requestedWorkers = 16)

        assertEquals(listOf(ByteRange(0, 0), ByteRange(1, 1), ByteRange(2, 2)), ranges)
    }

    @Test
    fun supportsOffsetsAboveFourGigabytes() {
        val size = 5L * 1024L * 1024L * 1024L + 7L
        val ranges = ByteRangePlanner.plan(size, 4)

        assertEquals(4, ranges.size)
        assertCompleteCoverage(ranges, size)
    }

    @Test
    fun handlesLargestRepresentablePositiveSizeWithoutOverflow() {
        val ranges = ByteRangePlanner.plan(Long.MAX_VALUE, 16)

        assertEquals(16, ranges.size)
        assertCompleteCoverage(ranges, Long.MAX_VALUE)
    }

    @Test
    fun rejectsUnknownOrInvalidSizeAndWorkerCount() {
        assertThrows(IllegalArgumentException::class.java) { ByteRangePlanner.plan(0, 4) }
        assertThrows(IllegalArgumentException::class.java) { ByteRangePlanner.plan(-1, 4) }
        assertThrows(IllegalArgumentException::class.java) { ByteRangePlanner.plan(100, 0) }
        assertThrows(IllegalArgumentException::class.java) { ByteRangePlanner.plan(100, 17) }
    }

    private fun assertCompleteCoverage(ranges: List<ByteRange>, totalBytes: Long) {
        assertEquals(0L, ranges.first().startInclusive)
        assertEquals(totalBytes - 1L, ranges.last().endInclusive)
        ranges.zipWithNext().forEach { (current, next) ->
            assertEquals(current.endInclusive + 1L, next.startInclusive)
        }
        assertEquals(totalBytes, ranges.sumOf { it.length })
    }
}
