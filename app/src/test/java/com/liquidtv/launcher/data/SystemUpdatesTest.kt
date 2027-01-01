package com.liquidtv.launcher.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUpdatesTest {
    @Test fun updatesThatAnOlderVersionSwitchedOffAreGivenBackOnce() {
        assertTrue(SystemUpdates.shouldGiveBack(done = false, olderHadControl = true, switchedOff = true))
        assertFalse(SystemUpdates.shouldGiveBack(done = true, olderHadControl = true, switchedOff = true))
    }

    @Test fun updatesThatTheOwnerSwitchedOffBeforeInstallingStayOff() {
        assertFalse(SystemUpdates.shouldGiveBack(done = false, olderHadControl = false, switchedOff = true))
    }
}
