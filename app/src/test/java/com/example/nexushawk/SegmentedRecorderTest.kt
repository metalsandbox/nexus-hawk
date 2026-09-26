package com.example.nexushawk

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class SegmentedRecorderTest {
    @Test fun alignsToFiveMinuteLocalBoundary() {
        val input = localTime(2026, Calendar.SEPTEMBER, 13, 12, 13, 43, 219)
        val expected = localTime(2026, Calendar.SEPTEMBER, 13, 12, 10, 0, 0)
        assertEquals(expected, SegmentedRecorder.bucketStartMs(input))
    }

    @Test fun preservesExactBoundary() {
        val boundary = localTime(2026, Calendar.SEPTEMBER, 13, 0, 0, 0, 0)
        assertEquals(boundary, SegmentedRecorder.bucketStartMs(boundary))
    }

    @Test fun alignsLastBucketBeforeMidnight() {
        val input = localTime(2026, Calendar.SEPTEMBER, 13, 23, 59, 59, 999)
        val expected = localTime(2026, Calendar.SEPTEMBER, 13, 23, 55, 0, 0)
        assertEquals(expected, SegmentedRecorder.bucketStartMs(input))
        assertEquals(localTime(2026, Calendar.SEPTEMBER, 14, 0, 0, 0, 0), expected + 5 * 60 * 1_000L)
    }

    private fun localTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, millis: Int) =
        Calendar.getInstance().apply {
            clear(); set(year, month, day, hour, minute, second); set(Calendar.MILLISECOND, millis)
        }.timeInMillis
}
