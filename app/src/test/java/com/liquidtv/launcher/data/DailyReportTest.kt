package com.liquidtv.launcher.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DailyReportTest {
    private fun at(dayOffset: Int, h: Int, m: Int): Calendar = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 16, h, m, 0); set(Calendar.MILLISECOND, 0); add(Calendar.DAY_OF_YEAR, dayOffset)
    }

    @Test fun reportDue_onceAfterNine() {
        val yesterday = at(-1, 10, 0).timeInMillis
        assertFalse(DailyReport.isDue(yesterday, at(0, 8, 59)))
        assertTrue(DailyReport.isDue(yesterday, at(0, 11, 0)))
        assertFalse(DailyReport.isDue(at(0, 9, 30).timeInMillis, at(0, 11, 0)))
        assertFalse(DailyReport.isDue(yesterday, at(0, 0, 30)))
        assertTrue(DailyReport.isDue(0L, at(0, 9, 0)))
    }

    @Test fun build_omitsEmptySections() {
        val r = DailyReport.build(listOf("Wi-Fi ठीक"), emptyList(), emptyList())
        assertTrue(r.contains("कल क्या ठीक किया:"))
        assertFalse(r.contains("आपकी ज़रूरत:"))
        assertTrue(DailyReport.build(emptyList(), emptyList(), emptyList()).contains("सब ठीक चल रहा है"))
    }
}
