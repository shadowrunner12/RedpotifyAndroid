package io.redpotify.app

import io.redpotify.app.ui.theme.BidiUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BidiUtilsTest {

    @Test
    fun detectsPersianRtlAndEnglishLtr() {
        assertTrue(BidiUtils.isRtlText("آهنگ جدید شجریان"))
        assertTrue(BidiUtils.isRtlText("2026 بهترین آهنگ‌های فارسی"))
        assertFalse(BidiUtils.isRtlText("Blinding Lights - The Weeknd"))
        assertFalse(BidiUtils.isRtlText(""))
    }

    @Test
    fun formatsDurationsWithLtrIsolate() {
        assertEquals("\u20663:15\u2069", BidiUtils.formatDurationMs(195_000L))
        assertEquals("\u20661:02:05\u2069", BidiUtils.formatDurationMs(3_725_000L))
        assertEquals("\u20660:00\u2069", BidiUtils.formatDurationMs(0L))
    }
}
