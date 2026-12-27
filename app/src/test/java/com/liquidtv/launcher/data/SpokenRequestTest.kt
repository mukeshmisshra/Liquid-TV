package com.liquidtv.launcher.data

import com.liquidtv.launcher.data.SpokenRequest.Sleep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Code review of 27 December: what a spoken sentence asks for. */
class SpokenRequestTest {

    @Test fun `prime video is an app, a song goes to youtube`() {
        for (s in listOf("prime video kholo", "prime video chalao", "open prime video", "amazon prime video chalao", "youtube music kholo", "netflix kholo",
            "hotstar par ipl video chalao", "play dark on netflix", "video player kholo"))
            assertFalse(s, SpokenRequest.playsOnYouTube(s, listOf("video player")))
        for (s in listOf("arijit singh ke gaane chalao", "play a cooking video", "kesariya song bajao", "youtube par cricket chalao", "lofi music lagao", "netflix theme song sunao"))
            assertTrue(s, SpokenRequest.playsOnYouTube(s))
    }

    @Test fun `only the app's name opens the app`() {
        for (s in listOf("netflix", "netflix par", "netflix app dikhao", "open the netflix please")) assertTrue(s, SpokenRequest.namesOnly(s, "Netflix"))
        for (s in listOf("netflix par dark", "youtube se ads", "netflix par squid game chalao")) assertFalse(s, SpokenRequest.namesOnly(s, if ("youtube" in s) "YouTube" else "Netflix"))
        assertEquals("netflix", SpokenRequest.appCore("netflix par chalao"))
        assertEquals("netflix dark", SpokenRequest.appCore("netflix par dark chalao"))
    }

    @Test fun `the clock answers only a question about the time`() {
        for (s in listOf("what time is it", "abhi kitne baje hai", "time kya hua hai", "aaj ki tarikh kya hai", "what's today's date", "what day is it today")) assertTrue(s, SpokenRequest.asksTime(s))
        for (s in listOf("india ka match kitne baje hai", "diwali ki tarikh kya hai", "what time does the bank open", "movie ka time kya hai")) assertFalse(s, SpokenRequest.asksTime(s))
    }

    @Test fun `the weather here or in a place`() {
        val catalog = CatalogRepository()
        fun asks(s: String) = SpokenRequest.asksWeather(s, catalog.weatherPlaceIn(s))
        for (s in listOf("aaj mausam kaisa hai", "weather in delhi", "delhi ka mausam", "delhi weather", "weather in new york tomorrow", "kya aaj barish hogi", "mumbai mein barish hogi kya",
            "what's the weather like", "kal mausam kaisa rahega", "aaj kitni garmi hai", "what is the temperature")) assertTrue(s, asks(s))
        for (s in listOf("barish ke gaane chalao", "garmi mein kya khaye", "body temperature kitna hona chahiye", "thandi drink ki recipe", "temperature of the sun", "barish movie dikhao",
            "sardi mein skin kaise bachaye")) assertFalse(s, asks(s))
    }

    @Test fun `the sleep timer takes the time that was said`() {
        val said = mapOf(
            "sleep timer 45 minute" to 45, "set sleep timer for 1 hour 30 minutes" to 90, "sleep timer 90 minutes" to 90, "2 ghante ka sleep timer lagao" to 120,
            "timer 1 hour 30" to 90, "sleep timer for half an hour" to 30, "aadhe ghante ka timer laga do" to 30, "dedh ghante ka timer" to 90, "sleep timer 1.5 hours" to 90,
            "sleep timer 1:30" to 90, "one and a half hours sleep timer" to 90, "sleep timer 30min" to 30, "ek ghante ka timer laga do" to 60, "timer for twenty five minutes" to 25,
            "30 minute ka timer lagao phir tv band karo" to 30, "tv ko 15 minute mein sleep karo" to 15, "स्लीप टाइमर 45 मिनट" to 45, "sleep timer 60" to 60
        )
        for ((s, m) in said) assertEquals(s, Sleep.After(m), SpokenRequest.sleep(s))
        for (s in listOf("sleep timer", "timer lagao", "sleep timer open karo", "sleep timer 90 hours")) assertEquals(s, Sleep.Choose, SpokenRequest.sleep(s))
        for (s in listOf("cancel sleep timer", "timer band karo", "sleep timer hatao", "stop timer", "sleep timer off")) assertEquals(s, Sleep.Cancel, SpokenRequest.sleep(s))
        for (s in listOf("how many hours of sleep do I need", "sleep apnea kya hota hai", "sleep music for 30 minutes", "15 august ko sleep", "sleepy hollow chalao", "kitne ghante sleep zaroori hai kyun"))
            assertNull(s, SpokenRequest.sleep(s))
    }

    @Test fun `a question changes nothing on the tv`() {
        for (s in listOf("how to boost immunity", "wifi password kaise pata kare", "dark theme kya hota hai", "ye achha hai?")) assertTrue(s, SpokenRequest.isQuestion(s))
        for (s in listOf("ram boost karo", "kya tum ram free kar sakti ho", "next wallpaper", "can you change the wallpaper?")) assertFalse(s, SpokenRequest.isQuestion(s))
        for (s in listOf("boost", "ram boost karo", "free ram", "tv ki memory clean karo".replace("ki ", ""), "kya tum ram free kar sakti ho")) assertTrue(s, SpokenRequest.boostsMemory(s))
        for (s in listOf("how to boost immunity", "immunity boost karne wala juice", "boost drink ad")) assertFalse(s, SpokenRequest.boostsMemory(s))
        for (s in listOf("home", "go home", "home screen pe jao", "for you kholo", "for you")) assertTrue(s, SpokenRequest.goesHome(s))
        for (s in listOf("what is good for you", "perfect for you song", "home alone chalao")) assertFalse(s, SpokenRequest.goesHome(s))
        for (s in listOf("default apps reset karo", "clear all default apps", "music ka default app reset karo")) assertTrue(s, SpokenRequest.resetsDefaults(s))
        for (s in listOf("how do i reset my default browser on windows", "reset router default password", "default gateway clear karo")) assertFalse(s, SpokenRequest.resetsDefaults(s))
    }

    @Test fun `a title plays only when all of it was asked for`() {
        val c = CatalogRepository()
        for (s in listOf("play dark matter", "crime patrol chalao", "shark tank india chalao", "play lost in space", "play the last kingdom", "cricket highlights lagao", "play house of cards"))
            assertNull("$s -> ${c.findBestMatchForVoice(s)?.title}", c.findBestMatchForVoice(s))
        for ((s, t) in mapOf("dark chalao" to "Dark", "netflix par dark chalao" to "Dark", "dark season 2 chalao" to "Dark", "play interstellar" to "Interstellar", "mujhe mirzapur dekhni hai" to "Mirzapur",
            "mirzapur ke baare mein batao" to "Mirzapur", "panchayat season 3 lagao" to "Panchayat")) assertEquals(s, t, c.findBestMatchForVoice(s)?.title?.substringBefore(" Season"))
        assertTrue(c.findBestMatchForVoice("koi acchi thriller movie chalao")!!.let { it.isMovie && "Thriller" in it.tags })
        assertNotNull(c.findBestMatchForVoice("hindi movie chalao"))
        assertTrue(SpokenRequest.coversTitle("grey's anatomy chalao", "Grey's Anatomy"))
    }

    @Test fun `an answer from gemini plays, opens and remembers only what the owner spoke of`() {
        assertTrue(SpokenRequest.mayDo("PLAY", "dark chalao", null))
        assertTrue(SpokenRequest.mayDo("PLAY", "डार्क चलाओ", null))
        assertTrue(SpokenRequest.mayDo("OPEN_APP", "netflix kholo", null))
        assertTrue(SpokenRequest.mayDo("WATCHLIST_ADD", "isko watchlist mein daal do", null))
        assertTrue("a yes to its offer", SpokenRequest.mayDo("PLAY", "haan", "koi thriller batao क्या मैं Dark चला दूँ?"))
        for (s in listOf("aaj ki khabar sunao kya hai".replace("sunao ", ""), "inception kaisi movie hai", "haan")) assertFalse(s, SpokenRequest.mayDo("PLAY", s, "aaj ki khabar yeh hai"))
        assertFalse(SpokenRequest.mayDo("INSTALL", "chalao", null))
        assertTrue(SpokenRequest.mayRemember("mujhe thriller pasand hai", null))
        assertTrue(SpokenRequest.mayRemember("मेरा नाम याद रखना", null))
        assertFalse(SpokenRequest.mayRemember("aaj ki taaza khabar", null))
        assertTrue(CommandGuard.allows("SLEEP_30", "main so raha hoon", null))
        assertFalse(CommandGuard.allows("SLEEP_30", "aaj ki khabar", null))
    }

    private fun offers(vararg codes: String) = """{"data":{"popularTitles":{"edges":[{"node":{"objectType":"SHOW","content":{"title":"Crime Patrol","originalReleaseYear":2003},
        "offers":[${codes.joinToString(",") { """{"monetizationType":"FLATRATE","package":{"shortName":"$it"}}""" }}]}}]}}}"""

    @Test fun `a looked up title names an app only when a source does`() {
        assertEquals(Platform.SONYLIV, PlayLinks.pickPlatform(offers("xyz", "snl"), "Crime Patrol", 2003, false))
        assertNull(PlayLinks.pickPlatform(offers("xyz"), "Crime Patrol", 2003, false))
        assertNull(PlayLinks.pickPlatform(offers("snl"), "Another Show", 2003, false))
    }
}
