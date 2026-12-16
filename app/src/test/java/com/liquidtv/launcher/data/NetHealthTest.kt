package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NetHealthTest {
    private fun day(slowHour: Int, slowSamples: Int): Map<Int, List<Int>> =
        (0..20).associateWith { List(5) { 10000 } } + (slowHour to List(slowSamples) { 4000 })

    @Test fun slowHours_flagsHourBelowHalfMedian() = assertEquals(listOf(21), NetHealth.slowHours(day(21, 5)))

    @Test fun slowHours_needsFiveSamples() = assertEquals(emptyList<Int>(), NetHealth.slowHours(day(21, 4)))
}
