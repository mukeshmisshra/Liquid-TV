package com.liquidtv.launcher.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What LiquidTV may change on somebody's TV without being asked: nothing. */
class AskedFirstTest {
    private val standard = AdBlockProfile.HAGEZI_PRO_PLUS.hostname

    @Test fun adBlockingStaysOffUntilSomebodyChoosesIt() {
        assertFalse(AdBlockController.isWanted(choice = null, mode = null, host = null))
        assertFalse(AdBlockController.isWanted(choice = null, mode = "opportunistic", host = standard))
    }

    @Test fun adBlockingThatAnOlderVersionSwitchedOnIsStillLookedAfter() {
        assertTrue(AdBlockController.isWanted(choice = null, mode = "hostname", host = standard))
    }

    @Test fun somebodysOwnPrivateDnsIsNotTakenForAdBlocking() {
        assertFalse(AdBlockController.isWanted(choice = null, mode = "hostname", host = "dns.google"))
    }

    @Test fun theChoiceMadeInLiquidTvDecides() {
        assertTrue(AdBlockController.isWanted(choice = true, mode = "off", host = null))
        assertFalse(AdBlockController.isWanted(choice = false, mode = "hostname", host = standard))
    }
}
