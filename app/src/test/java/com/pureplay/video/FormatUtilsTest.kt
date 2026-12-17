package com.pureplay.video

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatUtilsTest {

    @Test
    fun formatDuration_formatsSecondsMinutesAndHours() {
        assertEquals("00:00", FormatUtils.formatDuration(0L))
        assertEquals("01:05", FormatUtils.formatDuration(65_000L))
        assertEquals("1:01:01", FormatUtils.formatDuration(3_661_000L))
        assertEquals("-00:05", FormatUtils.formatDuration(-5_000L))
    }

    @Test
    fun formatDurationWithMs_formatsMilliseconds() {
        assertEquals("00:01.250", FormatUtils.formatDurationWithMs(1_250L))
        assertEquals("1:00:00.005", FormatUtils.formatDurationWithMs(3_600_005L))
        assertEquals("-00:02.500", FormatUtils.formatDurationWithMs(-2_500L))
    }

    @Test
    fun formatSize_formatsUnits() {
        assertEquals("", FormatUtils.formatSize(0L))
        assertEquals("512 KB", FormatUtils.formatSize(512L * 1024L))
        assertEquals("1.5 MB", FormatUtils.formatSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.00 GB", FormatUtils.formatSize(2L * 1024 * 1024 * 1024))
    }
}
