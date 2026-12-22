package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFilterTest {

    private fun ch(name: String, group: String, hindi: Boolean = false, worldBusiness: Boolean = false, worldSports: Boolean = false) =
        LiveChannel(name, "", group, "http://x/$name", hindi, "", false, worldSports = worldSports, worldBusiness = worldBusiness)

    @Test
    fun businessSitsRightAfterNews() {
        val order = LiveFilter.values().toList()
        assertEquals(order.indexOf(LiveFilter.NEWS) + 1, order.indexOf(LiveFilter.BUSINESS))
        assertEquals("Business", LiveFilter.BUSINESS.label)
    }

    @Test
    fun businessFollowsTheScopeButton() {
        val awaaz = ch("CNBC Awaaz", "Business", hindi = true)
        val tv18 = ch("CNBC TV18", "Business")
        val bloomberg = ch("Bloomberg TV", "Business", worldBusiness = true)
        // Hindi: Hindi business channels only.
        assertTrue(LiveFilter.BUSINESS.matches(awaaz, LiveScope.HINDI))
        assertFalse(LiveFilter.BUSINESS.matches(tv18, LiveScope.HINDI))
        assertFalse(LiveFilter.BUSINESS.matches(bloomberg, LiveScope.HINDI))
        // All India: Hindi and English Indian ones.
        assertTrue(LiveFilter.BUSINESS.matches(awaaz, LiveScope.INDIA))
        assertTrue(LiveFilter.BUSINESS.matches(tv18, LiveScope.INDIA))
        assertFalse(LiveFilter.BUSINESS.matches(bloomberg, LiveScope.INDIA))
        // India + World: also the English ones from abroad.
        assertTrue(LiveFilter.BUSINESS.matches(awaaz, LiveScope.WORLD))
        assertTrue(LiveFilter.BUSINESS.matches(tv18, LiveScope.WORLD))
        assertTrue(LiveFilter.BUSINESS.matches(bloomberg, LiveScope.WORLD))
    }

    @Test
    fun businessShowsNothingElse() {
        assertFalse(LiveFilter.BUSINESS.matches(ch("Aaj Tak", "News", hindi = true), LiveScope.WORLD))
        assertFalse(LiveFilter.BUSINESS.matches(ch("Star Sports", "Sports"), LiveScope.WORLD))
        assertFalse(LiveFilter.BUSINESS.matches(ch("Some Sports Biz", "Business;Sports", worldSports = true), LiveScope.WORLD))
    }

    @Test
    fun worldBusinessChannelsStayOutOfTheIndianScopes() {
        val bloomberg = ch("Bloomberg TV", "Business", worldBusiness = true)
        assertFalse(LiveFilter.NEWS.matches(bloomberg, LiveScope.HINDI))
        assertFalse(LiveFilter.ALL.matches(bloomberg, LiveScope.INDIA))
        assertTrue(LiveFilter.ALL.matches(bloomberg, LiveScope.WORLD))
    }
}
