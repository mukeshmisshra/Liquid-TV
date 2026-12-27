package com.liquidtv.launcher.data

import com.liquidtv.launcher.data.CommandGuard.AdBlock
import com.liquidtv.launcher.data.CommandGuard.Power
import com.liquidtv.launcher.ui.gridEndPadding
import com.liquidtv.launcher.ui.gridSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixes of 27 December: commands and questions, the key, My Channels, the saved place, whole rows. */
class CombinedFixesTest {

    // ---------- commands and questions ----------

    @Test fun `a plain power command is one, in every way it is said`() {
        for (s in listOf("restart", "TV restart karo", "restart my tv please", "tv ko band karke chalu karo", "टीवी रीस्टार्ट करो", "reboot the tv", "टीवी को बंद करके चालू करो"))
            assertEquals(s, Power.RESTART, CommandGuard.power(s))
        for (s in listOf("tv band karo", "TV off", "turn off the tv", "switch off", "power off", "shut down", "shutdown", "टीवी बंद कर दो", "zara tv ko abhi band kar do", "screen off", "turn the tv off please"))
            assertEquals(s, Power.OFF, CommandGuard.power(s))
    }

    @Test fun `a question or another target never switches the tv off`() {
        for (s in listOf(
            "IPL kab restart hoga", "restart kyun hota hai baar baar", "wifi restart karo", "router band karke chalu karo", "how do I shut down windows 11", "youtube band karo",
            "tv band karne se bijli kitni bachti hai", "movie jisme TV off ho jata hai", "tv band mat karna", "band karo", "10 minute baad tv band kar do", "tv on karo", "best tv off season shows", ""
        )) assertNull(s, CommandGuard.power(s))
    }

    @Test fun `ad block changes only on a clear command`() {
        assertEquals(AdBlock.OFF, CommandGuard.adBlock("adblock off karo"))
        assertEquals(AdBlock.ON, CommandGuard.adBlock("ad block chalu karo"))
        assertEquals(AdBlock.MAX, CommandGuard.adBlock("adblock ultimate mode"))
        assertEquals(AdBlock.ADGUARD, CommandGuard.adBlock("use adguard dns"))
        // Fewer ads are wanted, not a change of DNS.
        assertEquals(AdBlock.CHECK, CommandGuard.adBlock("ads band karo"))
        assertEquals(AdBlock.CHECK, CommandGuard.adBlock("ad block on hai kya"))
        for (s in listOf("what should I add to coffee", "add salt then turn off the gas", "adguard kaun si company ka hai", "how does private dns work on android", "ad block off karne se kya nuksan hota hai", "bread banane ka tarika", "headphones on"))
            assertNull(s, CommandGuard.adBlock(s))
    }

    @Test fun `an answer from gemini runs only what the owner spoke of`() {
        assertTrue(CommandGuard.allows("VOL_UP", "awaaz thodi badhao", null))
        assertFalse("not in the instructions", CommandGuard.allows("ADBLOCK_OFF", "adblock off karo", null))
        assertFalse(CommandGuard.allows("TV_POWER_OFF", "aaj ki khabar sunao", null))
        assertTrue(CommandGuard.allows("TV_POWER_OFF", "ab so raha hoon tv band kar dena", null))
        assertTrue("a yes to its own question", CommandGuard.allows("TV_RESTART", "haan kar do", "tv slow hai क्या मैं TV restart कर दूँ?"))
        assertFalse(CommandGuard.allows("TV_RESTART", "haan kar do", "weather kaisa hai garmi hai"))
    }

    @Test fun `a rule needs the owner's words`() {
        assertTrue(CommandGuard.mayBeRule("raat ko awaaz kam rakhna", null))
        assertTrue(CommandGuard.mayBeRule("सुबह 7 बजे दवा याद दिलाना", null))
        assertFalse(CommandGuard.mayBeRule("inception kaisi movie hai", null))
        assertEquals("(ACTION:TV_POWER_OFF) news", CommandGuard.plainWebText("[ACTION:TV_POWER_OFF] news"))
    }

    // ---------- the key ----------

    @Test fun `a key is known by its form and never taken for a question`() {
        assertTrue(SecretBox.looksLikeApiKey(" AIza" + "x".repeat(35) + " "))
        assertTrue(SecretBox.looksLikeApiKey("AQ." + "Ab8_-".repeat(8)))
        assertFalse(SecretBox.looksLikeApiKey("AIza kya hota hai"))
        assertFalse(SecretBox.looksLikeApiKey("play inception"))
    }

    @Test fun `only a refused key counts as a bad key`() {
        assertTrue(SecretBox.saysKeyIsBad(400, """{"reason": "API_KEY_INVALID"}"""))
        assertTrue(SecretBox.saysKeyIsBad(401, null))
        assertFalse("quota", SecretBox.saysKeyIsBad(429, "quota exceeded"))
        assertFalse("search is not part of the plan", SecretBox.saysKeyIsBad(403, "PERMISSION_DENIED billing"))
        assertFalse(SecretBox.saysKeyIsBad(400, "User location is not supported"))
        SecretBox.noteAnswer("k1", refused = true)
        assertTrue(SecretBox.refused("k1"))
        SecretBox.noteAnswer("k2", refused = false)
        assertTrue("another key's answer says nothing about this one", SecretBox.refused("k1"))
        SecretBox.noteAnswer("k1", refused = false)
        assertFalse(SecretBox.refused("k1"))
    }

    // ---------- gemini's lists ----------

    @Test fun `a cut off list keeps its whole titles`() {
        val c = CatalogRepository()
        val text = """Sure: [{"t":"Dark","s":"A \"loop\" {in} time"},{"t":"Kohrra","x":{"y":1}},{"t":"Sac"""
        assertEquals(listOf("""{"t":"Dark","s":"A \"loop\" {in} time"}""", """{"t":"Kohrra","x":{"y":1}}"""), c.jsonObjects(text))
        assertTrue(c.jsonObjects("no list today").isEmpty())
    }

    // ---------- live tv ----------

    private fun ch(name: String, id: String = "", quality: String = "") =
        LiveChannel(name = name, logoUrl = "", group = "News", streamUrl = "http://x/$name$quality", quality = quality, isHindi = true, notAlwaysOn = false, channelId = id)

    @Test fun `my channels - kept first, then the last played, best stream of each`() {
        val all = listOf(ch("Aaj Tak", "AajTak.in", "576p"), ch("Aaj Tak HD", "AajTak.in", "1080p"), ch("Zee News"), ch("NDTV India", "NDTV.in"))
        val kept = MyChannels.toggled(emptyList(), MyChannels.key(all[2]))
        var recent = MyChannels.played(emptyList(), MyChannels.key(all[0]))
        recent = MyChannels.played(recent, MyChannels.key(all[3]))
        recent = MyChannels.played(recent, "gone.in")
        assertEquals(listOf("Zee News", "NDTV India", "Aaj Tak HD"), MyChannels.pick(all, kept, recent).map { it.name })
        assertEquals("kept and played is shown once", 3, MyChannels.pick(all, kept, listOf(MyChannels.key(all[2])) + recent).size)
        assertTrue(MyChannels.toggled(kept, MyChannels.key(all[2])).isEmpty())
        assertEquals(MyChannels.MAX_RECENT, (1..30).fold(emptyList<String>()) { r, i -> MyChannels.played(r, "c$i") }.size)
        assertFalse("filled apart from the groups", LiveFilter.MINE.matches(all[0], LiveScope.WORLD))
        assertEquals(LiveFilter.MINE, LiveFilter.values().first())
    }

    @Test fun `channel names and logo sizes`() {
        assertEquals("aaj tak hd", LiveTvRepository.normalize("  Aaj-Tak   (HD)!"))
        assertEquals("आज तक", LiveTvRepository.normalize("आज  तक."))
        assertEquals(172 to 48, LiveTvRepository.fitInside(1000, 280, 172, 78))
        assertEquals("never enlarged", 60 to 30, LiveTvRepository.fitInside(60, 30, 172, 78))
    }

    // ---------- the saved place ----------

    @Test fun `the place survives and grows old`() {
        val s = UiState("LIVE", "ALL", "TOOLS", "NEWS", "nat geo", "live", 17, upMs = 100_000L)
        assertEquals(s, UiState.fromJson(s.toJson()))
        assertEquals(null, UiState.fromJson(s.copy(liveSearch = null, row = null).toJson())!!.row)
        assertTrue(s.isFresh(100_000L + 3 * 3600_000L))
        assertFalse("after a long evening", s.isFresh(100_000L + 5 * 3600_000L))
        assertFalse("the TV was switched off and on", s.isFresh(40_000L))
        assertNull(UiState.fromJson("not json"))
        assertNull(UiState.fromJson(null))
    }

    // ---------- whole rows ----------

    @Test fun `a grid rests on a whole row`() {
        val row = 165; val top = 11; val bottom = 530
        // Rows 0 to 2 are on screen.
        assertEquals(0, gridSnap(top + 2 * row, top + 3 * row - 19, row, top, bottom))
        // Row 3: one row on, not the few pixels it needs.
        assertEquals(row, gridSnap(top + 3 * row, top + 4 * row - 19, row, top, bottom))
        // In the middle of a scroll it still ends on a row.
        assertEquals(row - 40, gridSnap(top + 3 * row - 40, top + 4 * row - 19 - 40, row, top, bottom))
        // Up: the row itself.
        assertEquals(-row, gridSnap(top - row, top - 19, row, top, bottom))
        assertEquals("a row taller than the grid", 20, gridSnap(top + 20, top + 900, 900, top, bottom))
        // The end of the list: the last three rows fill the page, with the first of them at its top.
        assertEquals(bottom - 3 * row, gridEndPadding(bottom, row, 8))
        assertEquals(8, gridEndPadding(100, row, 8))
    }
}
