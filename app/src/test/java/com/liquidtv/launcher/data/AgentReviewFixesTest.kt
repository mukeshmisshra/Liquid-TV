package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the review of 23 Dec found in the agents' own report. */
class AgentReviewFixesTest {
    private val hour = 3600_000L
    private val now = System.currentTimeMillis()
    private val wifi = "Wi-Fi auto-reconnect & always-on active"

    @Test fun aChoreAboutVoice_isNotToldAsAMicFault() {
        assertNull(OwnerReport.pending("Monitor voice recognition reliability"))
        assertNull(OwnerReport.pending("Look into VOICE_ERRORS after the next update"))
        assertEquals("mic से आवाज़ पहचानने में गड़बड़ी हो रही है",
            OwnerReport.pending("Bug VOICE_ERRORS: 3 mic errors in 24h; 2 of them because the internet was slow or cut off"))
        assertEquals("a repair that did not take is still a fault", "रिमोट के mic और picture बटन काम नहीं कर रहे",
            OwnerReport.pending("Bug not fixed by Friday REMOTE_SERVICE_OFF: still down — reboot TV or re-allow via adb"))
    }

    @Test fun anEmptySweep_isNotWork() {
        assertTrue(TeamRules.realWork(listOf("Cleaned 2 old cache files (0MB)")).isEmpty())
        assertEquals(1, TeamRules.realWork(listOf("Cleaned 15 old cache files (2MB)")).size)
        assertEquals("a Wi-Fi setting that really was put right counts", 1, TeamRules.realWork(listOf(wifi)).size)
    }

    @Test fun recount_takesOutOnlyWhatChangedNothing() {
        val notes = listOf(
            now to "[Jarvis] Optimized TV ($wifi)",
            now + 1 to "[Jarvis] Optimized TV (Cleaned 2 old cache files (0MB), $wifi)",
            now + 2 to "[Jarvis] Optimized TV (Cleaned 15 old cache files (2MB))",
            now + 3 to "[Friday] Picture tuning restored (mode 9)",
            now - 48 * hour to "[Jarvis] Optimized TV (Cleaned 15 old cache files (2MB), $wifi)",
            0L to "[Jarvis] Optimized TV ($wifi)"
        )
        assertEquals(mapOf(TrustRecord.today(now) to 3, TrustRecord.today(now - 48 * hour) to 1), TrustRecord.overcounted(notes))
        assertTrue(TrustRecord.overcounted(emptyList()).isEmpty())
    }
}
